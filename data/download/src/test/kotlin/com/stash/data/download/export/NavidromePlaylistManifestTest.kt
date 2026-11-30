package com.stash.data.download.export

import com.google.common.truth.Truth.assertThat
import com.stash.core.model.MusicSource
import org.junit.Test

class NavidromePlaylistManifestTest {

    @Test fun `names carry the Stash prefix and the source`() {
        assertThat(NavidromePlaylistManifest.displayName(MusicSource.SPOTIFY, "Liked Songs"))
            .isEqualTo("Stash · Liked Songs (Spotify)")
        assertThat(NavidromePlaylistManifest.displayName(MusicSource.YOUTUBE, "  Replay Mix "))
            .isEqualTo("Stash · Replay Mix (YouTube)")
    }

    @Test fun `a blank or multi-line name cannot break the directive`() {
        assertThat(NavidromePlaylistManifest.displayName(MusicSource.SPOTIFY, " \n "))
            .isEqualTo("Stash · Playlist (Spotify)")
        assertThat(NavidromePlaylistManifest.displayName(MusicSource.SPOTIFY, "Abi\nball"))
            .isEqualTo("Stash · Abi ball (Spotify)")
    }

    @Test fun `manifest starts with the playlist directive and lists entries`() {
        val text = NavidromePlaylistManifest.render(
            "Stash · Abiball (Spotify)",
            listOf(
                NavidromePlaylistManifest.Entry("Artist", "Song\rOne", 160_900, "../../Stash/a/b/song-one.opus"),
                NavidromePlaylistManifest.Entry("Other", "Two", -5, "../../Stash/o/t/two.flac"),
            ),
        ).toString(Charsets.UTF_8)

        assertThat(text.lines()).containsExactly(
            "#EXTM3U",
            "#PLAYLIST:Stash · Abiball (Spotify)",
            "#EXTINF:160,Artist - Song One",
            "../../Stash/a/b/song-one.opus",
            "#EXTINF:0,Other - Two",
            "../../Stash/o/t/two.flac",
            "",
        ).inOrder()
    }
}
