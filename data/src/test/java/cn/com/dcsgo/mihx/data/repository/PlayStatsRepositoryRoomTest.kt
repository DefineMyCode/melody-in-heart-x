package cn.com.dcsgo.mihx.data.repository

import cn.com.dcsgo.mihx.data.local.dao.AlbumArtistNameRow
import cn.com.dcsgo.mihx.data.local.dao.AlbumCatalogRow
import cn.com.dcsgo.mihx.data.local.dao.ArtistCatalogRow
import cn.com.dcsgo.mihx.data.local.dao.MelodyDao
import cn.com.dcsgo.mihx.data.local.dao.SongEmotionVersion
import cn.com.dcsgo.mihx.data.local.dao.SongSizeRow
import cn.com.dcsgo.mihx.data.local.entity.SongEmotionEntity
import cn.com.dcsgo.mihx.data.local.entity.SongEmotionLite
import cn.com.dcsgo.mihx.data.local.entity.toLite
import cn.com.dcsgo.mihx.data.local.entity.AlbumEntity
import cn.com.dcsgo.mihx.data.local.entity.ArtistEntity
import cn.com.dcsgo.mihx.data.local.entity.MigrationStateEntity
import cn.com.dcsgo.mihx.data.local.entity.PlayStatsEntity
import cn.com.dcsgo.mihx.data.local.entity.PlaylistEntity
import cn.com.dcsgo.mihx.data.local.entity.PlaylistSongCrossRef
import cn.com.dcsgo.mihx.data.local.entity.QuickSkipSongEntity
import cn.com.dcsgo.mihx.data.local.entity.QuickSkipShortPlayEntity
import cn.com.dcsgo.mihx.data.local.entity.SongArtistCrossRef
import cn.com.dcsgo.mihx.data.local.entity.SongEntity
import cn.com.dcsgo.mihx.data.local.entity.SongGroupOverrideEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking

class PlayStatsRepositoryRoomTest {

    @Test
    fun incrementsAndDurationUpdatesPersistToRoom() = runBlocking {
        val dao = FakeMelodyDao().apply {
            playStats += PlayStatsEntity(
                songId = 7,
                playCount = 2,
                rawPlayCount = 3,
                totalDurationMs = 1_000L,
                lastPlayedAt = null,
            )
        }
        val repository = PlayStatsRepository(melodyDao = dao)

        assertEquals(3, repository.increment(7))
        assertEquals(4, repository.incrementRawPlayCount(7))
        assertEquals(1_500L, repository.updatePlayDuration(7, 500L))

        val stat = dao.playStats.single()
        assertEquals(PlayStatsEntity(7, playCount = 3, rawPlayCount = 4, totalDurationMs = 1_500L, lastPlayedAt = stat.lastPlayedAt), stat)
        assertNotNull(stat.lastPlayedAt)
    }

    @Test
    fun batchReadsUseRoomStatsAndDefaultMissingSongsToZero() = runBlocking {
        val dao = FakeMelodyDao().apply {
            playStats += PlayStatsEntity(
                songId = 2,
                playCount = 5,
                rawPlayCount = 8,
                totalDurationMs = 12_000L,
                lastPlayedAt = 1L,
            )
        }
        val repository = PlayStatsRepository(melodyDao = dao)

        assertEquals(mapOf(2 to 5, 3 to 0), repository.getCounts(listOf(2, 3)))
        assertEquals(mapOf(2 to 8, 3 to 0), repository.getRawPlayCounts(listOf(2, 3)))
        assertEquals(mapOf(2 to 5), repository.getAllCounts())
    }

    @Test
    fun rankedCountsSortsRoomStatsDeterministically() {
        val dao = FakeMelodyDao().apply {
            playStats += listOf(
                PlayStatsEntity(songId = 3, playCount = 7, rawPlayCount = 1, totalDurationMs = 0L, lastPlayedAt = null),
                PlayStatsEntity(songId = 1, playCount = 7, rawPlayCount = 9, totalDurationMs = 0L, lastPlayedAt = null),
                PlayStatsEntity(songId = 2, playCount = 1, rawPlayCount = 9, totalDurationMs = 0L, lastPlayedAt = null),
                PlayStatsEntity(songId = 4, playCount = 0, rawPlayCount = 0, totalDurationMs = 0L, lastPlayedAt = null),
            )
        }
        val repository = PlayStatsRepository(melodyDao = dao)

        runBlocking {
            assertEquals(
                listOf(1 to 7, 3 to 7, 2 to 1),
                repository.getRankedCounts(useRawCounts = false, descending = true),
            )
            assertEquals(
                listOf(2 to 1, 1 to 7, 3 to 7),
                repository.getRankedCounts(useRawCounts = false, descending = false),
            )
            assertEquals(
                listOf(1 to 9, 2 to 9, 3 to 1),
                repository.getRankedCounts(useRawCounts = true, descending = true),
            )
        }
    }

