package cn.com.dcsgo.mihx.feature.player

import cn.com.dcsgo.mihx.core.model.PlayMode
import cn.com.dcsgo.mihx.core.model.PlayQueue
import cn.com.dcsgo.mihx.core.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerMediaEventFacadeTest {

    private var state = PlayerUiState()
    private var stoppedTracking = false
    private var clearedTrackedSong = false
    private var remainingItems = Int.MAX_VALUE
    private var refilledStartedSongId: Int? = null
    private var refillAdvancedAfterWrap = false
    private var syncedQueue: PlayQueue? = null
    private var sleepTimerEvents = 0
    private val logs = mutableListOf<String>()
    private val facade = PlayerMediaEventFacade(
        state = { state },
        updateState = { transform -> state = transform(state) },
        stopPlaybackTracking = { stoppedTracking = true },
        clearTrackedSong = { clearedTrackedSong = true },
        remainingMediaItems = { remainingItems },
        refillInfinitePlayQueue = { startedSongId, advanceAfterWrap ->
            refilledStartedSongId = startedSongId
            refillAdvancedAfterWrap = advanceAfterWrap
        },
        syncPlayerQueue = { syncedQueue = it },
        log = { logs += it },
        onSleepTimerSongEnded = { sleepTimerEvents++ },
    )

    @Test
    fun handleMediaItemEndedStopsTrackingAndClearsTrackedSong() {
        facade.handleMediaItemEnded()

        assertTrue(stoppedTracking)
        assertTrue(clearedTrackedSong)
    }

    @Test
    fun handleMediaItemEndedRefillsInfiniteQueueNearTail() {
        state = state.copy(isInfinitePlay = true)
        remainingItems = 5

        facade.handleMediaItemEnded(startedSongId = 2)

        assertEquals(2, refilledStartedSongId)
        assertFalse(refillAdvancedAfterWrap)
        assertEquals(listOf("infinite play refill: remaining=5 wrapped=false"), logs)
    }

    @Test
    fun handleMediaItemEndedRefillsInfiniteQueueOnWrapEvenWhenNotNearTail() {
        state = state.copy(isInfinitePlay = true)
        remainingItems = 50

        facade.handleMediaItemEnded(startedSongId = 3, wrapped = true)

        assertEquals(3, refilledStartedSongId)
        assertTrue(refillAdvancedAfterWrap)
        assertEquals(listOf("infinite play refill: remaining=50 wrapped=true"), logs)
    }

    @Test
    fun handleMediaItemEndedDoesNotRefillOnWrapOutsideInfiniteMode() {
        state = state.copy(isInfinitePlay = false)
        remainingItems = 0

        facade.handleMediaItemEnded(wrapped = true)

        assertEquals(null, refilledStartedSongId)
        assertEquals(emptyList<String>(), logs)
    }

    @Test
    fun handleMediaItemEndedRestoresPlayModeAfterAddNextSong() {
        val queue = PlayQueue()
            .setQueue(songs(1, 2), startIndex = 1, mode = PlayMode.SEQUENTIAL)
        state = state.copy(
            playQueue = queue,
            currentSong = song(2),
            nextPlaySongId = 2,
            playModeBeforeNext = PlayMode.SHUFFLE,
        )

        facade.handleMediaItemEnded(startedSongId = 1)

        assertEquals(PlayMode.SHUFFLE, state.playQueue.playMode)
        assertEquals(null, state.nextPlaySongId)
        assertEquals(null, state.playModeBeforeNext)
        assertEquals(0, state.playQueue.currentIndex)
        assertEquals(state.playQueue, syncedQueue)
    }

    @Test
    fun handleMediaItemEndedNotifiesSleepTimerExactlyOnce() {
        facade.handleMediaItemEnded(naturalCompletion = true)

        assertEquals(1, sleepTimerEvents)
    }

    @Test
    fun manualSeekDoesNotNotifySleepTimerButStillStopsTracking() {
        facade.handleMediaItemEnded(naturalCompletion = false)

        assertEquals(0, sleepTimerEvents)
        assertTrue(stoppedTracking)
        assertTrue(clearedTrackedSong)
    }

    @Test
    fun handlePlaybackEndedStopsUiPlaybackAndResetsPosition() {
        state = state.copy(isPlaying = true, currentPositionMs = 42L)

        facade.handlePlaybackEnded()

        assertFalse(state.isPlaying)
        assertEquals(0L, state.currentPositionMs)
    }

    // 鈹€鈹€ 鎺㈢储鎾斁锛?026-10-20锛夛細鏀跺惉缁撶畻 + 闃熷垪琛ュ厖 鈹€鈹€

    @Test
    fun explorePlaySettlesEndedSongAndRefillsWhenEndedSongWasSecondToLast() {
        var settledSongId: Int? = null
        var settledPlayedMs = -1L
        var exploreRefilled = false
        val exploreFacade = PlayerMediaEventFacade(
            state = { state },
            updateState = { transform -> state = transform(state) },
            stopPlaybackTracking = { stoppedTracking = true },
            clearTrackedSong = { clearedTrackedSong = true },
            trackedSongId = { 3 },
            currentPlayedMs = { 12_000L },
            remainingMediaItems = { remainingItems },
            refillInfinitePlayQueue = { _, _ -> },
            refillExplorePlayQueue = { exploreRefilled = true },
            onExploreSongSettled = { songId, playedMs ->
                settledSongId = songId
                settledPlayedMs = playedMs
            },
            syncPlayerQueue = { syncedQueue = it },
            log = { logs += it },
        )
        state = state.copy(isExplorePlay = true, isExploreModeActive = true)
        remainingItems = 0 // 鍒氱粨鏉熺殑鏄€掓暟绗簩棣栵細鏂板綋鍓嶆洸鐩箣鍚庡墿浣?0 棣?

        exploreFacade.handleMediaItemEnded(startedSongId = 4)

        assertEquals(3, settledSongId)
        assertEquals(12_000L, settledPlayedMs)
        assertTrue(exploreRefilled)
        assertTrue(logs.any { it.contains("explore play refill: remaining=0") })
    }

    @Test
    fun explorePlayDoesNotRefillWhenEndedSongWasThirdToLast() {
        // 鍥炲綊锛?026-10-20锛夛細鍊掓暟绗笁棣栧垏涓嬩竴棣栨椂锛屾柊褰撳墠鏇茬洰涔嬪悗鍓╀綑 1 棣?鈫?涓嶈ˉ闃熷垪锛岄伩鍏嶅洖鎷夐噸鎾?
        var exploreRefilled = false
        val exploreFacade = PlayerMediaEventFacade(
            state = { state },
            updateState = { transform -> state = transform(state) },
            stopPlaybackTracking = { stoppedTracking = true },
            clearTrackedSong = { clearedTrackedSong = true },
            trackedSongId = { 3 },
            currentPlayedMs = { 12_000L },
            remainingMediaItems = { remainingItems },
            refillInfinitePlayQueue = { _, _ -> },
            refillExplorePlayQueue = { exploreRefilled = true },
            onExploreSongSettled = { _, _ -> },
            syncPlayerQueue = { syncedQueue = it },
            log = { logs += it },
        )
        state = state.copy(isExplorePlay = true, isExploreModeActive = true)
        remainingItems = 1

        exploreFacade.handleMediaItemEnded(startedSongId = 4)

        assertFalse(exploreRefilled)
        assertTrue(logs.none { it.contains("explore play refill") })
    }

    @Test
    fun explorePlayDoesNotRefillWhenQueueHasEnoughSongs() {
        var exploreRefilled = false
        val exploreFacade = PlayerMediaEventFacade(
            state = { state },
            updateState = { transform -> state = transform(state) },
            stopPlaybackTracking = { stoppedTracking = true },
            clearTrackedSong = { clearedTrackedSong = true },
            trackedSongId = { 3 },
            currentPlayedMs = { 12_000L },
            remainingMediaItems = { remainingItems },
            refillInfinitePlayQueue = { _, _ -> },
            refillExplorePlayQueue = { exploreRefilled = true },
            onExploreSongSettled = { _, _ -> },
            syncPlayerQueue = { syncedQueue = it },
            log = { logs += it },
        )
        state = state.copy(isExplorePlay = true, isExploreModeActive = true)
        remainingItems = 4

        exploreFacade.handleMediaItemEnded()

        assertFalse(exploreRefilled)
    }

    @Test
    fun explorePlaySettleIsSkippedWhenTrackedSongIsNull() {
        var settled = false
        var exploreRefilled = false
        val exploreFacade = PlayerMediaEventFacade(
            state = { state },
            updateState = { transform -> state = transform(state) },
            stopPlaybackTracking = { stoppedTracking = true },
            clearTrackedSong = { clearedTrackedSong = true },
            trackedSongId = { null },
            currentPlayedMs = { 12_000L },
            remainingMediaItems = { remainingItems },
            refillInfinitePlayQueue = { _, _ -> },
            refillExplorePlayQueue = { exploreRefilled = true },
            onExploreSongSettled = { _, _ -> settled = true },
            syncPlayerQueue = { syncedQueue = it },
            log = { logs += it },
        )
        state = state.copy(isExplorePlay = true, isExploreModeActive = true)
        remainingItems = 0

        exploreFacade.handleMediaItemEnded()

        assertFalse(settled)
        assertTrue(exploreRefilled)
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
