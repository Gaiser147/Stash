package com.stash.feature.muse

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * "Geschmack mit Discord teilen": off by default. While off, the taste-sync
 * worker sends nothing. Plain preferences — the flag and the last result are
 * not secret; the signed credential stays in [MuseCredentialStore].
 */
@Singleton
internal class MuseTastePreferences @Inject constructor(
    @ApplicationContext context: Context,
) {
    private val prefs = context.getSharedPreferences("muse_taste_sync", Context.MODE_PRIVATE)
    private val mutableState = MutableStateFlow(read())
    val state: StateFlow<MuseTasteShareState> = mutableState.asStateFlow()

    fun current(): MuseTasteShareState = mutableState.value

    fun setEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_ENABLED, enabled).apply()
        mutableState.value = read()
    }

    fun recordResult(result: String, at: Long = System.currentTimeMillis()) {
        prefs.edit().putString(KEY_RESULT, result).putLong(KEY_AT, at).apply()
        mutableState.value = read()
    }

    private fun read() = MuseTasteShareState(
        enabled = prefs.getBoolean(KEY_ENABLED, false),
        lastResult = prefs.getString(KEY_RESULT, null),
        lastResultAt = prefs.getLong(KEY_AT, 0L).takeIf { it > 0L },
    )

    private companion object {
        const val KEY_ENABLED = "enabled"
        const val KEY_RESULT = "last_result"
        const val KEY_AT = "last_result_at"
    }
}

internal data class MuseTasteShareState(
    val enabled: Boolean = false,
    val lastResult: String? = null,
    val lastResultAt: Long? = null,
)
