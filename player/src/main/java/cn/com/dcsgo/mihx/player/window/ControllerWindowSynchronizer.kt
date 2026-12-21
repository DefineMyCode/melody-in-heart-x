package cn.com.dcsgo.mihx.player.window

import cn.com.dcsgo.mihx.core.model.PlayQueue
import cn.com.dcsgo.mihx.domain.playback.ControllerQueuePlan

class ControllerWindowSynchronizer(
    private val planner: PlaybackWindowPlanner = PlaybackWindowPlanner(),
) {
    private var lastWindow: PlaybackWindowState? = null

    @Synchronized
    fun planIfNeeded(queue: PlayQueue): PlaybackWindowState? {
        val existing = lastWindow
        if (existing != null && queue.currentIndex in existing.controllerQueueIndices) {
            return null
        }

        return planner.plan(queue)?.also { lastWindow = it }
    }

    @Synchronized
    fun planControllerQueue(
        queue: PlayQueue,
        force: Boolean = true,
    ): ControllerQueuePlan? {
        if (force) {
            invalidate()
        }
        val window = planIfNeeded(queue) ?: lastWindow ?: return null
        val currentWindowIndex = window.controllerQueueIndices
            .indexOf(queue.currentIndex)
            .takeIf { it >= 0 }
            ?: window.controllerStartIndex
        return ControllerQueuePlan(
            songs = window.songs,
            startIndex = currentWindowIndex,
            sourceQueueIndices = window.controllerQueueIndices,
        )
    }

    @Synchronized
    fun invalidate() {
        lastWindow = null
    }
}
