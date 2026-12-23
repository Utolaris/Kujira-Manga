package com.par9uet.jm.network

import com.google.gson.JsonParser
import com.par9uet.jm.core.network.OfficialApiSignature
import io.github.jukomu.jmcomic.api.model.JmImage
import io.github.jukomu.jmcomic.core.constant.JmConstants
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** 官方线路兜底池，防止冷启动尚未完成域名拉取时缺少备用节点。 */
private val FALLBACK_OFFICIAL_CONTENT_DOMAINS = listOf(
    "www.cdnutc.club",
    "www.cdngwc.net",
    "www.cdngwc.club",
    "www.cdnbtd.cc",
    "www.cdnutc.cc",
)

/** 用于内容选路和协议适配。认证头只信任实际会话域名，不能使用此候选集合。 */
internal fun contentApiDomains(
    pinned: Collection<String>?,
    active: Collection<String>,
    loginHost: String? = null,
): Set<String> = buildSet {
    // 无 pinning 的候选登录客户端只使用当前线路和登录域名。
    if (pinned != null) addAll(pinned)
    addAll(active)
    if (pinned != null) addAll(FALLBACK_OFFICIAL_CONTENT_DOMAINS)
    loginHost?.let(::add)
}

/**
 * 会话代次守卫的内容选路状态：将 `preferredHost` 与 `brokenHost` 原子打包，
 * 避免登出/切号后旧会话的迟到响应污染新会话，或两字段半更新。
 */
internal class SessionBoundContentRoutingState(
    private val currentGeneration: () -> Long,
) {
    internal data class Snapshot(
        val generation: Long,
        val preferredHost: String,
        val brokenHost: String?,
    )

    @Volatile
    private var state: Snapshot? = null

    fun preferredHostOrNull(): String? {
        val current = state ?: return null
        return current.preferredHost.takeIf { current.generation == currentGeneration() }
    }

    fun hasPreferredFor(currentHost: String?): Boolean {
        if (currentHost.isNullOrBlank()) return false
        val current = state ?: return false
        return current.generation == currentGeneration() &&
            current.brokenHost != null &&
            current.brokenHost.equals(currentHost, ignoreCase = true)
    }

    @Synchronized
    fun publishIfCurrent(
        expectedGeneration: Long,
        preferredHost: String,
        brokenHost: String?,
    ): Boolean {
        if (currentGeneration() != expectedGeneration) return false
        val effectiveBrokenHost = brokenHost
            ?: state?.takeIf { it.generation == expectedGeneration }?.brokenHost
        state = Snapshot(
            generation = expectedGeneration,
            preferredHost = preferredHost,
            brokenHost = effectiveBrokenHost,
        )
        return true
    }

    @Synchronized
    fun clear() {
        state = null
    }
}

internal data class EmbeddedComicReadPageList(
    val host: String,
    val albumId: String,
    val scrambleId: String,
    val images: List<JmImage>,
)

/**
 * 排序用于漫画内容回退的候选 API 域名：
 * 1. 沿用官方线路过滤规则（排除線路5 `*.me` utc 节点）；
 * 2. 跳过刚刚返回空图片列表或失败的当前节点，以及本次请求已尝试过的节点；
 * 3. 优先尝试本会话已验证可用的内容节点，避免每话都重复探测失效节点。
 */
internal fun orderAlternateContentDomains(
    candidates: Collection<String>,
    failedHost: String?,
    preferredHost: String?,
    excludedHosts: Set<String> = emptySet(),
): List<String> {
    val excludedLower = excludedHosts.mapTo(mutableSetOf()) { it.lowercase() }
    val filtered = filterOfficialApiDomains(candidates)
        .filterNot { failedHost != null && it.equals(failedHost, ignoreCase = true) }
        .filterNot { it.lowercase() in excludedLower }
    val preferred = preferredHost?.takeIf { pref ->
        filtered.any { it.equals(pref, ignoreCase = true) }
    } ?: return filtered
    return buildList(filtered.size) {
        add(filtered.first { it.equals(preferred, ignoreCase = true) })
        filtered.filterNot { it.equals(preferred, ignoreCase = true) }.forEach(::add)
    }
}

/** 解密官方 `/comic_read` 响应信封，按官方客户端顺序依次尝试双盐。 */
internal fun decryptComicReadEnvelope(body: String, timestamp: String): String? {
    val envelope = runCatching { JsonParser.parseString(body).asJsonObject }.getOrNull() ?: return null
    val code = envelope.get("code")?.takeUnless { it.isJsonNull }?.asInt
    if (code != 200) return null
    val dataElement = envelope.get("data") ?: return null
    if (dataElement.isJsonObject) return dataElement.toString()
    val encoded = dataElement.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }
        ?.asString
        ?.takeIf { it.isNotBlank() && it != "[]" }
        ?: return null
    return decryptOfficialObject(encoded, timestamp)
}

/**
 * 解析 `/comic_read` 明文 JSON，兼容对象数组 `{page, image}` 与纯文件名数组。
 * 整批严格校验：
 * - 若声明了正数 `total_page`，条目数必须严格等于 `total_page`；
 * - 若对象条目带 `page` 字段，页号必须从 1 连续递增且无缺页/重复；
 * - 任一条目缺失/空白 `image` 或无法生成有效下载链接时拒绝整批，
 *   避免阅读器漏页或下载器误判 100% 完成并按下标复用错页。
 */
