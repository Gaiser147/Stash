package com.stash.core.data.taste

import com.stash.core.data.autoplay.AutoplayRanker
import com.stash.core.data.autoplay.AutoplaySession
import com.stash.core.data.autoplay.LibraryCandidateSource
import com.stash.core.data.db.dao.ListeningEventDao
import com.stash.core.data.db.dao.TrackBlocklistDao
import com.stash.core.data.db.dao.TrackDao
import com.stash.core.data.db.dao.TrackSkipEventDao
import com.stash.core.data.db.entity.TrackEntity
import com.stash.core.data.lastfm.LastFmApiClient
import com.stash.core.data.mix.TrackSignals
import com.stash.core.data.sync.TrackMatcher
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Produces the user's [TasteSnapshot] from the same signals the autoplay
 * engine ranks with, so the Muse bot can continue a Discord queue the way
 * Stash would continue it on the phone.
 */
@Singleton
class TasteSnapshotBuilder @Inject constructor(
    private val trackDao: TrackDao,
    private val listeningEventDao: ListeningEventDao,
    private val trackSkipEventDao: TrackSkipEventDao,
    private val blocklistDao: TrackBlocklistDao,
    private val signals: TrackSignals,
    private val matcher: TrackMatcher,
    private val lastFm: LastFmApiClient,
    private val paths: LibraryPathResolver,
) {

    suspend fun build(now: Long = System.currentTimeMillis()): TasteSnapshot {
        val pool = trackDao.getAllPlayable(includeStreamable = true)
        val affinity = signals.affinity(pool)
        val skipPenalty = chunked(pool) { signals.skipPenalty(it) }
        val completion = completionFromSkips(pool, now)
        val lastPlayed = listeningEventDao.getPlayCountsSinceWithLatest(now - TrackSignals.AFFINITY_WINDOW_MS)
            .associate { it.trackId to it.latestPlayedAt }

        fun liked(t: TrackEntity) = t.stashLikedAt != null || t.lastfmUserLoved
        fun taste(t: TrackEntity): Float {
            val loved = if (liked(t)) LibraryCandidateSource.LOVED_BOOST else 0f
            return ((affinity[t.id] ?: 0f) + loved).coerceIn(0f, 1f)
        }

        // Everything liked, then the strongest long-term picks.
        val selected = LinkedHashMap<Long, TrackEntity>()
        pool.filter(::liked).take(MAX_TRACKS).forEach { selected[it.id] = it }
        pool.asSequence()
            .filter { it.id !in selected && taste(it) > 0f }
            .sortedByDescending(::taste)
            .take((MAX_TRACKS - selected.size).coerceAtLeast(0))
            .forEach { selected[it.id] = it }

        val keys = HashMap<Long, String>(selected.size)
        val tracks = selected.values.map { t ->
            val key = AutoplaySession.keyOf(matcher, t.artist, t.title)
            keys[t.id] = key
            TasteSnapshot.TrackTaste(
                key = key,
                artist = t.artist,
                title = t.title,
                album = t.album.takeIf(String::isNotBlank),
                durationSec = (t.durationMs / 1000).toInt().takeIf { it > 0 },
                libraryPath = paths.libraryPath(t),
                affinity = taste(t),
                completion = completion[t.id] ?: NEUTRAL_COMPLETION,
                skipPenalty = skipPenalty[t.id] ?: 0f,
                liked = liked(t),
                tags = signals.tagsOf(t.id).entries
                    .sortedByDescending { it.value }
                    .take(MAX_TAGS_PER_TRACK)
                    .map { TasteSnapshot.Weighted(it.key, it.value) },
                lastPlayedAt = lastPlayed[t.id]?.let { Instant.ofEpochMilli(it).toString() },
            )
        }

        // Transitions only between songs Muse will also know about.
        val transitions = listeningEventDao.getAllTransitions(
            sinceMs = now - TrackSignals.AFFINITY_WINDOW_MS,
            windowMs = LibraryCandidateSource.TRANSITION_WINDOW_MS,
            limit = MAX_TRANSITIONS,
        ).mapNotNull { row ->
            val from = keys[row.fromTrackId] ?: return@mapNotNull null
            val to = keys[row.toTrackId] ?: return@mapNotNull null
            TasteSnapshot.Transition(from, to, row.plays)
        }

        return TasteSnapshot(
            generatedAt = Instant.ofEpochMilli(now).toString(),
            algorithm = algorithm(),
            tagVector = signals.userTagVector().entries
                .sortedByDescending { it.value }
                .take(MAX_TAGS)
                .map { TasteSnapshot.Weighted(it.key, it.value) },
            artists = artists(now),
            tracks = tracks,
            transitions = transitions,
            blocklist = runCatching { blocklistDao.getAllKeys() }.getOrDefault(emptyList()),
        )
    }

    private suspend fun artists(now: Long): List<TasteSnapshot.ArtistTaste> {
        val rows = listeningEventDao.getTopArtistsSince(now - TrackSignals.AFFINITY_WINDOW_MS, limit = MAX_ARTISTS)
        val max = rows.maxOfOrNull { it.plays }?.coerceAtLeast(1) ?: return emptyList()
        return rows.map { row ->
            // Cached Last.fm lookups (the autoplay engine asks the same question).
            val neighbours = lastFm.getSimilarArtists(row.artist, limit = NEIGHBOURS_PER_ARTIST)
                .getOrDefault(emptyList())
                .map { TasteSnapshot.Neighbour(it.name, it.match.coerceIn(0f, 1f)) }
            TasteSnapshot.ArtistTaste(row.artist, row.plays.toFloat() / max, neighbours)
        }
    }

    /**
     * Completion as "share of encounters that weren't skipped" over the
     * completion window. The recorder marks every threshold play as completed,
     * so `completed_at` alone can't tell a finished song from a half-heard one;
     * plays-vs-skips can.
     */
    private suspend fun completionFromSkips(pool: List<TrackEntity>, now: Long): Map<Long, Float> =
        chunked(pool) { part ->
            trackSkipEventDao.getSkipStatsSince(part.map { it.id }, now - TrackSignals.COMPLETION_WINDOW_MS)
                .mapNotNull { row ->
                    val total = row.plays + row.skips
                    if (total <= 0) null else row.trackId to row.plays.toFloat() / total
                }
                .toMap()
        }

    /** SQLite caps bound variables; keep IN (…) lists small. */
    private suspend fun <V> chunked(
        pool: List<TrackEntity>,
        block: suspend (List<TrackEntity>) -> Map<Long, V>,
    ): Map<Long, V> {
        val out = HashMap<Long, V>()
        for (part in pool.chunked(SQL_CHUNK)) out.putAll(block(part))
        return out
    }

    private fun algorithm() = TasteSnapshot.Algorithm(
        weights = mapOf(
            "session" to AutoplayRanker.W_SESSION,
            "affinity" to AutoplayRanker.W_AFFINITY,
            "transition" to AutoplayRanker.W_TRANSITION,
            "completion" to AutoplayRanker.W_COMPLETION,
            "lastFm" to AutoplayRanker.W_LASTFM,
            "flow" to AutoplayRanker.W_FLOW,
        ),
        temperature = AutoplayRanker.TEMPERATURE,
        artistGap = AutoplayRanker.ARTIST_GAP,
        tagShare = LibraryCandidateSource.TAG_SHARE,
        lovedBoost = LibraryCandidateSource.LOVED_BOOST,
        recentPenalty = LibraryCandidateSource.RECENT_PENALTY,
    )

    companion object {
        const val MAX_TRACKS = 3000
        const val MAX_TAGS_PER_TRACK = 5
        const val MAX_TAGS = 50
        const val MAX_ARTISTS = 30
        const val NEIGHBOURS_PER_ARTIST = 30
        const val MAX_TRANSITIONS = 2000
        const val NEUTRAL_COMPLETION = 0.5f
        private const val SQL_CHUNK = 500
    }
}

/**
 * Where a library row sits inside the Navidrome library (`Stash/<artist>/
 * <album>/<title>.<ext>`), when the Navidrome export uploaded it. Lives in
 * `:data:download`, which owns the export path rules.
 */
interface LibraryPathResolver {
    fun libraryPath(track: TrackEntity): String?
}
