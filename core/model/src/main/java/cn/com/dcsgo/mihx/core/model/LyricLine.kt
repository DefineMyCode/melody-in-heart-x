package cn.com.dcsgo.mihx.core.model

/**
 * 单行歌词数据
 *
 * @param timeMs 该行歌词开始的时间戳（毫秒）
 * @param text 歌词文本内容
 */
data class LyricLine(
    val timeMs: Long,
    val text: String
)

/**
 * 歌词数据
 *
 * @param lines 按时间排序的歌词行列表
 * @param title 歌曲标题（可能为空）
 * @param artist 艺术家名称（可能为空）
 */
data class Lyrics(
    val lines: List<LyricLine>,
    val title: String = "",
    val artist: String = ""
) {
    companion object {
        val EMPTY = Lyrics(emptyList())

        /**
         * 高亮提前量：预滚动补偿（滚动动画 ~300ms 与高亮过渡期间行尚未居中），
         * 2026-09-03 歌词实时性优化（ticker 200ms + offset 解析 + 本常量）。
         */
        const val HIGHLIGHT_LEAD_MS = 300L
    }

    /**
     * 是否含有有效时间戳（存在 timeMs > 0 的行）。
     *
     * 内嵌纯文本歌词（无时间戳）所有行的 timeMs 都是 0，此时没有"当前行"可言：
     * 不能高亮任何一行，也不能按播放进度自动滚动
     * （评审 2026-12-21 · R-44）。
     */
    val hasTimestamps: Boolean = lines.any { it.timeMs > 0 }

    /**
     * 根据当前播放进度，找到当前应该高亮的那一行歌词索引
     *
     * @param currentTimeMs 当前播放时间（毫秒）
     * @param leadMs 预滚动补偿（毫秒）：提前判定为当前行，抵消滚动动画 + 高亮过渡的
     *   固有延迟（约 300ms）；负值可整体延后。行在视口中的居中位置由歌词视图的
     *   滚动偏移保证，与本提前量无关。
     * @return 当前应该高亮的歌词行索引；歌词为空、歌词没有时间戳或没有找到则返回 -1
     */
    fun getCurrentLineIndex(currentTimeMs: Long, leadMs: Long = HIGHLIGHT_LEAD_MS): Int {
        if (lines.isEmpty()) return -1

        // 无时间戳歌词：所有行 timeMs 都是 0，若继续按时间比较会把最后一行误判为
        // 当前行（并触发自动滚动），因此一律返回 -1（评审 2026-12-21 · R-44）。
        if (!hasTimestamps) return -1

        // 找到最后一个小于等于（当前时间 + 提前量）的歌词行
        val effectiveTimeMs = currentTimeMs + leadMs
        var index = -1
        for (i in lines.indices) {
            if (lines[i].timeMs <= effectiveTimeMs) {
                index = i
            } else {
                break
            }
        }
        return index
    }
}
