package cn.com.dcsgo.mihx.ui.lyrics

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 歌词自动滚动的目标计算（评审 2026-12-21 · R-45）。
 *
 * LazyColumn 顶部有一个 spacer 占位条目，歌词行索引必须加上它才是条目索引；
 * 垂直偏移按视口高度计算，让当前行落在视口中央。
 */
class LyricsScrollTargetTest {

    @Test
    fun `target index accounts for the top spacer item`() {
        // 顶部 1 个 spacer 占位条目：歌词第 0 行对应条目 1，第 3 行对应条目 4
        assertEquals(1, lyricsScrollTargetIndex(0, 1))
        assertEquals(4, lyricsScrollTargetIndex(3, 1))
        // 没有占位条目时就是歌词行索引本身
        assertEquals(3, lyricsScrollTargetIndex(3, 0))
    }

    @Test
    fun `no current line means no scroll target`() {
        // 无时间戳歌词的当前行恒为 -1，此时不滚动
        assertEquals(-1, lyricsScrollTargetIndex(-1, 1))
    }

    @Test
    fun `centering offset places the active line in the middle of the viewport`() {
        // 视口 1000px、当前行 100px：行顶部距视口顶部 450px
        assertEquals(-450, lyricsCenteringOffset(1000, 100))
        // 行比视口还高时不再往下推
        assertEquals(0, lyricsCenteringOffset(100, 200))
        // 行高未知（0）时按视口中心估算
        assertEquals(-500, lyricsCenteringOffset(1000, 0))
    }
}
