package com.stash.core.data.taste

import android.content.Context
import android.util.Log
import androidx.hilt.work.HiltWorker
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.stash.core.common.TasteSnapshotSink
import com.stash.core.common.TasteSyncOutcome
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.concurrent.TimeUnit

/**
 * Sends this user's [TasteSnapshot] to the Muse Discord bot, one-way, so
 * Discord autoplay picks songs the way Stash would. Runs daily on unmetered
 * networks and once right after the user turns sharing on; does nothing
 * while sharing is off or no device is paired.
 */
@HiltWorker
class MuseTasteSyncWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val builder: TasteSnapshotBuilder,
    private val sink: TasteSnapshotSink,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        if (!sink.isReady()) return Result.success()
        val body = runCatching { JSON.encodeToString(builder.build()).toByteArray(Charsets.UTF_8) }
            .getOrElse {
                Log.w(TAG, "could not build the taste snapshot", it)
                return Result.failure()
            }
        if (body.size > MAX_BODY_BYTES) {
            Log.w(TAG, "taste snapshot too large (${body.size} bytes); not sent")
            return Result.failure()
        }
        return when (sink.upload(body)) {
            TasteSyncOutcome.SENT, TasteSyncOutcome.NOT_READY -> Result.success()
            TasteSyncOutcome.RETRY -> Result.retry()
            TasteSyncOutcome.REJECTED -> Result.failure()
        }
    }

    companion object {
        private const val TAG = "MuseTasteSync"
        private const val PERIODIC_WORK = "muse-taste-sync"
        private const val NOW_WORK = "muse-taste-sync-now"

        /** Muse refuses larger documents; keep the same bound here. */
        const val MAX_BODY_BYTES = 2 * 1024 * 1024

        val JSON = Json {
            encodeDefaults = true
            explicitNulls = false
        }

        /** Daily, unmetered. Idempotent. */
        fun schedulePeriodic(context: Context) {
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                PERIODIC_WORK,
                ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<MuseTasteSyncWorker>(1, TimeUnit.DAYS)
                    .setConstraints(
                        Constraints.Builder()
                            .setRequiredNetworkType(NetworkType.UNMETERED)
                            .setRequiresBatteryNotLow(true)
                            .build(),
                    )
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.MINUTES)
                    .build(),
            )
        }

        /** Right away on any network, e.g. after the user turned sharing on. */
        fun enqueueNow(context: Context) {
            WorkManager.getInstance(context).enqueueUniqueWork(
                NOW_WORK,
                ExistingWorkPolicy.REPLACE,
                OneTimeWorkRequestBuilder<MuseTasteSyncWorker>()
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                    .build(),
            )
        }
    }
}