    private class FakeMelodyDao : MelodyDao {
        override suspend fun songSizes(): List<SongSizeRow> = emptyList()
        val songs = mutableListOf<SongEntity>()
        val playlists = mutableListOf<PlaylistEntity>()
        val playlistSongRefs = mutableListOf<PlaylistSongCrossRef>()
        val songGroupOverrides = mutableListOf<SongGroupOverrideEntity>()
        val playStats = mutableListOf<PlayStatsEntity>()
        val quickSkipSongs = mutableListOf<QuickSkipSongEntity>()
        val quickSkipShortPlayCounts = mutableListOf<QuickSkipShortPlayEntity>()
        val migrationStates = mutableListOf<MigrationStateEntity>()
        val artists = mutableListOf<ArtistEntity>()
        val albums = mutableListOf<AlbumEntity>()
        val songArtistRefs = mutableListOf<SongArtistCrossRef>()

        override suspend fun songs(): List<SongEntity> = songs

        override suspend fun songIds(): List<Int> = songs.map { it.id }
        override suspend fun songAlbumIds(): List<cn.com.dcsgo.mihx.data.local.dao.SongAlbumIdRow> =
            songs.map { cn.com.dcsgo.mihx.data.local.dao.SongAlbumIdRow(it.id, it.albumId) }

        override suspend fun songCount(): Int = songs.size
        override suspend fun playlists(): List<PlaylistEntity> = playlists
        override suspend fun playlistSongRefs(): List<PlaylistSongCrossRef> = playlistSongRefs
        override suspend fun songGroupOverrides(): List<SongGroupOverrideEntity> = songGroupOverrides
        override suspend fun playStats(): List<PlayStatsEntity> = playStats.sortedBy { it.songId }
        override suspend fun playStatsIn(songIds: List<Int>): List<PlayStatsEntity> =
            playStats.filter { it.songId in songIds }
        override suspend fun insertPlaybackEvent(
            event: cn.com.dcsgo.mihx.data.local.entity.PlaybackEventEntity,
        ) = Unit
        override suspend fun totalDurationBetween(startMs: Long, endMs: Long): Long = 0L
        override suspend fun distinctSongsBetween(startMs: Long, endMs: Long): Int = 0
        override suspend fun dailyDurationsBetween(
            startMs: Long,
            endMs: Long,
        ): List<cn.com.dcsgo.mihx.data.local.dao.DailyDurationRow> = emptyList()
        override suspend fun playCountsBetween(
            startMs: Long,
            endMs: Long,
        ): List<cn.com.dcsgo.mihx.data.local.dao.SongPlayCountRow> = emptyList()
        override suspend fun playStat(songId: Int): PlayStatsEntity? = playStats.firstOrNull { it.songId == songId }
        override suspend fun quickSkipSongs(): List<QuickSkipSongEntity> = quickSkipSongs
        override fun observeQuickSkipSongs(): Flow<List<QuickSkipSongEntity>> = flowOf(quickSkipSongs)
        override suspend fun quickSkipSong(songId: Int): QuickSkipSongEntity? =
            quickSkipSongs.firstOrNull { it.songId == songId }
        override suspend fun quickSkipShortPlay(songId: Int): QuickSkipShortPlayEntity? =
            quickSkipShortPlayCounts.firstOrNull { it.songId == songId }
        override suspend fun artists(): List<ArtistEntity> = artists.sortedBy { it.name }
        override suspend fun albums(): List<AlbumEntity> = albums.sortedBy { it.name }
        override suspend fun songArtistRefs(): List<SongArtistCrossRef> = songArtistRefs
        override suspend fun artistIdsForSong(songId: Int): List<Int> =
            songArtistRefs.filter { it.songId == songId }.map { it.artistId }

