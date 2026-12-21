package cn.com.dcsgo.mihx.app

import cn.com.dcsgo.mihx.core.model.Playlist
import cn.com.dcsgo.mihx.core.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class PlaylistDetailSongsTest {
    @Test
    fun interleavedVersionGroupsKeepStoredPlaylistOrder() {
        val a1 = song(id = 1, title = "A", sampleRate = 44_100)
        val b = song(id = 2, title = "B", sampleRate = 44_100)
        val a2 = song(id = 3, title = "A", sampleRate = 96_000)
        val persisted = listOf(a1, b, a2)
        val playlist = Playlist(id = 1, name = "Playlist", songCount = 3, songIds = listOf(1, 2, 3))

        val selected = selectPlaylistSongsInStoredOrder(playlist) { persisted }

        assertSame(persisted, selected)
        assertEquals(listOf(1, 2, 3), selected?.map { it.id })
    }

    private fun song(id: Int, title: String, sampleRate: Int): Song {
        return Song(
            id = id,
            title = title,
            artist = "Artist",
            album = "Album",
            sampleRate = sampleRate,
        )
    }
}
