package com.par9uet.jm.di

import com.par9uet.jm.repository.OfficialTagRepository
import com.par9uet.jm.repository.impl.OfficialTagRepositoryImpl
import com.par9uet.jm.ui.viewModel.OfficialTagsViewModel
import com.par9uet.jm.session.UserContentRepository
import com.par9uet.jm.session.UserRepository
import com.par9uet.jm.repository.impl.UserRepositoryImpl
import com.par9uet.jm.ui.viewModel.UserViewModel
import org.koin.core.module.dsl.viewModel
import org.koin.dsl.binds
import org.koin.dsl.module

val userModule = module {
    single<OfficialTagRepository> { OfficialTagRepositoryImpl(get()) }
    viewModel { OfficialTagsViewModel(get(), get(), get()) }
    single { UserRepositoryImpl(get(), get()) } binds arrayOf(UserRepository::class, UserContentRepository::class)

    viewModel { UserViewModel(get(), get(), get(), get(), get(), get(), get(), get(), get(), get(), get()) }
}