        override suspend fun artistCatalog(): List<ArtistCatalogRow> = emptyList()

        override suspend fun albumCatalog(): List<AlbumCatalogRow> = emptyList()

        override suspend fun albumArtistNames(): List<AlbumArtistNameRow> = emptyList()

        override suspend fun upsertSongs(songs: List<SongEntity>) {
            this.songs.upsertItems(songs) { it.id }
        }

        override suspend fun upsertPlaylists(playlists: List<PlaylistEntity>) {
            this.playlists.upsertItems(playlists) { it.id }
        }

        override suspend fun upsertPlaylistSongs(refs: List<PlaylistSongCrossRef>) {
            playlistSongRefs.upsertItems(refs) { it.playlistId to it.songId }
        }

        override suspend fun upsertPlayStats(stats: List<PlayStatsEntity>) {
            playStats.upsertItems(stats) { it.songId }
        }

        override suspend fun upsertPlayStat(stat: PlayStatsEntity) {
            playStats.upsertItems(listOf(stat)) { it.songId }
        }

    override suspend fun incrementPlayCount(songId: Int, now: Long) {
        val idx = playStats.indexOfFirst { it.songId == songId }
        if (idx >= 0) {
            playStats[idx] = playStats[idx].copy(playCount = playStats[idx].playCount + 1, lastPlayedAt = now)
        } else {
            playStats += PlayStatsEntity(songId, 1, 0, 0L, now)
        }
    }

    override suspend fun incrementRawPlayCount(songId: Int, now: Long) {
        val idx = playStats.indexOfFirst { it.songId == songId }
        if (idx >= 0) {
            playStats[idx] = playStats[idx].copy(rawPlayCount = playStats[idx].rawPlayCount + 1, lastPlayedAt = now)
        } else {
            playStats += PlayStatsEntity(songId, 0, 1, 0L, now)
        }
    }

    override suspend fun addPlayDuration(songId: Int, durationMs: Long, now: Long) {
        val idx = playStats.indexOfFirst { it.songId == songId }
        if (idx >= 0) {
            playStats[idx] = playStats[idx].copy(totalDurationMs = playStats[idx].totalDurationMs + durationMs, lastPlayedAt = now)
        } else {
            playStats += PlayStatsEntity(songId, 0, 0, durationMs, now)
        }
    }

        override suspend fun upsertQuickSkipSongs(songs: List<QuickSkipSongEntity>) {
            quickSkipSongs.upsertItems(songs) { it.songId }
        }

        override suspend fun upsertQuickSkipSong(song: QuickSkipSongEntity) {
            quickSkipSongs.upsertItems(listOf(song)) { it.songId }
        }

        override suspend fun upsertQuickSkipShortPlay(count: QuickSkipShortPlayEntity) {
            quickSkipShortPlayCounts.upsertItems(listOf(count)) { it.songId }
        }

