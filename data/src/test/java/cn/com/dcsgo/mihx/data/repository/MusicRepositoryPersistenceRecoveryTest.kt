package cn.com.dcsgo.mihx.data.repository

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import cn.com.dcsgo.mihx.data.local.MelodyDatabase
import cn.com.dcsgo.mihx.data.local.dao.MelodyDao
import cn.com.dcsgo.mihx.data.local.entity.PlaybackEventEntity
import cn.com.dcsgo.mihx.data.local.entity.SongEntity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MusicRepositoryPersistenceRecoveryTest {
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
    fun failedRoomWriteKeepsLatestSnapshotAndRetryPersistsIt() = runBlocking {
        dao.upsertSongs(listOf(songEntity()))
        val repository = MusicRepository(melodyDao = dao)
        repository.loadSongs()
        dao.insertPlaybackEvent(
            PlaybackEventEntity(
                songId = 1,
                startedAtMs = 0L,
                durationMs = 100L,
                isEffectivePlay = true,
            ),
        )
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER reject_library_save BEFORE DELETE ON playback_events " +
                "BEGIN SELECT RAISE(ABORT, 'save failed'); END",
        )

        assertTrue(repository.updateSongTitleOverride(1, "Latest title"))
        repository.flushPersists()

        assertTrue(repository.songsPersistenceStatus().dirty)
        assertNotNull(repository.songsPersistenceStatus().error)
        assertEquals("Latest title", repository.pendingSongsSnapshot()?.single()?.titleOverride)
        assertTrue(dao.songGroupOverrides().isEmpty())

        db.openHelper.writableDatabase.execSQL("DROP TRIGGER reject_library_save")
        repository.retryPendingPersists()
        repository.flushPersists()

        assertFalse(repository.songsPersistenceStatus().dirty)
        assertNull(repository.songsPersistenceStatus().error)
        assertEquals("Latest title", dao.songGroupOverrides().single().titleOverride)
    }

    private fun songEntity() = SongEntity(
        id = 1,
        title = "Song",
        artist = "Artist",
        sampleRate = 44_100,
        uri = null,
        displayName = "song.mp3",
        mimeType = "audio/mpeg",
        lastModified = null,
        size = null,
        sourceTreeUri = null,
        albumArtCacheUri = null,
        lrcUri = null,
        importedAt = 1L,
    )
}
