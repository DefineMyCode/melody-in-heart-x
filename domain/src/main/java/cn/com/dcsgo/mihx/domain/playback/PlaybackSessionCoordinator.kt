package cn.com.dcsgo.mihx.domain.playback

import cn.com.dcsgo.mihx.core.model.PlayQueue
import cn.com.dcsgo.mihx.core.model.Song

enum class PlaybackStartResult {
    STARTED,
    PENDING_CONNECTION,
    FAILED,
}

interface PlaybackSessionController {
    val hasCurrentMediaItem: Boolean
    val isPlaying: Boolean?

    fun playQueue(plan: ControllerQueuePlan): PlaybackStartResult
    fun prepareQueue(plan: ControllerQueuePlan, positionMs: Long)
    fun playSingle(song: Song): Boolean
    fun pause()
    fun play()
    fun seekTo(positionMs: Long)
    fun currentPositionMs(fallback: Long = 0L): Long
    fun durationMs(fallback: Long = 0L): Long
}

interface PlaybackDurationTracker {
    /**
     * 开始播放新歌曲。
     * @param initialPlayedMs 本次会话开始前已播放的时长（杀进程恢复播放时传入恢复点进度，
     *                        使被杀前已播部分计入统计；正常从头播放为 0）
     */
    fun startPlayback(songId: Int, durationMs: Long, initialPlayedMs: Long = 0L)
    fun pausePlayback()
    fun resumePlayback()
    fun startSeeking()
    fun endSeeking()
}

interface PlaybackDurationMonitor : PlaybackDurationTracker {
    fun updateDuration(songId: Int, durationMs: Long)
    fun stopPlayback()
    fun release()

    /** 当前歌曲累计实际播放时长（毫秒，不含暂停/拖动进度时段）——探索播放收听结果结算用 */
    fun currentPlayedMs(): Long
}

fun interface PlaybackDurationMonitorFactory {
    fun create(): PlaybackDurationMonitor
}

data class PlaybackSessionStateUpdate(
    val currentSong: Song? = null,
    val isPlaying: Boolean? = null,
    val currentPositionMs: Long? = null,
    val durationMs: Long? = null,
)

data class PlaybackSessionResult(
    val stateUpdate: PlaybackSessionStateUpdate? = null,
    val trackedSongId: Int? = null,
    val sameNameSong: Song? = null,
    val shouldSavePlaybackState: Boolean = false,
)

class PlaybackSessionCoordinator(
    private val controller: PlaybackSessionController,
    private val durationTracker: PlaybackDurationTracker,
    private val planControllerQueue: (PlayQueue, Int) -> ControllerQueuePlan?,
) : SeekPlaybackSession {
    fun pause(currentIsPlaying: Boolean): PlaybackSessionResult {
        controller.pause()
        if (!currentIsPlaying) return PlaybackSessionResult()

        durationTracker.pausePlayback()
        return PlaybackSessionResult(
            stateUpdate = PlaybackSessionStateUpdate(isPlaying = false),
            shouldSavePlaybackState = true,
        )
    }

    fun resume(currentIsPlaying: Boolean, hasCurrentSong: Boolean): PlaybackSessionResult {
        controller.play()
        if (currentIsPlaying || !hasCurrentSong) return PlaybackSessionResult()

        durationTracker.resumePlayback()
        return PlaybackSessionResult(
            stateUpdate = PlaybackSessionStateUpdate(isPlaying = true),
        )
    }

    fun currentPlaybackPositionMs(fallback: Long): Long {
        return controller.currentPositionMs(fallback)
    }

    override fun seekTo(positionMs: Long) {
        controller.seekTo(positionMs)
    }

    override fun startSeeking() {
        durationTracker.startSeeking()
    }

    override fun endSeeking() {
        durationTracker.endSeeking()
    }

    fun startQueuePlayback(queue: PlayQueue, index: Int): PlaybackSessionResult? {
        val controllerQueue = planControllerQueue(queue, index) ?: return null
        // 实际播放的是过滤/重排后的 controllerQueue，按它的 startIndex 取歌，
        // 避免跟踪/统计/展示用错 queue.songs[index]（可能与实际播放曲目不一致）。
        val song = controllerQueue.songs.getOrNull(controllerQueue.startIndex) ?: return null
        if (controller.playQueue(controllerQueue) != PlaybackStartResult.STARTED) {
            // 等待连接时不预写 isPlaying/tracker；实际播放快照到达后由
            // ControllerPlaybackStateSynchronizer.playbackStart 完成同样的启动结算。
            return null
        }
        val duration = controller.durationMs()
        durationTracker.startPlayback(song.id, duration)
        return PlaybackSessionResult(
            stateUpdate = playingState(song, duration),
            trackedSongId = song.id,
            sameNameSong = song,
        )
    }

    fun prepareQueue(queue: PlayQueue, index: Int, positionMs: Long): Boolean {
        val controllerQueue = planControllerQueue(queue, index) ?: return false
        controller.prepareQueue(controllerQueue, positionMs)
        return true
    }

    fun startSinglePlayback(song: Song): PlaybackSessionResult? {
        if (!controller.playSingle(song)) return null
        val duration = controller.durationMs()
        durationTracker.startPlayback(song.id, duration)
        return PlaybackSessionResult(
            stateUpdate = playingState(song, duration),
            trackedSongId = song.id,
            sameNameSong = song,
        )
    }

    private fun playingState(song: Song, duration: Long): PlaybackSessionStateUpdate {
        return PlaybackSessionStateUpdate(
            currentSong = song,
            isPlaying = true,
            currentPositionMs = 0L,
            durationMs = duration,
        )
    }
}