        /** 原子自增短播放计数（评审 2026-10-27 · M-22 新增 DAO 方法）。 */
        override suspend fun ensureQuickSkipShortPlay(songId: Int, now: Long) = Unit
        override suspend fun incrementQuickSkipShortPlay(songId: Int, now: Long) {
            val existing = quickSkipShortPlayCounts.firstOrNull { it.songId == songId }
            if (existing == null) {
                quickSkipShortPlayCounts += QuickSkipShortPlayEntity(songId = songId, count = 1, updatedAt = now)
            } else {
                val index = quickSkipShortPlayCounts.indexOf(existing)
                quickSkipShortPlayCounts[index] = existing.copy(
                    count = (existing.count.toLong() + 1L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
                    updatedAt = now,
                )
            }
        }

        override suspend fun ensureWordPreference(word: String, now: Long) = Unit

        override suspend fun addWordVotesDelta(
            word: String,
            likeDelta: Int,
            dislikeDelta: Int,
            now: Long,
        ) = Unit

        override suspend fun upsertSongGroupOverrides(overrides: List<SongGroupOverrideEntity>) {
            songGroupOverrides.upsertItems(overrides) { it.songId }
        }

        override suspend fun insertArtists(artists: List<ArtistEntity>) {
            artists.forEach { artist ->
                if (this.artists.none { it.name == artist.name }) {
                    this.artists += artist.copy(artistId = this.artists.size + 1)
                }
            }
        }

        override suspend fun insertAlbums(albums: List<AlbumEntity>) {
            albums.forEach { album ->
                if (this.albums.none { it.name == album.name }) {
                    this.albums += album.copy(albumId = this.albums.size + 1)
                }
            }
        }

        override suspend fun insertSongArtistRefs(refs: List<SongArtistCrossRef>) {
            refs.forEach { ref ->
                if (songArtistRefs.none { it.songId == ref.songId && it.artistId == ref.artistId }) {
                    songArtistRefs += ref
                }
            }
        }

        override suspend fun deleteAllSongs() {
            songs.clear()
        }

        override suspend fun deleteAllSongGroupOverrides() {
            songGroupOverrides.clear()
        }

        override suspend fun deleteAllPlaylists() {
            playlists.clear()
        }

        override suspend fun deleteAllPlaylistSongRefs() {
            playlistSongRefs.clear()
        }

        override suspend fun deleteQuickSkipSong(songId: Int) {
            quickSkipSongs.removeIf { it.songId == songId }
        }

        override suspend fun deleteQuickSkipShortPlay(songId: Int) {
            quickSkipShortPlayCounts.removeIf { it.songId == songId }
        }

        override suspend fun deletePlayStatsForSongs(songIds: List<Int>) {
            playStats.removeIf { it.songId in songIds }
        }

        override suspend fun deletePlaybackEventsForSongs(songIds: List<Int>) {
            // 测试 Fake 不建模 playback_events 表
        }
        override suspend fun deletePlaybackEventsBefore(beforeMs: Long): Int = 0

        // 听歌足迹（测试 Fake 不建模新表）
        override suspend fun effectivePlayCountBetween(startMs: Long, endMs: Long): Int = 0
        override suspend fun listeningYearStats(): List<
            cn.com.dcsgo.mihx.data.local.entity.ListeningYearStatEntity,
        > = emptyList()
        override suspend fun listeningYearStat(
            year: Int,
        ): cn.com.dcsgo.mihx.data.local.entity.ListeningYearStatEntity? = null
        override suspend fun upsertListeningYearStat(
            stat: cn.com.dcsgo.mihx.data.local.entity.ListeningYearStatEntity,
        ) = Unit
        override suspend fun listeningLifetime(): cn.com.dcsgo.mihx.data.local.entity.ListeningLifetimeEntity? =
            null
        override suspend fun upsertListeningLifetime(
            lifetime: cn.com.dcsgo.mihx.data.local.entity.ListeningLifetimeEntity,
        ) = Unit
        override suspend fun addListeningLifetime(delta: Long) = Unit

        override suspend fun emotionTableStat(): cn.com.dcsgo.mihx.domain.repository.EmotionTableStat =
            cn.com.dcsgo.mihx.domain.repository.EmotionTableStat(count = 0, maxAnalyzedAt = 0L)

        override suspend fun emotionRecentAnalyzedTimestamps(limit: Int): List<Long> = emptyList()

        override suspend fun deleteQuickSkipSongsFor(songIds: List<Int>) {
            quickSkipSongs.removeIf { it.songId in songIds }
        }

        override suspend fun deleteQuickSkipShortPlaysFor(songIds: List<Int>) {
            quickSkipShortPlayCounts.removeIf { it.songId in songIds }
        }

        override suspend fun deleteAllSongArtistRefs() {
            songArtistRefs.clear()
        }

        override suspend fun deleteAllArtists() {
            artists.clear()
        }

        override suspend fun deleteAllAlbums() {
            albums.clear()
        }

        override suspend fun deleteOrphanArtists() {
            val usedIds = songArtistRefs.map { it.artistId }.toSet()
            artists.removeIf { it.artistId !in usedIds }
        }

        override suspend fun deleteOrphanAlbums() {
            val usedIds = songs.mapNotNull { it.albumId }.toSet()
            albums.removeIf { it.albumId !in usedIds }
        }

        override suspend fun migrationState(name: String): MigrationStateEntity? =
            migrationStates.firstOrNull { it.name == name }

        override suspend fun upsertMigrationState(state: MigrationStateEntity) {
            migrationStates.upsertItems(listOf(state)) { it.name }
        }

        val songEmotions = mutableListOf<SongEmotionEntity>()

        override suspend fun songEmotion(songId: Int): SongEmotionEntity? =
            songEmotions.firstOrNull { it.songId == songId }

        override suspend fun allSongEmotions(): List<SongEmotionLite> = songEmotions.map { it.toLite() }

        override fun observeAllSongEmotions(): Flow<List<SongEmotionLite>> =
            flow { emit(songEmotions.map { it.toLite() }) }

        override suspend fun maxKnownSongId(): Int? = listOf(
            songs.maxOfOrNull { it.id },
            playStats.maxOfOrNull { it.songId },
            quickSkipSongs.maxOfOrNull { it.songId },
            quickSkipShortPlayCounts.maxOfOrNull { it.songId },
            songEmotions.maxOfOrNull { it.songId },
        ).filterNotNull().maxOrNull()

        override suspend fun songIdsMissingVocalScore(): List<Int> = emptyList()

        override suspend fun songEmotionVersions(): List<SongEmotionVersion> =
            songEmotions.map { SongEmotionVersion(it.songId, it.modelVersion) }


        override suspend fun emotionCorrectionCount(): Int =
            songEmotions.count { !it.userTags.isNullOrEmpty() }


        override suspend fun insertUserOnlyCorrectionIfAbsent(
            songId: Int, tags: String, edited: Boolean?, now: Long,
        ) = Unit

        override suspend fun upsertSongEmotion(emotion: SongEmotionEntity) {
            songEmotions.removeAll { it.songId == emotion.songId }
            songEmotions.add(emotion)
        }

        override suspend fun updateSongEmotionPreservingUserTags(
            songId: Int, valence: Float, arousal: Float, curveJson: String, peakSec: Float,
            windowsAnalyzed: Int, durationSec: Float, modelVersion: String, analyzedAt: Long,
            embeddingB64: String?, userValence: Float?, userArousal: Float?,
            userTags: String?, userTagsEdited: Boolean?, vocalScore: Float?,

        ): Int = 0

        override suspend fun insertSongEmotionIfAbsent(
            songId: Int, valence: Float, arousal: Float, curveJson: String, peakSec: Float,
            windowsAnalyzed: Int, durationSec: Float, modelVersion: String, analyzedAt: Long,
            embeddingB64: String?, userValence: Float?, userArousal: Float?,
            userTags: String?, userTagsEdited: Boolean?, vocalScore: Float?,
        ) = Unit

        override suspend fun deleteSongEmotion(songId: Int) {
            songEmotions.removeAll { it.songId == songId }
        }

        override suspend fun clearSongEmotionCorrection(songId: Int) {
            val idx = songEmotions.indexOfFirst { it.songId == songId }
            if (idx >= 0) songEmotions[idx] = songEmotions[idx].copy(
                userValence = null, userArousal = null, userTags = null
            )
        }

        // ── word_preferences（2026-10-20 探索播放；本测试不使用）──
        override fun observeAllWordPreferences():
            kotlinx.coroutines.flow.Flow<List<cn.com.dcsgo.mihx.data.local.entity.WordPreferenceEntity>> =
            kotlinx.coroutines.flow.emptyFlow()
        override suspend fun allWordPreferences(): List<cn.com.dcsgo.mihx.data.local.entity.WordPreferenceEntity> =
            emptyList()
        override suspend fun upsertWordPreferences(items: List<cn.com.dcsgo.mihx.data.local.entity.WordPreferenceEntity>) =
            Unit
        override suspend fun clearWordPreferences() = Unit

        override suspend fun deleteSongEmotionsFor(songIds: List<Int>) {
            songEmotions.removeAll { it.songId in songIds }
        }

        override suspend fun updateSongEmotionCorrection(
            songId: Int, tags: String, edited: Boolean?
        ): Int {
            val idx = songEmotions.indexOfFirst { it.songId == songId }
            if (idx >= 0) songEmotions[idx] = songEmotions[idx].copy(
                userValence = null, userArousal = null, userTags = tags, userTagsEdited = edited
            )
            return if (idx >= 0) 1 else 0
        }

        private fun <T, K> MutableList<T>.upsertItems(
            values: List<T>,
            key: (T) -> K,
        ) {
            values.forEach { value ->
                val index = indexOfFirst { key(it) == key(value) }
                if (index >= 0) {
                    this[index] = value
                } else {
                    add(value)
                }
            }
        }
    }
}
