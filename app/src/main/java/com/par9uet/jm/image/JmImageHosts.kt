package com.par9uet.jm.image

import io.github.jukomu.jmcomic.core.constant.JmConstants
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Known image origins, aligned with upstream JmConstants.DEFAULT_IMAGE_DOMAINS. */
internal val JM_IMAGE_HOSTS: List<String> = JmConstants.DEFAULT_IMAGE_DOMAINS.toList()

private val jmCdn = Regex(
    """(cdn-msp\d*|tencent)\.(jmapiproxy\d+\.cc|jmapinode[a-z0-9]+\.net|jmdanjonproxy\.(vip|xyz))"""
)

internal fun isJmImageHost(host: String) = host in JM_IMAGE_HOSTS || jmCdn.matches(host)

internal fun normalizeJmImageHost(raw: String?): String? {
    val value = raw?.trim()?.trimEnd('/').orEmpty()
    if (value.isBlank()) return null
    val parsed = (if (value.contains("://")) value else "https://$value").toHttpUrlOrNull()
        ?: return null
    if (
        parsed.scheme != "https" ||
        parsed.port != 443 ||
        parsed.username.isNotEmpty() ||
        parsed.password.isNotEmpty()
    ) {
        return null
    }
    val host = parsed.host.lowercase()
    if (
        host.length > 253 ||
        host.contains("..") ||
        host.any { it == '/' || it == '?' || it == '#' } ||
        host.split('.').any { label ->
            label.isEmpty() || label.length > 63 ||
                label.first().let { !it.isLetterOrDigit() } ||
                label.last().let { !it.isLetterOrDigit() } ||
                label.any { character -> !character.isLetterOrDigit() && character != '-' }
        }
    ) {
        return null
    }
    return host
}

internal fun isJmImagePathAllowed(path: String): Boolean =
    path.startsWith("/media/photos/") || path.startsWith("/media/albums/")
