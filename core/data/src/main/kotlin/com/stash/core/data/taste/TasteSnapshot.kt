package com.stash.core.data.taste

import kotlinx.serialization.Serializable

/**
 * `taste-snapshot.v1`: what Stash's recommender knows about this listener,
 * reduced to aggregates so the Muse Discord bot can run the same autoplay
 * algorithm on the shared server library. No raw listening events leave the
 * phone; see `docs/STASH_TASTE_SYNC.md` for the contract both sides follow.
 *
 * Every score uses the exact definition from
 * [com.stash.core.data.mix.TrackSignals] / the autoplay engine, so Muse ranks
 * with the numbers Stash itself would use.
 */
@Serializable
data class TasteSnapshot(
    val contract: String = CONTRACT,
    val generatedAt: String,
    val algorithm: Algorithm,
    /** L2-normalised user tag vector, strongest first. */
    val tagVector: List<Weighted>,
    /** Top artists by recent plays with their Last.fm neighbourhood. */
    val artists: List<ArtistTaste>,
    val tracks: List<TrackTaste>,
    /** "After A you often play B" within 15 minutes, last 180 days. */
    val transitions: List<Transition>,
    /** Canonical keys the user blocked; Muse must never pick them. */
    val blocklist: List<String>,
) {
    @Serializable
    data class Algorithm(
        val engine: String = "stash-autoplay",
        val version: Int = ALGORITHM_VERSION,
        /** [com.stash.core.data.autoplay.AutoplayRanker] weights, by feature name. */
        val weights: Map<String, Float>,
        val temperature: Float,
        val artistGap: Int,
        /** Share of sessionSim that comes from tags (rest from artist closeness). */
        val tagShare: Float,
        val lovedBoost: Float,
        val recentPenalty: Float,
    )

    @Serializable
    data class Weighted(val tag: String, val weight: Float)

    @Serializable
    data class Neighbour(val name: String, val match: Float)

    @Serializable
    data class ArtistTaste(
        val name: String,
        /** Plays relative to the user's top artist, 0..1. */
        val affinity: Float,
        val neighbours: List<Neighbour>,
    )

    @Serializable
    data class TrackTaste(
        /** Canonical `artist|title`, the identity used for transitions and blocklist. */
        val key: String,
        val artist: String,
        val title: String,
        val album: String? = null,
        val durationSec: Int? = null,
        /** Path inside the Navidrome library (`Stash/…`) when Stash exported the file. */
        val libraryPath: String? = null,
        /** Long-term taste incl. the like boost, 0..1. */
        val affinity: Float,
        /** Share of listens not skipped; 0.5 = unknown. */
        val completion: Float,
        /** Long-term skip-rate penalty, subtracted from the score. */
        val skipPenalty: Float,
        val liked: Boolean,
        val tags: List<Weighted>,
        val lastPlayedAt: String? = null,
    )

    @Serializable
    data class Transition(val from: String, val to: String, val plays: Int)

    companion object {
        const val CONTRACT = "taste-snapshot.v1"
        const val ALGORITHM_VERSION = 1
    }
}
