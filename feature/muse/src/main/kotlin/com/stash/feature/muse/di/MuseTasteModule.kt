package com.stash.feature.muse.di

import com.stash.core.common.TasteSnapshotSink
import com.stash.feature.muse.MuseTasteSnapshotSinkImpl
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
internal abstract class MuseTasteModule {

    @Binds
    @Singleton
    abstract fun bindTasteSnapshotSink(impl: MuseTasteSnapshotSinkImpl): TasteSnapshotSink
}
