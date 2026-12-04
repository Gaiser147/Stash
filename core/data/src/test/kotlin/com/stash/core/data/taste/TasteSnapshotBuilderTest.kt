package com.stash.core.data.taste

import com.stash.core.data.autoplay.AutoplayRanker
import com.stash.core.data.db.dao.ListeningEventDao
import com.stash.core.data.db.dao.TrackBlocklistDao
import com.stash.core.data.db.dao.TrackDao
import com.stash.core.data.db.dao.TrackSkipEventDao
import com.stash.core.data.db.dao.TrackSkipStats
import com.stash.core.data.db.entity.TrackEntity
import com.stash.core.data.lastfm.LastFmApiClient
import com.stash.core.data.lastfm.LastFmSimilarArtist
import com.stash.core.data.mix.TrackSignals
import com.stash.core.data.sync.TrackMatcher
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TasteSnapshotBuilderTest {

    private val now = 1_800_000_000_000L
    private val liked = TrackEntity(id = 1, title = "Calabria", artist = "Lucky Demon", stashLikedAt = 1L,
        filePath = "/music/calabria.opus", isDownloaded = true, durationMs = 160_000)
    private val played = TrackEntity(id = 2, title = "Inferno", artist = "Syrex")
    private val ignored = TrackEntity(id = 3, title = "Never", artist = "Nobody")

    private fun builder(): TasteSnapshotBuilder {
        val trackDao = mockk<TrackDao> { coEvery { getAllPlayable(true) } returns listOf(liked, played, ignored) }
        val events = mockk<ListeningEventDao> {
            coEvery { getPlayCountsSinceWithLatest(any()) } returns listOf(
                ListeningEventDao.TrackPlayCountWithLatest(2, plays = 5, latestPlayedAt = now - 1000),
            )
            coEvery { getAllTransitions(any(), any(), any(), any()) } returns listOf(
                ListeningEventDao.TrackTransition(fromTrackId = 2, toTrackId = 1, plays = 3),
                // Track 3 isn't in the snapshot, so this pair must be dropped.
                ListeningEventDao.TrackTransition(fromTrackId = 3, toTrackId = 1, plays = 9),
            )
            coEvery { getTopArtistsSince(any(), any()) } returns listOf(
                ListeningEventDao.ArtistPlayCount("Syrex", 10),
                ListeningEventDao.ArtistPlayCount("Lucky Demon", 5),
            )
        }
        val skips = mockk<TrackSkipEventDao> {
            coEvery { getSkipStatsSince(any(), any()) } returns listOf(TrackSkipStats(trackId = 2, skips = 1, plays = 3))
        }
        val signals = mockk<TrackSignals> {
            coEvery { affinity(any()) } returns mapOf(2L to 0.6f)
            coEvery { skipPenalty(any()) } returns emptyMap()
            coEvery { userTagVector() } returns mapOf("nightcore" to 0.8f, "techno" to 0.6f)
            coEvery { tagsOf(any()) } returns mapOf("nightcore" to 1f)
        }
        val lastFm = mockk<LastFmApiClient> {
            coEvery { getSimilarArtists(any(), any()) } returns Result.success(listOf(LastFmSimilarArtist("Nightcore Hits", 0.7f)))
        }
        val blocklist = mockk<TrackBlocklistDao> { coEvery { getAllKeys() } returns listOf("x|y") }
        val paths = mockk<LibraryPathResolver> {
            every { libraryPath(any()) } answers { if (firstArg<TrackEntity>().id == 1L) "Stash/lucky-demon/singles/calabria.opus" else null }
        }
        return TasteSnapshotBuilder(trackDao, events, skips, blocklist, signals, TrackMatcher(), lastFm, paths)
    }

    @Test fun `snapshot carries liked and played songs with the engine's numbers`() = runTest {
        val snapshot = builder().build(now)

        assertEquals("taste-snapshot.v1", snapshot.contract)
        assertEquals(listOf("Calabria", "Inferno"), snapshot.tracks.map { it.title })
        val calabria = snapshot.tracks.first()
        assertTrue(calabria.liked)
        assertEquals(0.2f, calabria.affinity, 1e-6f) // like boost only
        assertEquals("Stash/lucky-demon/singles/calabria.opus", calabria.libraryPath)
        assertEquals(0.5f, calabria.completion, 0f) // no history = neutral
        val inferno = snapshot.tracks.last()
        assertEquals(0.75f, inferno.completion, 1e-6f) // 3 plays, 1 skip
        assertNotNull(inferno.lastPlayedAt)
        assertEquals(AutoplayRanker.W_SESSION, snapshot.algorithm.weights["session"])
    }

    @Test fun `transitions only reference songs inside the snapshot`() = runTest {
        val snapshot = builder().build(now)
        assertEquals(1, snapshot.transitions.size)
        assertEquals(3, snapshot.transitions.single().plays)
        assertEquals(snapshot.tracks.first().key, snapshot.transitions.single().to)
    }

    @Test fun `artists are relative to the top artist and carry neighbours`() = runTest {
        val snapshot = builder().build(now)
        assertEquals(listOf(1f, 0.5f), snapshot.artists.map { it.affinity })
        assertEquals("Nightcore Hits", snapshot.artists.first().neighbours.single().name)
        assertEquals(listOf("x|y"), snapshot.blocklist)
    }

    @Test fun `encodes without nulls and stays small`() = runTest {
        val json = MuseTasteSyncWorker.JSON.encodeToString(builder().build(now))
        assertTrue(json.contains("\"contract\":\"taste-snapshot.v1\""))
        assertFalse(json.contains("null"))
        assertTrue(json.length < MuseTasteSyncWorker.MAX_BODY_BYTES)
    }
}
