package com.par9uet.jm.update

import com.par9uet.jm.core.ToastManager
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ApkTransferTest {
    @get:Rule val temp = TemporaryFolder()

    @Test
    fun `range resumes only on 206 and an invalid offset drops the partial file`() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val file = temp.newFile("update.apk").apply { writeText("123") }
            val transfer = ApkTransfer({ temp.root }, OkHttpClient())
            val request = AppUpdateDownloadRequest("1", "../update.apk", server.url("/apk").toString())

            suspend fun download(code: Int): SavedApk {
                server.enqueue(MockResponse.Builder().code(code).body("456").build())
                return transfer.download(request, {}, { _, _, _ -> })
            }
            assertEquals(SavedApk(file.absolutePath, 6, 6), download(206))
            assertEquals("bytes=3-", server.takeRequest().headers["Range"])
            assertEquals("123456", file.readText())
            assertEquals(SavedApk(file.absolutePath, 3, 3), download(200))
            assertEquals("bytes=6-", server.takeRequest().headers["Range"])
            assertEquals("456", file.readText())
            try {
                download(416)
                fail("invalid range accepted")
            } catch (error: IllegalStateException) {
                assertTrue(error.message.orEmpty().contains("断点无效"))
            }
            assertFalse(file.exists())
        }
    }

    @Test
    fun `cancel paused transfer closes the writer and discards the partial before restart`() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val file = temp.newFile("update.apk").apply { writeText("stale") }
            val request = AppUpdateDownloadRequest("1", file.name, server.url("/apk").toString())
            val notices = mutableListOf<AppUpdateDownloadStatus>()
            val manager = AppUpdateDownloadManager(this, ToastManager(), ApkTransfer({ temp.root }, OkHttpClient())) {
                notices.add(it.status)
            }
            server.enqueue(MockResponse.Builder().code(206).body("old").build())
            server.enqueue(MockResponse.Builder().body("new").build())
            manager.start(request)
            manager.pause()
            val started = withContext(Dispatchers.IO) { server.takeRequest(5, TimeUnit.SECONDS) }
            assertEquals("bytes=5-", started?.headers?.get("Range"))
            assertEquals(AppUpdateDownloadStatus.Paused, manager.state.value.status)
            manager.cancel()
            manager.start(request.copy(version = "2"))

            val completed = withTimeout(5_000) { manager.state.first { it.status == AppUpdateDownloadStatus.Completed } }
            assertEquals("2", completed.version)
            assertEquals(file.absolutePath, completed.savedPath)
            assertEquals("new", file.readText())
            assertNull(server.takeRequest().headers["Range"])
            assertEquals(listOf(AppUpdateDownloadStatus.Canceled, AppUpdateDownloadStatus.Completed), notices)
        }
    }
}
