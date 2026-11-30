package com.stash.data.download.export.di

import com.stash.core.data.taste.LibraryPathResolver
import com.stash.data.download.export.NavidromeLibraryPathResolver
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class LibraryPathResolverModule {

    @Binds
    @Singleton
    abstract fun bindLibraryPathResolver(impl: NavidromeLibraryPathResolver): LibraryPathResolver
}
