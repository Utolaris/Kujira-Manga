package com.par9uet.jm.ui.viewModel

import com.par9uet.jm.core.ToastManager
import com.par9uet.jm.core.network.NetWorkResult
import com.par9uet.jm.data.models.Comic
import com.par9uet.jm.session.ClipboardDetectionSession
import com.par9uet.jm.storage.ReaderResumeSession
import com.par9uet.jm.ui.models.ComicDetailLoader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.withContext

internal data class ClipboardPreview(val detectedId: Int, val comic: Comic)

/** Lives only while main navigation is mounted. No clipboard text or unlock state is saved. */
internal class MainContentCoordinator(
    private val session: ClipboardDetectionSession,
    private val fetchDetail: suspend (Int) -> NetWorkResult<Comic>,
    private val readResume: () -> ReaderResumeSession?,
    private val toast: ToastManager,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : ComicDetailLoader {
    private val _preview = MutableStateFlow<ClipboardPreview?>(null)
    val preview = _preview.asStateFlow()

    override suspend fun load(comicId: Int): Comic? = try {
        when (val result = withContext(io) { fetchDetail(comicId) }) {
            is NetWorkResult.Success -> result.data
            is NetWorkResult.Error -> null
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    suspend fun observeClipboard(texts: Flow<String>) {
        texts.filter { it.isNotBlank() }
            .distinctUntilChanged()
            .mapNotNull(session::candidateId)
            .collectLatest { id ->
                _preview.value = null
                val comic = load(id)
                if (comic != null) {
                    _preview.value = ClipboardPreview(id, comic)
                } else {
                    toast.showAsync("剪切板检测：漫画编码 ${id} 无效")
                }
            }
    }

    fun dismissPreview() {
        val preview = _preview.value ?: return
        session.dismiss(preview.detectedId)
        session.dismiss(preview.comic.id)
        _preview.value = null
    }

    fun openPreview(): Int? = _preview.getAndUpdate { null }?.comic?.id

    /** Do not override a restored back stack or a destination chosen while secure storage was being read. */
    suspend fun restoreReading(currentRoute: () -> String?, navigate: (String) -> Unit) {
        fun atHome() = currentRoute()?.startsWith("tab") != false
        if (!atHome()) return
        val session = withContext(io) { readResume() } ?: return
        if (!atHome()) return
        val reader = if (session.localOnly) "localComicRead" else "comicRead"
        try {
            navigate("$reader/${session.chapterId}")
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return
        }
        toast.showAsync("已恢复上次阅读")
    }
}
