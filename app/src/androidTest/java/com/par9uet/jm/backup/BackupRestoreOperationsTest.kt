package com.par9uet.jm.backup

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.par9uet.jm.data.models.Comic
import com.par9uet.jm.data.models.ComicChapter
import com.par9uet.jm.data.models.LauncherDisguise
import com.par9uet.jm.data.models.LocalSetting
import com.par9uet.jm.database.dao.DownloadComicDao
import com.par9uet.jm.launcher.LauncherIdentityApplier
import com.par9uet.jm.storage.LocalSettingLoadResult
import com.par9uet.jm.storage.LocalSettingManager
import com.par9uet.jm.storage.LocalSettingPersistence
import com.par9uet.jm.storage.StorageWriteResult
import java.lang.reflect.Proxy
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test

class BackupRestoreOperationsTest {
    private lateinit var operations: DeviceBackupRestoreOperations

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val persistence = object : LocalSettingPersistence {
            var value: LocalSetting? = null
            override fun load() = value?.let { LocalSettingLoadResult.Success(it) }
                ?: LocalSettingLoadResult.Missing

            override fun persist(localSetting: LocalSetting): StorageWriteResult {
                value = localSetting
                return StorageWriteResult.Success
            }
        }
        val settings = LocalSettingManager(persistence, object : LauncherIdentityApplier {
            override fun apply(disguise: LauncherDisguise) = true
        })
        val unusedDao = Proxy.newProxyInstance(
            DownloadComicDao::class.java.classLoader,
            arrayOf(DownloadComicDao::class.java),
        ) { _, method, _ -> error("Unexpected DAO call: ${method.name}") } as DownloadComicDao
        val unusedScheduler = object : BackupTaskScheduler {
            override fun downloadComic(comic: Comic) = Unit
            override fun downloadChapters(parentComic: Comic, chapters: List<ComicChapter>) = Unit
        }
        operations = DeviceBackupRestoreOperations(
            context = context,
            settings = settings,
            downloadDao = unusedDao,
            downloads = unusedScheduler,
            codec = BackupManager(),
        )
    }

    @Test
    fun `file read and write failures surface actionable errors`() {
        assertEquals(
            "无法读取备份文件",
            assertThrows(IllegalStateException::class.java) {
                runBlocking { operations.read("content://missing-backup") }
            }.message,
        )
        assertEquals(
            "写入备份文件失败",
            assertThrows(IllegalStateException::class.java) {
                runBlocking {
                    operations.write(
                        "content://missing-backup",
                        BackupDraft(options = BackupContentOptions(includeLocalSetting = true)),
                    )
                }
            }.message,
        )
    }
}
