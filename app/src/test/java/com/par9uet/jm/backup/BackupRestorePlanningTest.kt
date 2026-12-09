package com.par9uet.jm.backup

import com.par9uet.jm.data.models.Comic
import com.par9uet.jm.data.models.ComicChapter
import com.par9uet.jm.data.models.LauncherDisguise
import com.par9uet.jm.data.models.LocalSetting
import com.par9uet.jm.launcher.LauncherIdentityApplier
import com.par9uet.jm.storage.LocalSettingLoadResult
import com.par9uet.jm.storage.LocalSettingManager
import com.par9uet.jm.storage.LocalSettingPersistence
import com.par9uet.jm.storage.StorageWriteResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupRestorePlanningTest {
    private val codec = BackupManager()

    private fun settingsManager(): LocalSettingManager {
        val persistence = object : LocalSettingPersistence {
            var value: LocalSetting? = null
            override fun load() = value?.let { LocalSettingLoadResult.Success(it) }
                ?: LocalSettingLoadResult.Missing
            override fun persist(localSetting: LocalSetting): StorageWriteResult {
                value = localSetting
                return StorageWriteResult.Success
            }
        }
        return LocalSettingManager(persistence, object : LauncherIdentityApplier {
            override fun apply(disguise: LauncherDisguise) = true
        })
    }

    @Test
    fun `backup switches are serialized independently and empty selection is rejected`() {
        val settingOnly = codec.createBackup(
            localSetting = LocalSetting(),
            comicCache = null,
            options = BackupContentOptions(includeLocalSetting = true, includeComicCache = false),
        )
        val cacheOnly = codec.createBackup(
            localSetting = null,
            comicCache = ComicCacheBackup(),
            options = BackupContentOptions(includeLocalSetting = false, includeComicCache = true),
        )

        assertEquals(false, codec.parseBackup(settingOnly).getOrThrow().meta.includeComicCache)
        assertEquals(true, codec.parseBackup(cacheOnly).getOrThrow().meta.includeComicCache)
        assertThrows(IllegalArgumentException::class.java) {
            codec.createBackup(null, null, BackupContentOptions(false, false))
        }
    }

    @Test
    fun `restore sorts chapters and reports single and multi chapter summary`() {
        val single = ComicGroupBackup(
            id = 10,
            name = "单章",
            authors = listOf("作者"),
            tags = emptyList(),
            chapters = listOf(ChapterBackup(11, "", 20)),
        )
        val multi = ComicGroupBackup(
            id = 20,
            name = "多章",
            authors = emptyList(),
            tags = emptyList(),
            chapters = listOf(
                ChapterBackup(22, "第二章", 20),
                ChapterBackup(21, "第一章", 10),
            ),
        )
        val backup = codec.parseBackup(
            codec.createBackup(
                LocalSetting(),
                ComicCacheBackup(listOf(single, multi)),
                BackupContentOptions(includeLocalSetting = false, includeComicCache = true),
            ),
        ).getOrThrow()
        val scheduler = RecordingScheduler()

        val summary = restoreBackup(
            backup = backup,
            includeSettings = false,
            groups = listOf(single, multi),
            settings = settingsManager(),
            downloads = scheduler,
            codec = codec,
        )

        assertEquals("已恢复：2 部漫画的缓存任务（共 3 章）", summary)
        assertEquals(listOf(10), scheduler.comics.map { it.id })
        assertEquals(listOf(21, 22), scheduler.chapters.single().second.map { it.id })
    }

    @Test
    fun `restore skips invalid groups and keeps titles with slashes`() {
        val slashTitle = ComicGroupBackup(
            id = 30,
            name = "A/B",
            authors = emptyList(),
            tags = emptyList(),
            chapters = listOf(ChapterBackup(31, "第一章", 1)),
        )
        val emptyChapters = ComicGroupBackup(
            id = 40,
            name = "空章",
            authors = emptyList(),
            tags = emptyList(),
            chapters = emptyList(),
        )
        val badChapterId = ComicGroupBackup(
            id = 50,
            name = "坏章",
            authors = emptyList(),
            tags = emptyList(),
            chapters = listOf(ChapterBackup(0, "零", 1)),
        )
        val backup = codec.parseBackup(
            codec.createBackup(
                localSetting = LocalSetting(),
                comicCache = ComicCacheBackup(listOf(slashTitle)),
                options = BackupContentOptions(includeLocalSetting = false, includeComicCache = true),
            ),
        ).getOrThrow()
        val scheduler = RecordingScheduler()

        val summary = restoreBackup(
            backup = backup,
            includeSettings = false,
            groups = listOf(slashTitle, emptyChapters, badChapterId),
            settings = settingsManager(),
            downloads = scheduler,
            codec = codec,
        )

        assertEquals("已恢复：1 部漫画的缓存任务（共 1 章）、跳过 2 部无效漫画", summary)
        assertEquals(listOf(30), scheduler.chapters.map { it.first.id })
        assertEquals(listOf(31), scheduler.chapters.single().second.map { it.id })
        assertTrue(scheduler.comics.isEmpty())
    }

    private class RecordingScheduler : BackupTaskScheduler {
        val comics = mutableListOf<Comic>()
        val chapters = mutableListOf<Pair<Comic, List<ComicChapter>>>()
        override fun downloadComic(comic: Comic) {
            comics += comic
        }
        override fun downloadChapters(parentComic: Comic, chapters: List<ComicChapter>) {
            this.chapters += parentComic to chapters
        }
    }
}
