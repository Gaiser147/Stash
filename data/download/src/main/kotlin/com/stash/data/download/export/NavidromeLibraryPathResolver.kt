package com.stash.data.download.export

import com.stash.core.data.db.entity.TrackEntity
import com.stash.core.data.taste.LibraryPathResolver
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The Navidrome library path of a downloaded track, computed with the same
 * rules the export uses when it uploads the file. Lets the Muse bot match a
 * taste-snapshot track to the exact server song instead of guessing by title.
 * Null for stream-only rows, which never reach the server.
 */
@Singleton
class NavidromeLibraryPathResolver @Inject constructor(
    private val scheduler: NavidromeUploadScheduler,
) : LibraryPathResolver {
    override fun libraryPath(track: TrackEntity): String? {
        val filePath = track.filePath?.takeIf { track.isDownloaded && it.isNotBlank() } ?: return null
        return scheduler.navidromeLibraryEntry(
            track.artist,
            track.album.takeIf(String::isNotBlank),
            track.title,
            scheduler.extensionOfPath(filePath),
        )
    }
}
