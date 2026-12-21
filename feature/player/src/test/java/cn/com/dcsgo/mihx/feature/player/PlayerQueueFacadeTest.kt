package cn.com.dcsgo.mihx.feature.player

import cn.com.dcsgo.mihx.core.model.PlayQueue
import cn.com.dcsgo.mihx.core.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerQueueFacadeTest {

    private var state = PlayerUiState()
    private var playedQueue: PlayQueue? = null
    private var playedIndex: Int? = null
    private var syncedQueue: PlayQueue? = null
    private var clearedController = false
    private var clearedPlaybackState = false
    private var savedPlaybackState = false
    private var queueSessionChanges = 0
    private val logs = mutableListOf<String>()
    private val facade = PlayerQueueFacade(
        state = { state },
        updateState = { transform -> state = transform(state) },
        playFromQueue = { queue, index ->
            playedQueue = queue
            playedIndex = index
        },
        syncPlayerQueue = { queue -> syncedQueue = queue },
        clearControllerPlaylist = {
            clearedController = true
            true
        },
        clearPlaybackState = { clearedPlaybackState = true },
        savePlaybackState = { savedPlaybackState = true },
        log = { logs += it },
        onQueueSessionChanged = { queueSessionChanges++ },
    )

    @Test
    fun setPlayQueueUpdatesStateAndStartsPlayback() {
        val songs = songs(1, 2)

        facade.setPlayQueue(songs, startIndex = 1)

        assertEquals(listOf(1, 2), state.playQueue.songs.map { it.id })
        assertEquals(1, state.playQueue.currentIndex)
        assertEquals(1, playedIndex)
        assertEquals(listOf(1, 2), playedQueue?.songs?.map { it.id })
        assertTrue(savedPlaybackState)
    }

    @Test
    fun clearPlayQueueClearsUiControllerAndPersistedState() {
        state = PlayerUiState(
            playQueue = PlayQueue().setQueue(songs(1), startIndex = 0),
            currentSong = song(1),
            isPlaying = true,
            currentPositionMs = 42L,
            durationMs = 100L,
        )

        facade.clearPlayQueue()

        assertTrue(state.playQueue.isEmpty)
        assertEquals(null, state.currentSong)
        assertFalse(state.isPlaying)
        assertEquals(0L, state.currentPositionMs)
        assertEquals(0L, state.durationMs)
        assertTrue(clearedController)
        assertTrue(clearedPlaybackState)
    }

    @Test
    fun addSongsToPlayQueueAllowsDuplicatesAndSyncsController() {
        state = PlayerUiState(playQueue = PlayQueue().setQueue(songs(1, 2), startIndex = 0))

        val added = facade.addToPlayQueue(songs(2, 3))

        assertEquals(2, added)
        assertEquals(listOf(1, 2, 2, 3), state.playQueue.songs.map { it.id })
        assertEquals(listOf(1, 2, 2, 3), syncedQueue?.songs?.map { it.id })
        assertTrue(savedPlaybackState)
    }

    @Test
    fun removeFromPlayQueueRemovesEveryDuplicateAndStartsNextSurvivor() {
        state = PlayerUiState(playQueue = PlayQueue().setQueue(songs(1, 2, 2, 3), startIndex = 2))

        facade.removeFromPlayQueue(songId = 2)

        assertEquals(listOf(1, 3), state.playQueue.songs.map { it.id })
        assertEquals(1, state.playQueue.currentIndex)
        assertEquals(1, playedIndex)
        assertEquals(listOf(1, 3), playedQueue?.songs?.map { it.id })
    }

    @Test
    fun removeSongsFromPlayQueueAppliesOneConsistentSnapshot() {
        val queue = PlayQueue().setQueue(songs(1, 2, 2, 3, 4), startIndex = 2)
        state = PlayerUiState(
            playQueue = queue,
            currentSong = song(2),
            isPlaying = true,
            currentPositionMs = 42L,
            durationMs = 100L,
            isInfinitePlay = true,
            infinitePlayedSongIds = setOf(1, 2, 4, 9),
        )

        facade.removeSongsFromPlayQueue(listOf(2, 4))

        assertEquals(listOf(1, 3), state.playQueue.songs.map { it.id })
        assertEquals(3, state.currentSong?.id)
        assertFalse(state.isPlaying)
        assertEquals(0L, state.currentPositionMs)
        assertEquals(0L, state.durationMs)
        assertEquals(setOf(1, 9), state.infinitePlayedSongIds)
        assertEquals(listOf(1, 3), playedQueue?.songs?.map { it.id })
        assertEquals(1, playedIndex)
        assertEquals(1, queueSessionChanges)
        assertTrue(savedPlaybackState)
    }

    @Test
    fun removeFromPlayQueueAtRemovesOnlyRequestedDuplicate() {
        state = PlayerUiState(playQueue = PlayQueue().setQueue(songs(1, 2, 2, 3), startIndex = 2))

        facade.removeFromPlayQueueAt(index = 1)

        assertEquals(listOf(1, 2, 3), state.playQueue.songs.map { it.id })
        assertEquals(1, state.playQueue.currentIndex)
        assertEquals(listOf(1, 2, 3), syncedQueue?.songs?.map { it.id })
    }

    @Test
    fun replaceAndClearQueueInvalidatePendingRestore() {
        facade.setPlayQueue(songs(1), startIndex = 0)
        facade.clearPlayQueue()

        assertEquals(2, queueSessionChanges)
    }

    @Test
    fun setPlayQueueExitsExploreSession() {
        // 用户手动替换队列（点歌单/TOP榜等）→ 探索会话结束（2026-10-21）
        state = PlayerUiState(
            playQueue = PlayQueue().setQueue(songs(1, 2), startIndex = 0),
            isExplorePlay = true,
            isExploreModeActive = true,
        )

        facade.setPlayQueue(songs(3, 4), startIndex = 0)

        assertFalse(state.isExplorePlay)
        assertFalse(state.isInfinitePlay)
    }

    @Test
    fun setPlayQueueWithExitInfinitePlayDisabledKeepsExploreSession() {
        // 随心播放先置位探索会话，再用「不退出会话」的替换队列；applyPlan 不得把它清掉。
        state = PlayerUiState(
            playQueue = PlayQueue().setQueue(songs(1, 2), startIndex = 0),
            isExplorePlay = true,
            isExploreModeActive = true,
        )

        facade.setPlayQueue(songs(3, 4), startIndex = 0, exitInfinitePlay = false)

        assertTrue(state.isExplorePlay)
        assertTrue(savedPlaybackState)
    }

    @Test
    fun addToQueueKeepsExploreSession() {
        // 只是往队列追加歌曲不算手动替换，探索会话保留
        state = PlayerUiState(
            playQueue = PlayQueue().setQueue(songs(1, 2), startIndex = 0),
            isExplorePlay = true,
        )

        facade.addToPlayQueue(song(3))

        assertTrue(state.isExplorePlay)
    }

    private fun songs(vararg ids: Int): List<Song> = ids.map { song(it) }

    private fun song(id: Int): Song {
        return Song(
            id = id,
            title = "Song $id",
            artist = "Artist",
        )
    }
}
