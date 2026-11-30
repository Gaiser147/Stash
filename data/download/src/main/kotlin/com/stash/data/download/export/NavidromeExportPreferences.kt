package com.stash.data.download.export

import android.content.Context
import android.util.Base64
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.stash.core.auth.crypto.TinkEncryptionManager
import dagger.hilt.android.qualifiers.ApplicationContext
import java.net.URI
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.navidromeExportDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "navidrome_export_preferences",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
)

/** See [NavidromeExportPreferences.fullExportProgress]. */
data class NavidromeFullExportProgress(
    val afterTrackId: Long = Long.MIN_VALUE,
    val retryTrackIds: Set<Long> = emptySet(),
)

data class NavidromeExportConfig(
    val enabled: Boolean,
    val serverUrl: String,
    val token: String,
    val wifiOnly: Boolean,
    val chargingOnly: Boolean,
    val lastAttemptAt: Long,
    val lastSuccessAt: Long,
    val lastResult: String,
    val tokenDecryptionFailed: Boolean = false,
    val configuredByMuse: Boolean = false,
) {
    val tokenConfigured: Boolean get() = token.isNotBlank()
    val configured: Boolean get() =
        enabled && NavidromeEndpoint.normalize(serverUrl) != null && tokenConfigured
}

object NavidromeEndpoint {
    /**
     * Accept only an origin/path over HTTPS, without credentials, query, or
     * fragment. The returned value has no trailing slash.
     */
    fun normalize(raw: String): String? {
        val value = raw.trim().trimEnd('/')
        val uri = runCatching { URI(value) }.getOrNull() ?: return null
        if (uri.scheme?.lowercase() != "https" || uri.host.isNullOrBlank()) return null
        if (uri.rawUserInfo != null || uri.rawQuery != null || uri.rawFragment != null) return null
        if (uri.port !in listOf(-1, 443) && uri.port !in 1..65535) return null
        return value
    }
}

