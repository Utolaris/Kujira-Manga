package com.par9uet.jm.di

import androidx.room.Room
import com.par9uet.jm.database.AppDatabase
import com.par9uet.jm.database.appDatabaseMigrations
import com.par9uet.jm.download.atom.DownloadFiles
import com.par9uet.jm.download.atom.DownloadFileRemoval
import com.par9uet.jm.download.atom.DownloadContentFiles
import com.par9uet.jm.download.atom.DownloadContentStorage
import com.par9uet.jm.download.atom.DownloadCoverImages
import com.par9uet.jm.download.atom.CoilDownloadCoverImages
import com.par9uet.jm.download.atom.DownloadPageDecoder
import com.par9uet.jm.download.coordinator.DownloadComicCoordinator
import com.par9uet.jm.download.coordinator.DownloadFeedback
import com.par9uet.jm.download.coordinator.DeviceDownloadFeedback
import com.par9uet.jm.download.molecule.DownloadContentOperations
import com.par9uet.jm.download.molecule.DeviceDownloadContentOperations
import com.par9uet.jm.download.molecule.DownloadLibraryQueries
import com.par9uet.jm.download.molecule.DownloadTaskOperations
import com.par9uet.jm.reader.coordinator.ReaderImagePipeline
import com.par9uet.jm.reader.toReaderPage
import com.par9uet.jm.download.coordinator.DownloadManager
import com.par9uet.jm.download.DownloadWorkScheduler
import com.par9uet.jm.favorites.data.FavoriteStore
import com.par9uet.jm.ui.viewModel.DownloadComicDetailViewModel
import com.par9uet.jm.ui.viewModel.DownloadViewModel
import com.par9uet.jm.worker.DownloadComicWorker
import com.par9uet.jm.worker.WorkManagerDownloadWorkScheduler
import org.koin.android.ext.koin.androidContext
import org.koin.androidx.workmanager.dsl.worker
import org.koin.core.module.dsl.viewModel
import org.koin.dsl.module
import org.koin.dsl.bind


val databaseModule = module {
    single {
        Room.databaseBuilder(
            androidContext(),
            AppDatabase::class.java,
            "app_database"
        )
            .addMigrations(*appDatabaseMigrations.toTypedArray())
            .fallbackToDestructiveMigration(false)
            .build()
    }
    single { get<AppDatabase>().downloadComicDao() }
    single { get<AppDatabase>().favoriteComicDao() }
    single { get<AppDatabase>().favoriteFolderDao() }
    single { get<AppDatabase>().favoriteFolderMembershipDao() }
    single { get<AppDatabase>().favoriteMetadataDao() }
    single { get<AppDatabase>().favoriteMetadataTermDao() }
    single { get<AppDatabase>().favoriteSyncStateDao() }
    single { FavoriteStore(get(), get(), get(), get(), get(), get(), get()) }
    single<DownloadWorkScheduler> { WorkManagerDownloadWorkScheduler(androidContext()) }
    single<DownloadFileRemoval> { DownloadFiles(androidContext()) }
    single { DownloadTaskOperations(get(), get()) }
    single { DownloadLibraryQueries(get()) }
    single { DownloadManager(get(), get(), get(), get(), get()) }
    single<DownloadContentStorage> { DownloadContentFiles(androidContext()) }
    single<DownloadCoverImages> {
        CoilDownloadCoverImages(androidContext()) { get<com.par9uet.jm.coil.CoverImageLoaderHolder>().current() }
    }
    single<DownloadPageDecoder> {
        val pipeline = get<ReaderImagePipeline>()
        DownloadPageDecoder { image -> pipeline.loadForDownload(image.toReaderPage()).bitmap }
    }
    single<DownloadContentOperations> {
        DeviceDownloadContentOperations(get(), get(), get(), get(), get(), get())
    }
    single<DownloadFeedback> { DeviceDownloadFeedback(androidContext(), get(), get()) }
    single { DownloadComicCoordinator(get(), get(), get(), get()) } bind com.par9uet.jm.download.coordinator.DownloadExecutionControl::class
    viewModel { DownloadViewModel(get(), get(), get()) }
    viewModel { DownloadComicDetailViewModel(get(), get(), get()) }
    single<com.par9uet.jm.download.export.DownloadExportOperations> {
        com.par9uet.jm.download.export.DeviceDownloadExportOperations(androidContext())
    }
    viewModel { com.par9uet.jm.ui.viewModel.DownloadExportViewModel(get(), get()) }

    worker {
        DownloadComicWorker(
            get(), get(), get(),
        )
    }
}