internal fun parseComicReadPayload(
    host: String,
    requestedId: String,
    decodedJson: String,
): EmbeddedComicReadPageList? {
    val obj = runCatching { JsonParser.parseString(decodedJson).asJsonObject }.getOrNull() ?: return null
    val albumId = obj.get("id")?.takeUnless { it.isJsonNull }?.asString?.takeIf { it.isNotBlank() } ?: requestedId
    val scrambleId = obj.get("scramble_id")?.takeUnless { it.isJsonNull }?.asString?.takeIf { it.isNotBlank() }
        ?: DEFAULT_SCRAMBLE_ID
    val imagesArray = obj.get("images")?.takeIf { it.isJsonArray }?.asJsonArray ?: return null
    if (imagesArray.isEmpty) return null

    val declaredTotalPage = obj.get("total_page")?.takeUnless { it.isJsonNull }?.let { elem ->
        if (!elem.isJsonPrimitive) return null
        elem.asString.trim().toIntOrNull() ?: return null
    }
    if (declaredTotalPage != null && declaredTotalPage > 0 && imagesArray.size() != declaredTotalPage) {
        return null
    }

    val fallbackImageDomain = JmConstants.DEFAULT_IMAGE_DOMAINS.firstOrNull().orEmpty()
    val parsedImages = ArrayList<JmImage>(imagesArray.size())
    var expectedPage = 1
    for (element in imagesArray) {
        if (element.isJsonObject) {
            val pageElement = element.asJsonObject.get("page")?.takeUnless { it.isJsonNull }
            if (pageElement != null) {
                if (!pageElement.isJsonPrimitive) return null
                val parsedPage = pageElement.asString.trim().toIntOrNull() ?: return null
                if (parsedPage != expectedPage) return null
            }
        }
        val rawImage = when {
            element.isJsonPrimitive && element.asJsonPrimitive.isString -> element.asString
            element.isJsonObject -> element.asJsonObject.get("image")
                ?.takeUnless { it.isJsonNull }
                ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }
                ?.asString
            else -> null
        }?.trim().orEmpty()
        if (rawImage.isEmpty()) return null
        val downloadUrl = if (rawImage.startsWith("https://") || rawImage.startsWith("http://")) {
            rawImage
        } else if (fallbackImageDomain.isNotEmpty()) {
            "https://$fallbackImageDomain/media/photos/$albumId/$rawImage"
        } else {
            return null
        }
        parsedImages.add(JmImage(albumId, scrambleId, rawImage, downloadUrl, null, expectedPage++))
    }
    if (parsedImages.size != imagesArray.size()) return null
    return EmbeddedComicReadPageList(
        host = host,
        albumId = albumId,
        scrambleId = scrambleId,
        images = parsedImages,
    )
}

internal suspend fun fetchComicReadFromHost(
    client: OkHttpClient,
    host: String,
    id: String,
    language: String?,
    userAgent: String,
    callTimeoutMs: Long? = null,
): EmbeddedComicReadPageList? {
    val url = HttpUrl.Builder()
        .scheme("https")
        .host(host)
        .addPathSegment("comic_read")
        .addQueryParameter("id", id)
        .apply { if (!language.isNullOrBlank()) addQueryParameter("lang", language) }
        .build()
    val timestamp = OfficialApiSignature.processTimestamp
    val request = Request.Builder()
        .url(url)
        .get()
        .header("User-Agent", userAgent)
        .signOfficialApi(timestamp)
        .build()
    val effectiveClient = if (callTimeoutMs != null && callTimeoutMs > 0L) {
        client.newBuilder().callTimeout(callTimeoutMs, TimeUnit.MILLISECONDS).build()
    } else {
        client
    }
    val call = effectiveClient.newCall(request)
    val body = call.awaitBodyString() ?: return null
    val decoded = decryptComicReadEnvelope(body, timestamp) ?: return null
    return parseComicReadPayload(host = host, requestedId = id, decodedJson = decoded)
}

/**
 * 在单一可取消挂起边界内完成请求与响应体读取：
 * - `response.use` 保证连接始终释放，不会因取消竞态泄漏未关闭的 `Response`；
 * - 协程取消时立即调用 `call.cancel()`，可中断正在进行的响应体读取。
 */
internal suspend fun Call.awaitBodyString(): String? = suspendCancellableCoroutine { continuation ->
    continuation.invokeOnCancellation {
        runCatching { cancel() }
    }
    enqueue(
        object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isCancelled) return
                continuation.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                try {
                    val bodyText = response.use { res ->
                        if (!res.isSuccessful) null else res.body.string()
                    }
                    if (!continuation.isCancelled) {
                        continuation.resume(bodyText)
                    }
                } catch (error: IOException) {
                    if (!continuation.isCancelled) {
                        continuation.resumeWithException(error)
                    }
                } catch (error: Throwable) {
                    if (!continuation.isCancelled) {
                        continuation.resumeWithException(error)
                    }
                }
            }
        },
    )
}

private const val DEFAULT_SCRAMBLE_ID = "220980"