@Singleton
class NavidromeExportPreferences @Inject constructor(
    @ApplicationContext private val context: Context,
    private val encryption: TinkEncryptionManager,
) {
    private object Keys {
        val enabled = booleanPreferencesKey("enabled")
        val serverUrl = stringPreferencesKey("server_url")
        val encryptedToken = stringPreferencesKey("token_encrypted_v2")
        val legacyPlaintextToken = stringPreferencesKey("token")
        val wifiOnly = booleanPreferencesKey("wifi_only")
        val chargingOnly = booleanPreferencesKey("charging_only")
        val lastAttemptAt = longPreferencesKey("last_attempt_at")
        val lastSuccessAt = longPreferencesKey("last_success_at")
        val lastResult = stringPreferencesKey("last_result")
        val fullExportServer = stringPreferencesKey("full_export_server")
        val fullExportAfterTrackId = longPreferencesKey("full_export_after_track_id")
        val fullExportRetryIds = stringSetPreferencesKey("full_export_retry_track_ids")
        val featuresServer = stringPreferencesKey("audio_features_server")
        val featuresAfter = longPreferencesKey("audio_features_after_seq")
        val configuredByMuse = booleanPreferencesKey("configured_by_muse")
    }

    val config: Flow<NavidromeExportConfig> = context.navidromeExportDataStore.data.map(::decode)

    suspend fun current(): NavidromeExportConfig {
        val prefs = context.navidromeExportDataStore.data.first()
        val legacyToken = prefs[Keys.legacyPlaintextToken].orEmpty()
        if (prefs[Keys.encryptedToken].isNullOrBlank() && legacyToken.isNotBlank()) {
            val encrypted = encryptToken(legacyToken)
            context.navidromeExportDataStore.edit {
                it[Keys.encryptedToken] = encrypted
                it.remove(Keys.legacyPlaintextToken)
            }
            return decode(prefs).copy(token = legacyToken)
        }
        return decode(prefs)
    }

    suspend fun saveConnection(serverUrl: String, replacementToken: String, configuredByMuse: Boolean = false) {
        val normalized = requireNotNull(NavidromeEndpoint.normalize(serverUrl)) {
            "Use an HTTPS ingest URL without credentials, query parameters, or a fragment."
        }
        val existing = current().token
        val token = replacementToken.trim().ifBlank { existing }
        require(token.isNotBlank()) { "An ingest token is required." }
        val encrypted = encryptToken(token)
        context.navidromeExportDataStore.edit {
            it[Keys.serverUrl] = normalized
            it[Keys.encryptedToken] = encrypted
            it.remove(Keys.legacyPlaintextToken)
            it[Keys.lastResult] = "configuration_saved"
            it[Keys.configuredByMuse] = configuredByMuse
        }
    }

    suspend fun clearConnection() {
        context.navidromeExportDataStore.edit {
            it[Keys.enabled] = false
            it.remove(Keys.serverUrl)
            it.remove(Keys.encryptedToken)
            it.remove(Keys.legacyPlaintextToken)
            it[Keys.lastResult] = "configuration_cleared"
            it.remove(Keys.configuredByMuse)
        }
    }

    suspend fun setEnabled(enabled: Boolean) {
        if (enabled) {
            val current = current()
            require(NavidromeEndpoint.normalize(current.serverUrl) != null && current.tokenConfigured) {
                "Configure the HTTPS endpoint and token before enabling export."
            }
        }
        context.navidromeExportDataStore.edit { it[Keys.enabled] = enabled }
    }

    suspend fun setWifiOnly(enabled: Boolean) {
        context.navidromeExportDataStore.edit { it[Keys.wifiOnly] = enabled }
    }

    suspend fun setChargingOnly(enabled: Boolean) {
        context.navidromeExportDataStore.edit { it[Keys.chargingOnly] = enabled }
    }

    suspend fun recordAttempt(now: Long = System.currentTimeMillis()) {
        context.navidromeExportDataStore.edit {
            it[Keys.lastAttemptAt] = now
            it[Keys.lastResult] = RESULT_EXPORT_IN_PROGRESS
        }
    }

    /**
     * Where a full export stands for [serverUrl]: every track up to
     * [NavidromeFullExportProgress.afterTrackId] (in id order) was attempted,
     * and [NavidromeFullExportProgress.retryTrackIds] are the ones among them
     * that hit a retryable failure. Android stops long background work and
     * WorkManager restarts it; without this every restart began again with
     * the first song and the playlists at the end were never sent. Progress
     * saved for another server is ignored.
     */
    suspend fun fullExportProgress(serverUrl: String): NavidromeFullExportProgress {
        val prefs = context.navidromeExportDataStore.data.first()
        if (prefs[Keys.fullExportServer] != serverUrl) return NavidromeFullExportProgress()
        return NavidromeFullExportProgress(
            afterTrackId = prefs[Keys.fullExportAfterTrackId] ?: Long.MIN_VALUE,
            retryTrackIds = prefs[Keys.fullExportRetryIds].orEmpty().mapNotNullTo(HashSet()) { it.toLongOrNull() },
        )
    }

    suspend fun saveFullExportProgress(serverUrl: String, progress: NavidromeFullExportProgress) {
        context.navidromeExportDataStore.edit {
            it[Keys.fullExportServer] = serverUrl
            it[Keys.fullExportAfterTrackId] = progress.afterTrackId
            it[Keys.fullExportRetryIds] = progress.retryTrackIds.mapTo(HashSet()) { id -> id.toString() }
        }
    }

    suspend fun clearFullExportProgress() {
        context.navidromeExportDataStore.edit {
            it.remove(Keys.fullExportServer)
            it.remove(Keys.fullExportAfterTrackId)
            it.remove(Keys.fullExportRetryIds)
        }
    }

    /** Paging cursor for `GET /v1/features` on [serverUrl]; 0 for another server. */
    suspend fun audioFeaturesCursor(serverUrl: String): Long {
        val prefs = context.navidromeExportDataStore.data.first()
        return if (prefs[Keys.featuresServer] == serverUrl) prefs[Keys.featuresAfter] ?: 0L else 0L
    }

    suspend fun saveAudioFeaturesCursor(serverUrl: String, after: Long) {
        context.navidromeExportDataStore.edit {
            it[Keys.featuresServer] = serverUrl
            it[Keys.featuresAfter] = after
        }
    }

    suspend fun recordQueued(result: String) {
        context.navidromeExportDataStore.edit {
            it[Keys.lastResult] = result.take(80)
        }
    }

    suspend fun recordResult(result: String, successful: Boolean, now: Long = System.currentTimeMillis()) {
        context.navidromeExportDataStore.edit {
            it[Keys.lastAttemptAt] = now
            it[Keys.lastResult] = result.take(80)
            if (successful) it[Keys.lastSuccessAt] = now
        }
    }

    private fun decode(prefs: Preferences): NavidromeExportConfig {
        val encrypted = prefs[Keys.encryptedToken]
        val decryptedToken = encrypted?.takeIf(String::isNotBlank)?.let(::decryptToken)
        val tokenDecryptionFailed = !encrypted.isNullOrBlank() && decryptedToken == null
        val token = if (encrypted.isNullOrBlank()) {
            prefs[Keys.legacyPlaintextToken].orEmpty()
        } else {
            decryptedToken.orEmpty()
        }
        return NavidromeExportConfig(
            enabled = prefs[Keys.enabled] ?: false,
            serverUrl = prefs[Keys.serverUrl].orEmpty(),
            token = token,
            wifiOnly = prefs[Keys.wifiOnly] ?: true,
            chargingOnly = prefs[Keys.chargingOnly] ?: true,
            lastAttemptAt = prefs[Keys.lastAttemptAt] ?: 0L,
            lastSuccessAt = prefs[Keys.lastSuccessAt] ?: 0L,
            lastResult = prefs[Keys.lastResult].orEmpty(),
            tokenDecryptionFailed = tokenDecryptionFailed,
            configuredByMuse = prefs[Keys.configuredByMuse] ?: false,
        )
    }

    private fun encryptToken(token: String): String = Base64.encodeToString(
        encryption.encrypt(token.toByteArray(Charsets.UTF_8)),
        Base64.NO_WRAP,
    )

    private fun decryptToken(value: String): String? = runCatching {
        val encrypted = Base64.decode(value, Base64.NO_WRAP)
        encryption.decrypt(encrypted).toString(Charsets.UTF_8)
    }.getOrNull()

    companion object {
        const val RESULT_EXPORT_IN_PROGRESS = "export_in_progress"
        const val RESULT_FULL_EXPORT_QUEUED = "full_export_queued"
    }
}
