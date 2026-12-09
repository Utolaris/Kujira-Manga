package com.par9uet.jm.ui.screens.readScreen

import com.par9uet.jm.ui.components.ReimuLoadingIndicator
import com.par9uet.jm.reader.readerPageKey

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import com.par9uet.jm.ui.components.MotionTextButton as TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import com.par9uet.jm.data.models.ComicPicImageState
import com.par9uet.jm.reader.ReaderImageException
import com.par9uet.jm.ui.viewModel.LoadedPageImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

private sealed interface ReaderImageUiState {
    data object Loading : ReaderImageUiState
    data class Success(val bitmap: ImageBitmap, val aspectRatio: Float) : ReaderImageUiState
    data class Failure(val reason: String) : ReaderImageUiState
}

/**
 * Renders one reader page. The parent passes [loadPage] from ComicReadViewModel —
 * this composable never service-locates the image pipeline.
 *
 * - 瞬时网络/超时失败自动延迟 1.5s 重试 1 次（此时坏节点已被冷却，会自动切到健康节点）；
 * - 监听 [networkGeneration]：切换 Wi-Fi/蜂窝/VPN 触发切网后，所有已失败页面自动重拉，
 *   已加载成功的页面不受影响；
 * - 点击“重试”时顺带触发 [onRetryAllFailed]，通过 [batchRetryGeneration] 唤醒同章其余失败页。
 */
@Composable
fun ComicPicImage(
    modifier: Modifier = Modifier,
    comicPicImageState: ComicPicImageState,
    contentScale: ContentScale = ContentScale.FillBounds,
    networkGeneration: Long = 0L,
    batchRetryGeneration: Long = 0L,
    onRetryAllFailed: (() -> Unit)? = null,
    loadPage: suspend (ComicPicImageState) -> LoadedPageImage,
) {
    val pageKey = comicPicImageState.readerPageKey()
    var retryToken by remember(pageKey) { mutableIntStateOf(0) }
    var lastObservedNetworkGeneration by remember(pageKey) { mutableLongStateOf(networkGeneration) }
    var lastObservedBatchGeneration by remember(pageKey) { mutableLongStateOf(batchRetryGeneration) }

    val imageState by produceState<ReaderImageUiState>(
        initialValue = ReaderImageUiState.Loading,
        key1 = pageKey,
        key2 = retryToken,
    ) {
        value = ReaderImageUiState.Loading
        var attempt = 0
        while (true) {
            try {
                val loaded = loadPage(comicPicImageState)
                value = ReaderImageUiState.Success(loaded.bitmap, loaded.aspectRatio)
                break
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                if (attempt < MAX_AUTO_RETRIES && isAutoRetryableReaderError(error)) {
                    attempt++
                    delay(AUTO_RETRY_DELAY_MILLIS)
                    continue
                }
                value = ReaderImageUiState.Failure(readerImageErrorMessage(error))
                break
            }
        }
    }

    LaunchedEffect(networkGeneration, batchRetryGeneration) {
        val networkChanged = networkGeneration != lastObservedNetworkGeneration
        val batchRetried = batchRetryGeneration != lastObservedBatchGeneration
        lastObservedNetworkGeneration = networkGeneration
        lastObservedBatchGeneration = batchRetryGeneration
        if ((networkChanged || batchRetried) && imageState is ReaderImageUiState.Failure) {
            retryToken++
        }
    }

    Box(modifier = modifier) {
        when (val state = imageState) {
            ReaderImageUiState.Loading -> {
                ReimuLoadingIndicator(modifier = Modifier.align(Alignment.Center))
            }

            is ReaderImageUiState.Failure -> {
                Column(
                    modifier = Modifier.align(Alignment.Center),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(state.reason)
                    TextButton(
                        onClick = {
                            retryToken++
                            onRetryAllFailed?.invoke()
                        },
                    ) { Text("重试") }
                }
            }

            is ReaderImageUiState.Success -> {
                Image(
                    modifier = Modifier.fillMaxSize(),
                    contentScale = contentScale,
                    bitmap = state.bitmap,
                    contentDescription = "第${comicPicImageState.index + 1}张图片",
                )
            }
        }
    }
}

internal fun isAutoRetryableReaderError(error: Throwable): Boolean = when (error) {
    is OutOfMemoryError -> false
    is ReaderImageException -> error.httpCode == null || error.httpCode !in 400..499 || error.httpCode == 408 || error.httpCode == 429
    else -> true
}

private fun readerImageErrorMessage(error: Throwable): String = when (error) {
    is ReaderImageException -> error.message ?: "图片加载失败"
    is OutOfMemoryError -> "内存不足，无法解码图片"
    else -> "图片加载失败：${error.message ?: "未知错误"}"
}

private const val MAX_AUTO_RETRIES = 1
private const val AUTO_RETRY_DELAY_MILLIS = 1_500L
