package cn.com.dcsgo.mihx.data.repository

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import cn.com.dcsgo.mihx.data.local.MelodyDatabase
import cn.com.dcsgo.mihx.data.local.dao.MelodyDao
import cn.com.dcsgo.mihx.data.local.entity.SongEntity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MusicRepositoryPlaylistValidationTest {
    private lateinit var db: MelodyDatabase
    private lateinit var dao: MelodyDao

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            MelodyDatabase::class.java,
        ).allowMainThreadQueries().build()
        dao = db.melodyDao()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun memberWritesRejectUnknownAndDuplicateIdsWithoutChangingPlaylist() = runBlocking {
        val repository = repositoryWithSongs()
        val playlist = repository.createPlaylist("p")

        assertFalse(repository.addSongToPlaylist(playlist.id, 99))
        assertEquals(2, repository.addSongsToPlaylist(playlist.id, listOf(1, 1, 2, 99)))
        assertFalse(repository.replacePlaylistSongs(playlist.id, listOf(1, 1)))
        assertFalse(repository.replacePlaylistSongs(playlist.id, listOf(1, 99)))

        assertEquals(listOf(1, 2), repository.getPlaylists().single().songIds)
        assertEquals(2, repository.getPlaylists().single().songCount)
        repository.flushPersists()
        assertEquals(
            listOf(1, 2),
            dao.playlistSongRefs().sortedBy { it.sortOrder }.map { it.songId },
        )
    }

    @Test
    fun reorderRequiresTheCompleteCurrentPermutation() = runBlocking {
        val repository = repositoryWithSongs()
        val playlist = repository.createPlaylist("p")
        assertTrue(repository.replacePlaylistSongs(playlist.id, listOf(1, 2)))

        val invalidOrders = listOf(
            listOf(1),
            listOf(1, 2, 3),
            listOf(1, 2, 2),
            listOf(2, 1, 1),
        )
        invalidOrders.forEach { order ->
            assertFalse("must reject $order", repository.reorderPlaylist(playlist.id, order))
        }
        assertEquals(listOf(1, 2), repository.getPlaylists().single().songIds)

        assertTrue(repository.reorderPlaylist(playlist.id, listOf(2, 1)))
        assertEquals(listOf(2, 1), repository.getPlaylists().single().songIds)
        repository.flushPersists()
    }

    private suspend fun repositoryWithSongs(): MusicRepository {
        dao.upsertSongs(listOf(songEntity(1), songEntity(2)))
        return MusicRepository(melodyDao = dao).also { it.loadSongs() }
    }

    private fun songEntity(id: Int) = SongEntity(
        id = id,
        title = "Song $id",
        artist = "Artist",
        sampleRate = 44_100,
        uri = null,
        displayName = "song-$id.mp3",
        mimeType = "audio/mpeg",
        lastModified = null,
        size = null,
        sourceTreeUri = null,
        albumArtCacheUri = null,
        lrcUri = null,
        importedAt = 1L,
    )
}
