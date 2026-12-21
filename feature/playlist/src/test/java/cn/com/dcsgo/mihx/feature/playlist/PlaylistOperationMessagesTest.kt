package cn.com.dcsgo.mihx.feature.playlist

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class PlaylistOperationMessagesTest {
    @Test
    fun `true reports success`() {
        assertEquals("已添加到「专注」", songAddedToPlaylistMessage(true, "专注"))
    }

    @Test
    fun `false never reports success`() {
        val message = songAddedToPlaylistMessage(false, "专注")

        assertEquals("未能添加到「专注」", message)
        assertFalse(message.startsWith("已添加"))
    }

    @Test
    fun `all single song routes use the boolean result for their toast`() {
        val directory = listOf(
            "src/main/java/cn/com/dcsgo/mihx/feature/playlist",
            "feature/playlist/src/main/java/cn/com/dcsgo/mihx/feature/playlist",
        ).map(::File).first { it.exists() }
        val sources = listOf("PlaylistRoute.kt", "AlbumDetailScreen.kt", "ArtistDetailScreen.kt")
            .map { directory.resolve(it).readText() }

        assertTrue(sources.all { it.contains("(Song, Playlist) -> Boolean") })
        assertTrue(sources.all { it.contains("val added = actions.onAddSongToPlaylist(song, playlist)") })
        assertTrue(sources.all { it.contains("showToast(songAddedToPlaylistMessage(added, playlist.name))") })
    }
}
