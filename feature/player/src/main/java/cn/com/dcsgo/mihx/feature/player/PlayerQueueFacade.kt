package cn.com.dcsgo.mihx.feature.player

import cn.com.dcsgo.mihx.core.model.PlayMode
import cn.com.dcsgo.mihx.core.model.PlayQueue
import cn.com.dcsgo.mihx.core.model.Song
import cn.com.dcsgo.mihx.domain.playback.PlaybackQueueActionPlanner

class PlayerQueueFacade(
    private val state: () -> PlayerUiState,
    private val updateState: ((PlayerUiState) -> PlayerUiState) -> Unit,
    private val playFromQueue: (PlayQueue, Int) -> Unit,
    private val syncPlayerQueue: (PlayQueue) -> Unit,
    private val clearControllerPlaylist: () -> Boolean,
    private val clearPlaybackState: () -> Unit,
    private val savePlaybackState: () -> Unit,
    private val log: (String) -> Unit,
    private val planner: PlaybackQueueActionPlanner = PlaybackQueueActionPlanner(),
    private val onQueueSessionChanged: () -> Unit = {},
) {
    fun setPlayQueue(
        songs: List<Song>,
        startIndex: Int = 0,
        mode: PlayMode? = null,
        exitInfinitePlay: Boolean = true,
    ) {
        val plan = planner.replaceQueue(
            currentQueue = state().playQueue,
            songs = songs,
            startIndex = startIndex,
            mode = mode,
            exitInfinitePlay = exitInfinitePlay,
        ) ?: return
        applyPlan(plan)
    }

    fun addToPlayQueue(song: Song): Boolean {
        val plan = planner.addSong(state().playQueue, song) ?: return false
        applyPlan(plan)
        return true
    }

    fun addSongToNextPlay(song: Song) {
        val current = state()
        val plan = planner.addSongAsNext(
            queue = current.playQueue,
            song = song,
            playModeBeforeNext = current.playModeBeforeNext,
            isInfinitePlay = current.isInfinitePlay,
        )
        applyPlan(plan)
    }

    fun addSongsToNextPlay(songs: List<Song>): Int {
        val current = state()
        val plan = planner.addSongsAsNext(
            queue = current.playQueue,
            songs = songs,
            playModeBeforeNext = current.playModeBeforeNext,
            isInfinitePlay = current.isInfinitePlay,
        ) ?: return 0
        applyPlan(plan)
        return plan.addedCount
    }

    fun addToPlayQueue(songs: List<Song>): Int {
        val plan = planner.addSongs(state().playQueue, songs) ?: return 0
        applyPlan(plan)
        return plan.addedCount
    }

    fun removeFromPlayQueue(songId: Int) {
        applyPlan(planner.removeSong(state().playQueue, songId))
    }

    fun removeSongsFromPlayQueue(songIds: Collection<Int>) {
        val plan = planner.removeSongs(state().playQueue, songIds) ?: return
        applyPlan(plan)
    }

    fun removeFromPlayQueueAt(index: Int) {
        applyPlan(planner.removeSongAt(state().playQueue, index))
    }

    fun clearPlayQueue() {
        applyPlan(planner.clearQueue())
    }

    fun togglePlayMode() {
        val currentMode = state().playQueue.playMode
        val plan = planner.togglePlayMode(state().playQueue)
        applyPlan(plan)
        log("Play mode changed: ${currentMode.label} -> ${plan.queue.playMode.label}")
    }

    fun setPlayMode(mode: PlayMode) {
        applyPlan(planner.setPlayMode(state().playQueue, mode))
    }

    fun playQueueItem(index: Int): Boolean {
        val plan = planner.playQueueItem(state().playQueue, index) ?: return false
        applyPlan(plan)
        return true
    }

    private fun applyPlan(plan: PlaybackQueueActionPlanner.Plan) {
        onQueueSessionChanged()
        updateState { current ->
            var updated = current.copy(playQueue = plan.queue)
            if (plan.exitInfinitePlay) {
                updated = updated.copy(
                    isInfinitePlay = false,
                    infinitePlayedSongIds = emptySet(),
                    // 探索播放（2026-10-21）：用户手动替换队列（点歌单/TOP榜/歌手/专辑等）
                    // 即退出探索会话——播放页按钮回到「无限随机播放」、探索自动补充关闭；
                    // 再点「随心播放」仍按设置模式重新进入探索。
                    isExplorePlay = false,
                )
            }
            plan.nextPlayState?.let { next ->
                updated = updated.copy(
                    nextPlaySongId = next.songId,
                    playModeBeforeNext = next.playModeBeforeNext,
                    skipNextRefill = next.skipNextRefill,
                )
            }
            if (plan.removedSongIds.isNotEmpty()) {
                updated = updated.copy(
                    infinitePlayedSongIds = updated.infinitePlayedSongIds - plan.removedSongIds,
                )
                if (updated.nextPlaySongId in plan.removedSongIds) {
                    updated = updated.copy(
                        nextPlaySongId = null,
                        playModeBeforeNext = null,
                        skipNextRefill = false,
                    )
                }
            }
            if (plan.selectCurrentSong) {
                updated = updated.copy(
                    currentSong = plan.queue.currentSong,
                    isPlaying = false,
                    currentPositionMs = 0L,
                )
            } else if (plan.clearCurrentSong) {
                updated = updated.copy(
                    currentSong = null,
                    isPlaying = false,
                    currentPositionMs = 0L,
                )
            }
            if (plan.clearDuration) {
                updated = updated.copy(durationMs = 0L)
            }
            updated
        }

        when (val action = plan.playbackAction) {
            is PlaybackQueueActionPlanner.PlaybackAction.PlayQueueIndex -> {
                playFromQueue(plan.queue, action.index)
            }
            PlaybackQueueActionPlanner.PlaybackAction.SyncQueue -> syncPlayerQueue(plan.queue)
            PlaybackQueueActionPlanner.PlaybackAction.ClearController -> clearControllerPlaylist()
            PlaybackQueueActionPlanner.PlaybackAction.None -> Unit
        }

        if (plan.clearPlaybackState) {
            clearPlaybackState()
        }
        if (plan.savePlaybackState) {
            savePlaybackState()
        }
    }
}
