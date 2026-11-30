package com.stash.core.common

/**
 * Bridge that lets the taste-sync worker in `:core:data` hand a finished
 * `taste-snapshot.v1` document to the Muse companion feature, without
 * `:core:data` depending on `:feature:muse` (where the paired, signed
 * credential lives). Bound via Hilt in `:feature:muse`.
 *
 * The flow is one-way: Stash tells the Discord bot what this user likes;
 * nothing comes back.
 */
interface TasteSnapshotSink {
    /** The user opted in ("Geschmack mit Discord teilen") and a paired device may send it. */
    suspend fun isReady(): Boolean

    /** Uploads one JSON document, replacing whatever Muse held for this user. */
    suspend fun upload(json: ByteArray): TasteSyncOutcome
}

enum class TasteSyncOutcome {
    /** Muse accepted and stored the snapshot. */
    SENT,

    /** Opt-in off, not paired, or the pairing lacks the `taste:sync` scope. */
    NOT_READY,

    /** Network or server trouble; try again later. */
    RETRY,

    /** Muse refused the document (contract or size); retrying won't help. */
    REJECTED,
}

/**
 * Starts a taste sync right away (e.g. after the user turned sharing on),
 * without the caller depending on the worker in `:core:data`.
 */
interface TasteSyncTrigger {
    fun syncNow()
}
