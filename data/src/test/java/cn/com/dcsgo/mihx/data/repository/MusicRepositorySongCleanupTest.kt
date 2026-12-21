package cn.com.dcsgo.mihx.data.repository

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import cn.com.dcsgo.mihx.data.local.MelodyDatabase
import cn.com.dcsgo.mihx.data.local.dao.MelodyDao
import cn.com.dcsgo.mihx.data.local.entity.SongEntity
import cn.com.dcsgo.mihx.domain.model.DeleteSongResult
import cn.com.dcsgo.mihx.domain.model.DuplicateSongGroup
import cn.com.dcsgo.mihx.domain.repository.EmotionFailure
import cn.com.dcsgo.mihx.domain.repository.EmotionFailureReason
import cn.com.dcsgo.mihx.domain.repository.EmotionFailureRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MusicRepositorySongCleanupTest {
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
    fun deleteClearsFailureAndPersistentHighWaterSurvivesRestart() = runBlocking {
        dao.upsertSongs(listOf(songEntity(1), songEntity(7)))
        val failures = RecordingEmotionFailureRepository(setOf(7))
        val repository = MusicRepository(melodyDao = dao, emotionFailureRepository = failures)
        repository.loadSongs()

        val result = repository.deleteSong(7)
        repository.flushPersists()

        assertTrue(result is DeleteSongResult.Success)
        assertEquals(listOf(7), failures.cleared)
        assertEquals(7L, dao.migrationState("song_id_high_water")?.completedAt)

        val restarted = MusicRepository(melodyDao = dao, emotionFailureRepository = failures)
        restarted.loadSongs()
        assertEquals(8, restarted.peekNextSongId())
        restarted.flushPersists()
    }

    @Test
    fun deduplicateUsesTheSameFailureCleanup() = runBlocking {
        dao.upsertSongs(listOf(songEntity(1), songEntity(2)))
        val failures = RecordingEmotionFailureRepository(setOf(1, 2))
        val repository = MusicRepository(melodyDao = dao, emotionFailureRepository = failures)
        repository.loadSongs()
        val group = DuplicateSongGroup(realPath = "/same", songs = repository.getSongs())

        val removed = repository.deduplicateSongs(listOf(group))
        repository.flushPersists()

        assertEquals(listOf(2), removed)
        assertEquals(listOf(2), failures.cleared)
    }

    @Test
    fun startupClearsOnlyOrphanFailures() = runBlocking {
        dao.upsertSongs(listOf(songEntity(1)))
        val failures = RecordingEmotionFailureRepository(setOf(1, 99))
        val repository = MusicRepository(melodyDao = dao, emotionFailureRepository = failures)

        repository.loadSongs()

        assertEquals(listOf(99), failures.cleared)
        assertEquals(setOf(1), failures.currentFailures().keys)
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

    private class RecordingEmotionFailureRepository(initialIds: Set<Int>) : EmotionFailureRepository {
        private val failures = initialIds
            .map { failure(it) }
            .associateBy { it.songId }
            .toMutableMap()
        val cleared = mutableListOf<Int>()

        override fun observeFailures(): Flow<Map<Int, EmotionFailure>> = flowOf(failures.toMap())

        override suspend fun currentFailures(): Map<Int, EmotionFailure> = failures.toMap()

        override suspend fun record(songId: Int, reason: EmotionFailureReason) {
            failures[songId] = failure(songId).copy(reason = reason)
        }

        override suspend fun clear(songId: Int) {
            failures.remove(songId)
        }

        override suspend fun clearAll(songIds: List<Int>) {
            cleared += songIds
            songIds.forEach(failures::remove)
        }

        override suspend fun clearForRetry(songIds: List<Int>) = clearAll(songIds)

        private companion object {
            fun failure(songId: Int) = EmotionFailure(
                songId = songId,
                reason = EmotionFailureReason.TOO_SHORT,
                failedAt = 1L,
                attempts = 1,
            )
        }
    }
}
