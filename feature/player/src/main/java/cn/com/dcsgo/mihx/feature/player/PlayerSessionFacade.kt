package cn.com.dcsgo.mihx.feature.player

import cn.com.dcsgo.mihx.core.model.PlayQueue
import cn.com.dcsgo.mihx.core.model.Song
import cn.com.dcsgo.mihx.domain.playback.PlaybackSessionCoordinator
import cn.com.dcsgo.mihx.domain.playback.PlaybackSessionResult
import cn.com.dcsgo.mihx.domain.playback.SeekCoordinator
import cn.com.dcsgo.mihx.domain.playback.SeekResult

class PlayerSessionFacade(
    private val state: () -> PlayerUiState,
    private val updateState: ((PlayerUiState) -> PlayerUiState) -> Unit,
    private val sessionCoordinator: PlaybackSessionCoordinator,
    private val seekCoordinator: SeekCoordinator,
    private val setTrackedSongId: (Int) -> Unit,
    private val updateSameNameSongs: (Song) -> Unit,
    private val savePlaybackState: () -> Unit,
    private val onPlaybackStateChanged: () -> Unit = {},
    /** seek 后把播放态校正为「正在播放」时调用：让时长 tracker 恢复累计。 */
    private val onPlaybackResumed: () -> Unit = {},
    /** seek 后把播放态校正为「已暂停」时调用：让时长 tracker 停止累计。 */
    private val onPlaybackPaused: () -> Unit = {},
    private val scheduleAfterSeek: (() -> Unit) -> Unit,
    private val log: (String) -> Unit,
) {
    fun pausePlayback() {
        val result = sessionCoordinator.pause(state().isPlaying)
        applyPlaybackSessionResult(result)
        if (result.shouldSavePlaybackState) {
            savePlaybackState()
        }
    }

    fun resumePlayback() {
        val current = state()
        applyPlaybackSessionResult(
            sessionCoordinator.resume(
                currentIsPlaying = current.isPlaying,
                hasCurrentSong = current.currentSong != null,
            )
        )
    }

    fun currentPlaybackPositionMs(): Long {
        return sessionCoordinator.currentPlaybackPositionMs(state().currentPositionMs)
    }

    fun startQueuePlayback(queue: PlayQueue, index: Int): Boolean {
        val result = sessionCoordinator.startQueuePlayback(queue, index) ?: return false
        applyPlaybackSessionResult(result)
        return true
    }

    fun prepareQueue(queue: PlayQueue, index: Int, positionMs: Long): Boolean {
        return sessionCoordinator.prepareQueue(queue, index, positionMs)
    }

    fun startSinglePlayback(song: Song): Boolean {
        val result = sessionCoordinator.startSinglePlayback(song) ?: return false
        applyPlaybackSessionResult(result)
        return true
    }

    fun startSeeking() {
        seekCoordinator.startSeeking()
    }

    fun endSeeking(positionMs: Long) {
        applySeekResult(seekCoordinator.endSeeking(positionMs))
    }

    fun seekTo(positionMs: Long) {
        applySeekResult(seekCoordinator.seekTo(positionMs))
    }

    private fun applyPlaybackSessionResult(result: PlaybackSessionResult) {
        result.trackedSongId?.let(setTrackedSongId)
        result.sameNameSong?.let(updateSameNameSongs)
        result.stateUpdate?.let { update ->
            updateState { current ->
                current.copy(
                    currentSong = update.currentSong ?: current.currentSong,
                    isPlaying = update.isPlaying ?: current.isPlaying,
                    currentPositionMs = update.currentPositionMs ?: current.currentPositionMs,
                    durationMs = update.durationMs ?: current.durationMs,
                )
            }
            if (update.isPlaying != null) {
                onPlaybackStateChanged()
            }
        }
    }

    private fun applySeekResult(result: SeekResult) {
        updateState { it.copy(currentPositionMs = result.positionMs) }
        if (result.shouldSyncIsPlaying) {
            syncIsPlayingAfterSeek()
        }
    }

    private fun syncIsPlayingAfterSeek() {
        scheduleAfterSeek {
            val actualIsPlaying = seekCoordinator.syncedIsPlayingAfterSeek()
            if (actualIsPlaying == null) return@scheduleAfterSeek
            val previous = state().isPlaying
            if (actualIsPlaying == previous) return@scheduleAfterSeek
            log("syncIsPlayingAfterSeek: fixing isPlaying $previous -> $actualIsPlaying")
            updateState { it.copy(isPlaying = actualIsPlaying) }
            // 播放态发生**跃变**后必须同步两件事（R-28）：
            // 1) 进度 ticker —— 否则 UI 显示「在播」但进度与自动保存一直冻结；
            // 2) 时长 tracker —— 否则恢复播放后播放时长不再累计。
            onPlaybackStateChanged()
            if (actualIsPlaying) onPlaybackResumed() else onPlaybackPaused()
        }
    }
}
