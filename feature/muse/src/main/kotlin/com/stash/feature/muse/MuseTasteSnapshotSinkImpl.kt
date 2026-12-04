package com.stash.feature.muse

import com.stash.core.common.TasteSnapshotSink
import com.stash.core.common.TasteSyncOutcome
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/** Sends the taste snapshot over the paired, signed Muse companion credential. */
@Singleton
internal class MuseTasteSnapshotSinkImpl @Inject constructor(
    private val repository: MuseCompanionRepository,
    private val preferences: MuseTastePreferences,
) : TasteSnapshotSink {

    override suspend fun isReady(): Boolean =
        preferences.current().enabled && repository.canSyncTaste()

    override suspend fun upload(json: ByteArray): TasteSyncOutcome = try {
        val result = repository.uploadTasteSnapshot(json)
        preferences.recordResult("${result.matchedCount}/${result.trackCount} Titel auf dem Server erkannt")
        TasteSyncOutcome.SENT
    } catch (error: MuseApiException) {
        preferences.recordResult("Muse antwortete ${error.statusCode}")
        when (error.statusCode) {
            400, 413, 422 -> TasteSyncOutcome.REJECTED
            401, 403, 404 -> TasteSyncOutcome.NOT_READY
            else -> TasteSyncOutcome.RETRY
        }
    } catch (_: IOException) {
        TasteSyncOutcome.RETRY
    } catch (error: IllegalStateException) {
        // Not paired, refresh expired, or the scope is missing.
        preferences.recordResult(error.message ?: "Nicht gekoppelt")
        TasteSyncOutcome.NOT_READY
    }
}
