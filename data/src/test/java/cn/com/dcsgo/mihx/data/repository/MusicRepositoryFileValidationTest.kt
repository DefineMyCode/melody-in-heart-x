package cn.com.dcsgo.mihx.data.repository

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import cn.com.dcsgo.mihx.data.local.MelodyDatabase
import cn.com.dcsgo.mihx.data.local.dao.MelodyDao
import cn.com.dcsgo.mihx.data.local.entity.PlaybackEventEntity
import cn.com.dcsgo.mihx.data.local.entity.PlayStatsEntity
import cn.com.dcsgo.mihx.data.local.entity.QuickSkipShortPlayEntity
import cn.com.dcsgo.mihx.data.local.entity.QuickSkipSongEntity
import cn.com.dcsgo.mihx.data.local.entity.SongEmotionEntity
import cn.com.dcsgo.mihx.data.local.entity.SongEntity
import cn.com.dcsgo.mihx.domain.repository.EmotionFailure
import cn.com.dcsgo.mihx.domain.repository.EmotionFailureReason
import cn.com.dcsgo.mihx.domain.repository.EmotionFailureRepository
import java.io.FileNotFoundException
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MusicRepositoryFileValidationTest {

    private lateinit var context: Context
    private lateinit var db: MelodyDatabase
    private lateinit var dao: MelodyDao

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, MelodyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dao = db.melodyDao()
        Robolectric.buildContentProvider(FaultContentProvider::class.java).create(AUTHORITY)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun transientFailuresKeepSongsAndAssociations() = runBlocking {
        val songIds = listOf(1, 2, 3)
        dao.upsertSongs(
            listOf(
                songEntity(1, "security"),
                songEntity(2, "io"),
                songEntity(3, "provider"),
            ),
        )
        songIds.forEach { songId -> seedAssociations(songId) }
        val repository = MusicRepository(context = context, melodyDao = dao)
        repository.loadSongs()

        val result = repository.validateAndCleanupLocalFiles()

        assertEquals(0, result.missingCount)
        assertEquals(emptyList<Int>(), result.removedSongIds)
        assertEquals(songIds, repository.getSongs().map { it.id })
        assertEquals(300L, dao.totalDurationBetween(0L, Long.MAX_VALUE))
        songIds.forEach { songId ->
            assertNotNull(dao.playStat(songId))
            assertNotNull(dao.quickSkipSong(songId))
            assertNotNull(dao.quickSkipShortPlay(songId))
            assertNotNull(dao.songEmotion(songId))
        }
    }

    @Test
    fun fileNotFoundRemovesOnlyConfirmedMissingSong() = runBlocking {
        dao.upsertSongs(
            listOf(
                songEntity(1, "missing"),
                songEntity(2, "security"),
            ),
        )
        seedAssociations(1)
        seedAssociations(2)
        val clearedFailures = mutableListOf<Int>()
        val failureRepository = object : EmotionFailureRepository {
            override fun observeFailures(): Flow<Map<Int, EmotionFailure>> = flowOf(emptyMap())
            override suspend fun currentFailures(): Map<Int, EmotionFailure> = emptyMap()
            override suspend fun record(songId: Int, reason: EmotionFailureReason) = Unit
            override suspend fun clear(songId: Int) = Unit
            override suspend fun clearAll(songIds: List<Int>) {
                clearedFailures += songIds
            }
            override suspend fun clearForRetry(songIds: List<Int>) = Unit
        }
        val repository = MusicRepository(
            context = context,
            melodyDao = dao,
            emotionFailureRepository = failureRepository,
        )
        repository.loadSongs()

        val result = repository.validateAndCleanupLocalFiles()
        repository.flushPersists()

        assertEquals(listOf(1), clearedFailures)
        assertEquals(1, result.missingCount)
        assertEquals(listOf(1), result.removedSongIds)
        assertEquals(listOf(2), repository.getSongs().map { it.id })
        assertEquals(listOf(2), dao.songs().map { it.id })
        assertNull(dao.playStat(1))
        assertNull(dao.quickSkipSong(1))
        assertNull(dao.quickSkipShortPlay(1))
        assertNull(dao.songEmotion(1))
        assertNotNull(dao.playStat(2))
        assertNotNull(dao.quickSkipSong(2))
        assertNotNull(dao.quickSkipShortPlay(2))
        assertNotNull(dao.songEmotion(2))
        assertEquals(100L, dao.totalDurationBetween(0L, Long.MAX_VALUE))
    }

    private suspend fun seedAssociations(songId: Int) {
        dao.upsertPlayStat(
            PlayStatsEntity(
                songId = songId,
                playCount = 2,
                rawPlayCount = 3,
                totalDurationMs = 100L,
                lastPlayedAt = 1L,
            ),
        )
        dao.insertPlaybackEvent(
            PlaybackEventEntity(
                songId = songId,
                startedAtMs = System.currentTimeMillis(),
                durationMs = 100L,
                isEffectivePlay = true,
            ),
        )
        dao.upsertQuickSkipSong(QuickSkipSongEntity(songId = songId, addedAt = 1L))
        dao.upsertQuickSkipShortPlay(
            QuickSkipShortPlayEntity(songId = songId, count = 1, updatedAt = 1L),
        )
        dao.upsertSongEmotion(
            SongEmotionEntity(
                songId = songId,
                valence = 0.1f,
                arousal = 0.2f,
                curveJson = "[]",
                peakSec = 0f,
                windowsAnalyzed = 1,
                durationSec = 1f,
                modelVersion = "test",
                analyzedAt = 1L,
            ),
        )
    }

    private fun songEntity(id: Int, failure: String) = SongEntity(
        id = id,
        title = "Song $id",
        artist = "Artist",
        sampleRate = 44_100,
        uri = "content://$AUTHORITY/$failure",
        displayName = "song-$id.mp3",
        mimeType = "audio/mpeg",
        lastModified = null,
        size = null,
        sourceTreeUri = null,
        albumArtCacheUri = null,
        lrcUri = null,
        importedAt = 1L,
    )

    class FaultContentProvider : ContentProvider() {
        override fun onCreate(): Boolean = true

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
            when (uri.lastPathSegment) {
                "security" -> throw SecurityException("permission revoked")
                "io" -> throw IOException("temporary I/O failure")
                "provider" -> throw IllegalStateException("provider temporarily unavailable")
                else -> throw FileNotFoundException(uri.toString())
            }
        }

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor? = null

        override fun getType(uri: Uri): String? = "audio/mpeg"

        override fun insert(uri: Uri, values: ContentValues?): Uri? = null

        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0
    }

    private companion object {
        const val AUTHORITY = "cn.com.dcsgo.mihx.test.file-validation"
    }
}
