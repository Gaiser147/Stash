package com.stash.data.download.export

import com.stash.core.model.MusicSource

/**
 * Renders the M3U8 manifests Stash exports into the Navidrome library.
 *
 * Navidrome names an imported playlist after its file unless the manifest
 * carries a `#PLAYLIST:` directive, which gave names like
 * `spotify-30-liked-songs`. Every manifest therefore starts with a readable
 * name in a fixed shape — `Stash · <name> (<source>)` — so Navidrome users
 * see "Stash · Liked Songs (Spotify)" and the Muse bot can tell Stash
 * playlists apart from hand-made server playlists by the [NAME_PREFIX].
 */
internal object NavidromePlaylistManifest {

    /** Shared with the Muse bot, which groups playlists by this prefix. */
    const val NAME_PREFIX = "Stash · "

    data class Entry(
        val artist: String,
        val title: String,
        val durationMs: Long,
        val navidromePath: String,
    )

    fun displayName(source: MusicSource, playlistName: String): String {
        val name = clean(playlistName).ifBlank { "Playlist" }
        val origin = when (source) {
            MusicSource.SPOTIFY -> "Spotify"
            MusicSource.YOUTUBE -> "YouTube"
            else -> source.name.lowercase().replaceFirstChar(Char::uppercase)
        }
        return "$NAME_PREFIX$name ($origin)"
    }

    fun render(displayName: String, entries: List<Entry>): ByteArray = buildString {
        appendLine("#EXTM3U")
        appendLine("#PLAYLIST:${clean(displayName)}")
        entries.forEach { entry ->
            val durationSeconds = (entry.durationMs / 1000).coerceAtLeast(0)
            appendLine("#EXTINF:$durationSeconds,${clean(entry.artist)} - ${clean(entry.title)}")
            appendLine(entry.navidromePath)
        }
    }.toByteArray(Charsets.UTF_8)

    /** One line, no control characters: a newline would end the directive. */
    private fun clean(value: String): String =
        value.replace(Regex("[\\r\\n\\t]+"), " ").trim()
}
