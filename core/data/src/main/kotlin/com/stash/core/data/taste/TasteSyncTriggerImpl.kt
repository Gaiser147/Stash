package com.stash.core.data.taste

import android.content.Context
import com.stash.core.common.TasteSyncTrigger
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class TasteSyncTriggerImpl @Inject constructor(
    @ApplicationContext private val context: Context,
) : TasteSyncTrigger {
    override fun syncNow() {
        MuseTasteSyncWorker.schedulePeriodic(context)
        MuseTasteSyncWorker.enqueueNow(context)
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class TasteSyncModule {
    @Binds
    @Singleton
    abstract fun bindTasteSyncTrigger(impl: TasteSyncTriggerImpl): TasteSyncTrigger
}
