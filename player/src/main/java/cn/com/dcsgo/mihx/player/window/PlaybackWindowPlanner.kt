package cn.com.dcsgo.mihx.player.window

import cn.com.dcsgo.mihx.core.model.PlayQueue
import cn.com.dcsgo.mihx.core.model.Song
import cn.com.dcsgo.mihx.domain.playback.ControllerQueuePlanner

class PlaybackWindowPlanner(
    private val previousCount: Int = DEFAULT_PREVIOUS_COUNT,
    private val nextCount: Int = DEFAULT_NEXT_COUNT,
    private val isPlayable: (Song) -> Boolean = { it.uri != null },
) {
    fun plan(queue: PlayQueue): PlaybackWindowState? {
        val controllerQueue = ControllerQueuePlanner.plan(queue, isPlayable = isPlayable) ?: return null

        val start = (controllerQueue.startIndex - previousCount).coerceAtLeast(0)
        val endExclusive = (controllerQueue.startIndex + nextCount + 1)
            .coerceAtMost(controllerQueue.songs.size)
        return PlaybackWindowState(
            songs = controllerQueue.songs.subList(start, endExclusive).toList(),
            controllerStartIndex = controllerQueue.startIndex - start,
            fullQueueStartIndex = start,
            fullQueueCurrentIndex = queue.currentIndex,
            controllerQueueIndices = controllerQueue.sourceQueueIndices
                .subList(start, endExclusive)
                .toList(),
        )
    }

    companion object {
        const val DEFAULT_PREVIOUS_COUNT = ControllerQueuePlanner.DEFAULT_WINDOW_PREVIOUS_COUNT
        const val DEFAULT_NEXT_COUNT = ControllerQueuePlanner.DEFAULT_WINDOW_NEXT_COUNT
    }
}
