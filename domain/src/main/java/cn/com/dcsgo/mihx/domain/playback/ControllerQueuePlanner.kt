package cn.com.dcsgo.mihx.domain.playback

import cn.com.dcsgo.mihx.core.model.PlayQueue
import cn.com.dcsgo.mihx.core.model.Song

/**
 * Builds the ordered queue that is handed to the platform playback controller.
 *
 * The business queue keeps the complete UI-visible queue. This planner converts it
 * into the playback order expected by the controller without depending on Media3.
 */
object ControllerQueuePlanner {
    const val DEFAULT_WINDOW_PREVIOUS_COUNT = 20
    const val DEFAULT_WINDOW_NEXT_COUNT = 50

    fun plan(
        queue: PlayQueue,
        requestedIndex: Int = queue.currentIndex,
        isPlayable: (Song) -> Boolean = { it.uri != null },
    ): ControllerQueuePlan? {
        if (queue.isEmpty) return null

        // 评审 2026-10-27 · M-10：原实现把 `currentPlayOrderIndices()` 算了两遍
        // （orderedSongs 一遍 + orderedStartIndex 一遍），而它在 SHUFFLE 模式下
        // 本身就是 O(n²) —— 每次窗口规划（队列同步 / 切歌）都要付 2 × O(n²)。
        // 这里**算一次**，两个下游共用同一份结果。
        val orderIndices = queue.currentPlayOrderIndices()
        val orderedEntries = orderIndices
            .mapNotNull { index -> queue.songs.getOrNull(index)?.let { song -> index to song } }
            .ifEmpty { queue.songs.mapIndexed { index, song -> index to song } }
        if (orderedEntries.isEmpty()) return null

        val orderedStartIndex = orderedStartIndex(orderIndices, requestedIndex, queue)
        val playable = orderedEntries.withIndex()
            .filter { (_, entry) -> isPlayable(entry.second) }
        if (playable.isEmpty()) return null

        val playableStartIndex = playable.indexOfFirst { it.index == orderedStartIndex }
            .takeIf { it >= 0 }
            ?: playable.indexOfFirst { it.index > orderedStartIndex }.takeIf { it >= 0 }
            ?: playable.lastIndex

        return ControllerQueuePlan(
            songs = playable.map { it.value.second },
            startIndex = playableStartIndex,
            sourceQueueIndices = playable.map { it.value.first },
        )
    }

    /** 将 controller 窗口内索引映射回完整业务队列，保留重复 songId 的 occurrence。 */
    fun sourceQueueIndexForWindow(
        queue: PlayQueue,
        controllerIndex: Int,
        controllerItemCount: Int,
        previousCount: Int = DEFAULT_WINDOW_PREVIOUS_COUNT,
        nextCount: Int = DEFAULT_WINDOW_NEXT_COUNT,
        isPlayable: (Song) -> Boolean = { it.uri != null },
    ): Int? {
        if (controllerIndex !in 0 until controllerItemCount) return null
        val plan = plan(queue, isPlayable = isPlayable) ?: return null
        val windowStart = (plan.startIndex - previousCount).coerceAtLeast(0)
        val windowEnd = (plan.startIndex + nextCount + 1).coerceAtMost(plan.songs.size)
        if (windowEnd - windowStart != controllerItemCount) return null
        return plan.sourceQueueIndices.getOrNull(windowStart + controllerIndex)
    }

    private fun orderedStartIndex(
        orderIndices: List<Int>,
        requestedIndex: Int,
        queue: PlayQueue,
    ): Int {
        val safeRequestedIndex = requestedIndex.coerceIn(0, queue.songs.lastIndex)
        return orderIndices
            .indexOf(safeRequestedIndex)
            .takeIf { it >= 0 }
            ?: 0
    }
}
