package com.stash.data.download.companion

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.stash.core.auth.crypto.TinkEncryptionManager
import com.stash.data.download.export.NavidromeExportPreferences
import com.stash.data.download.navidrome.NavidromeServerPreferences
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class CompanionServerSetupSinkImplTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val encryption = mockk<TinkEncryptionManager>().also { manager ->
        every { manager.encrypt(any()) } answers {
            firstArg<ByteArray>().map { (it.toInt() xor 0x5A).toByte() }.toByteArray()
        }
        every { manager.decrypt(any()) } answers {
            firstArg<ByteArray>().map { (it.toInt() xor 0x5A).toByte() }.toByteArray()
        }
    }
    private val account = NavidromeServerPreferences(context, encryption)
    private val export = NavidromeExportPreferences(context, encryption)
    private val sink = CompanionServerSetupSinkImpl(account, export)

    @Test fun `Muse setup persists encrypted connections and preserves schedule choices`() = runTest {
        account.clearConnection()
        export.clearConnection()
        account.setScrobbleEnabled(false)
        export.setWifiOnly(false)
        export.setChargingOnly(false)

        sink.acceptNavidromeAccount("https://music.example.test/", "leo", "fixture-password")
        sink.acceptIngestConnection("https://music.example.test/stash-ingest/", "fixture-token")

        val savedAccount = account.current()
        assertEquals("https://music.example.test", savedAccount.serverUrl)
        assertEquals("leo", savedAccount.username)
        assertEquals("fixture-password", savedAccount.password)
        assertTrue(savedAccount.configured)
        assertTrue(savedAccount.configuredByMuse)
        assertFalse(savedAccount.scrobbleEnabled)
        val savedExport = export.current()
        assertEquals("https://music.example.test/stash-ingest", savedExport.serverUrl)
        assertEquals("fixture-token", savedExport.token)
        assertTrue(savedExport.configuredByMuse)
        assertFalse(savedExport.enabled)
        assertFalse(savedExport.wifiOnly)
        assertFalse(savedExport.chargingOnly)
        assertFalse(context.filesDir.resolve("datastore/navidrome_server_preferences.preferences_pb").readText().contains("fixture-password"))
        assertFalse(context.filesDir.resolve("datastore/navidrome_export_preferences.preferences_pb").readText().contains("fixture-token"))

        export.setEnabled(true)
        sink.acceptIngestConnection("https://other.example.test/stash-ingest", "replacement-token")
        assertTrue(export.current().enabled)

        // Manual saves remain available and clear the provenance hint.
        account.saveConnection("https://music.example.test", "leo-edited", "")
        export.saveConnection("https://other.example.test/stash-ingest", "")
        assertEquals("fixture-password", account.current().password)
        assertFalse(account.current().configuredByMuse)
        assertFalse(export.current().configuredByMuse)
        sink.acceptNavidromeAccount("https://music.example.test", "leo", "new-password")
        sink.acceptIngestConnection("https://music.example.test/stash-ingest", "new-token")
        account.clearConnection()
        export.clearConnection()
        assertFalse(account.current().configuredByMuse)
        assertFalse(export.current().configuredByMuse)
    }
}
