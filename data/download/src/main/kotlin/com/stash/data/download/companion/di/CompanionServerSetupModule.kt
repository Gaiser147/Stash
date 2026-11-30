package com.stash.data.download.companion.di

import com.stash.core.common.CompanionServerSetupSink
import com.stash.data.download.companion.CompanionServerSetupSinkImpl
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class CompanionServerSetupModule {
    @Binds
    @Singleton
    abstract fun bindCompanionServerSetupSink(impl: CompanionServerSetupSinkImpl): CompanionServerSetupSink
}
