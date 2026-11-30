package com.stash.feature.muse

import android.content.Context
import com.stash.core.common.AcquisitionTokenSink
import com.stash.core.common.CompanionServerSetupSink
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MuseNavidromeSetupTest {
    private val credential = MusePairedCredential(
        device = MusePublicDevice("device", "Phone", "1", "android", "sync_device", "active", "fingerprint", createdAt = "2026-01-01T00:00:00Z"),
        grant = MusePublicGrant("guild", listOf("player:read", MUSE_NAVIDROME_SCOPE), "active"),
        accessToken = "test-access", accessTokenExpiresAt = "2099-01-01T00:00:00Z",
        refreshToken = "test-refresh", refreshTokenExpiresAt = "2099-01-01T00:00:00Z",
    )
    private var stored = MuseStoredState(endpoint = "https://muse.example.test", credential = credential)
    private val credentials = mockk<MuseCredentialStore> {
        coEvery { current() } answers { stored }
        every { state } returns flowOf(MuseStoredState())
    }
    private val identity = mockk<MuseDeviceIdentity> {
        every { sign(any()) } returns "test-signature"
        every { publicIdentity() } returns MuseDevicePublicIdentity("spki", "fingerprint", MusePublicJwk(x = "x", y = "y"))
    }
    private val sink = RecordingSetupSink()
    private var status = 200
    private var responseBody = ready(ingest = true)
    private var capability = true
    private val requests = mutableListOf<Request>()
    private val client = OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        requests += request
        val isCapabilities = request.url.encodedPath.endsWith("/capabilities")
        val body = if (isCapabilities) {
            """{"contract":"muse-companion/v1","capabilities":${if (capability) "[\"navidrome_account\"]" else "[]"}}"""
        } else responseBody
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
            .code(if (isCapabilities) 200 else status).message("fixture")
            .body(body.toResponseBody("application/json".toMediaType())).build()
    }.build()
    private val repository = MuseCompanionRepository(
        mockk<Context>(), MuseCompanionApi(client, identity), credentials, identity,
        mockk<MusePrivateManifestAdapter>(), mockk<AcquisitionTokenSink>(), sink,
    )

    @Test fun `ready saves account and optional ingest using signed empty POST`() = runTest {
        assertEquals(MuseNavidromeSetupResult.Configured("leo", true), repository.setUpNavidrome())
        assertEquals(listOf("https://music.example.test", "leo", "test-password"), sink.account)
        assertEquals(listOf("https://music.example.test/stash-ingest", "test-token"), sink.ingest)
        val request = requests.last()
        assertEquals("/companion/v1/navidrome/account", request.url.encodedPath)
        assertEquals("POST", request.method)
        assertEquals("{}", Buffer().also { request.body!!.writeTo(it) }.readUtf8())
        assertEquals("Bearer test-access", request.header("Authorization"))
        assertEquals("test-signature", request.header("X-Muse-Signature"))
        assertTrue(request.header("X-Muse-Timestamp") != null)
        assertTrue(request.header("X-Muse-Nonce") != null)
        assertEquals(MuseNavidromeSetupResult.Configured("leo", true), repository.lastNavidromeSetup)
    }

    @Test fun `ready without ingest configures only account`() = runTest {
        responseBody = ready(ingest = false)
        assertEquals(MuseNavidromeSetupResult.Configured("leo", false), repository.setUpNavidrome())
        assertEquals("leo", sink.account?.get(1))
        assertEquals(null, sink.ingest)
    }

    @Test fun `omitted ingest preserves an existing upload connection`() = runTest {
        sink.ingest = listOf("https://existing.example.test/stash-ingest", "existing-token")
        responseBody = ready(ingest = false)
        assertEquals(MuseNavidromeSetupResult.Configured("leo", false), repository.setUpNavidrome())
        assertEquals(listOf("https://existing.example.test/stash-ingest", "existing-token"), sink.ingest)
    }

    @Test fun `403 and 404 are not supported`() = runTest {
        for (code in listOf(403, 404)) {
            status = code
            responseBody = """{"error":"unavailable"}"""
            assertEquals(MuseNavidromeSetupResult.NotSupported, repository.setUpNavidrome())
        }
        assertEquals(null, sink.account)
    }

    @Test fun `503 is a visible failure without forwarding server error text`() = runTest {
        status = 503
        responseBody = """{"error":"test-password test-token"}"""
        val result = repository.setUpNavidrome()
        assertTrue(result is MuseNavidromeSetupResult.Failed)
        assertFalse((result as MuseNavidromeSetupResult.Failed).message.contains("test-password"))
        assertEquals(null, sink.account)
    }

    @Test fun `old pairing without scope does not contact server`() = runTest {
        stored = stored.copy(credential = credential.copy(grant = credential.grant.copy(scopes = listOf("player:read"))))
        assertEquals(MuseNavidromeSetupResult.NotSupported, repository.setUpNavidrome())
        assertTrue(requests.isEmpty())
    }

    @Test fun `missing capability never calls account endpoint`() = runTest {
        capability = false
        assertEquals(MuseNavidromeSetupResult.NotSupported, repository.setUpNavidrome())
        assertEquals(1, requests.size)
        assertEquals(null, sink.account)
    }

    @Test fun `invalid contract or empty credentials never reach sink`() = runTest {
        for (body in listOf(ready(false).replace("navidrome-account.v1", "unknown"), ready(false).replace("test-password", ""))) {
            responseBody = body
            assertTrue(repository.setUpNavidrome() is MuseNavidromeSetupResult.Failed)
            assertEquals(null, sink.account)
        }
    }

    @Test fun `invalid ingest leaves both existing connections untouched`() = runTest {
        sink.account = listOf("https://existing.example.test", "existing-user", "existing-password")
        sink.ingest = listOf("https://existing.example.test/stash-ingest", "existing-token")
        for (url in listOf(
            "http://music.example.test/stash-ingest", "https://user:pw@music.example.test/stash-ingest",
            "https://music.example.test/stash-ingest?token=secret", "https://music.example.test/stash-ingest#fragment",
            "https://music.example.test:99999/stash-ingest", "https://music.example.test/bad path",
        )) {
            responseBody = ready(true).replace("https://music.example.test/stash-ingest", url)
            assertTrue(repository.setUpNavidrome() is MuseNavidromeSetupResult.Failed)
            assertEquals(listOf("https://existing.example.test", "existing-user", "existing-password"), sink.account)
            assertEquals(listOf("https://existing.example.test/stash-ingest", "existing-token"), sink.ingest)
        }
    }

    @Test fun `local storage failure is recorded without leaking credential text`() = runTest {
        sink.fail = true
        val result = repository.setUpNavidrome() as MuseNavidromeSetupResult.Failed
        assertFalse(result.message.contains("test-password"))
        assertEquals(result, repository.lastNavidromeSetup)
    }

    @Test fun `manual setup propagates cancellation`() = runTest {
        sink.cancel = true
        var cancelled = false
        try {
            repository.setUpNavidrome()
        } catch (_: CancellationException) {
            cancelled = true
        }
        assertTrue(cancelled)
    }

    @Test fun `setup failure never fails successful pairing`() = runTest {
        val paired = MusePairingPairedResponse(
            MUSE_COMPANION_CONTRACT, "paired", credential.device, credential.grant,
            credential.accessToken, credential.accessTokenExpiresAt,
            credential.refreshToken, credential.refreshTokenExpiresAt,
        )
        stored = stored.copy(credential = null, pendingPairing = MusePendingPairing("pending", "12345678", "secret", "2099-01-01T00:00:00Z"))
        responseBody = MuseCompanionJson.encodeToString(MusePairingPairedResponse.serializer(), paired)
        coEvery { credentials.savePaired(any(), any()) } coAnswers {
            stored = stored.copy(credential = credential, pendingPairing = null)
            status = 503
            responseBody = """{"error":"navidrome_account_unavailable"}"""
        }

        assertTrue(repository.pollPairing() is MusePairingPollResult.Paired)
        assertEquals("device", stored.credential?.device?.id)
        assertTrue(repository.lastNavidromeSetup is MuseNavidromeSetupResult.Failed)
    }

    @Test fun `pairing cancellation after credential save still completes setup`() = runTest {
        val paired = MusePairingPairedResponse(
            MUSE_COMPANION_CONTRACT, "paired", credential.device, credential.grant,
            credential.accessToken, credential.accessTokenExpiresAt,
            credential.refreshToken, credential.refreshTokenExpiresAt,
        )
        stored = stored.copy(credential = null, pendingPairing = MusePendingPairing("pending", "12345678", "secret", "2099-01-01T00:00:00Z"))
        responseBody = MuseCompanionJson.encodeToString(MusePairingPairedResponse.serializer(), paired)
        val job = launch {
            coEvery { credentials.savePaired(any(), any()) } coAnswers {
                stored = stored.copy(credential = credential, pendingPairing = null)
                responseBody = ready(true)
                // Simulate the stored-state collector cancelling the pairing job.
                this@launch.cancel()
                yield()
            }
            repository.pollPairing()
        }
        job.join()
        assertEquals(MuseNavidromeSetupResult.Configured("leo", true), repository.lastNavidromeSetup)
        assertEquals("leo", sink.account?.get(1))
        assertEquals("test-token", sink.ingest?.get(1))
    }

    private class RecordingSetupSink : CompanionServerSetupSink {
        var account: List<String>? = null
        var ingest: List<String>? = null
        var fail = false
        var cancel = false
        override suspend fun acceptNavidromeAccount(url: String, username: String, password: String) {
            yield()
            if (cancel) throw CancellationException("cancelled")
            if (fail) error("test-password must never be shown")
            account = listOf(url, username, password)
        }
        override suspend fun acceptIngestConnection(url: String, token: String) {
            yield()
            ingest = listOf(url, token)
        }
    }

    private fun ready(ingest: Boolean): String =
        """{"contract":"navidrome-account.v1","status":"ready","navidrome":{"url":"https://music.example.test","username":"leo","password":"test-password","created":true}${if (ingest) ",\"ingest\":{\"url\":\"https://music.example.test/stash-ingest\",\"token\":\"test-token\"}" else ""}}"""
}
