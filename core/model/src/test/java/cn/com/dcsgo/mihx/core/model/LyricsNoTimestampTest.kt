package cn.com.dcsgo.mihx.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 无时间戳歌词的当前行计算（评审 2026-12-21 · R-44）。
 *
 * 内嵌纯文本歌词所有行的 timeMs 都是 0，这种歌词没有"当前行"：
 * 既不能高亮最后一行，也不能触发自动滚动，否则会一直停在末行。
 */
class LyricsNoTimestampTest {

    private val untimestamped = Lyrics(
        lines = listOf(
            LyricLine(0L, "第一句"),
            LyricLine(0L, "第二句"),
            LyricLine(0L, "第三句"),
        ),
    )

    @Test
    fun `untimestamped lyrics report no timestamps`() {
        assertFalse(untimestamped.hasTimestamps)
        assertFalse(Lyrics.EMPTY.hasTimestamps)
    }

    @Test
    fun `untimestamped lyrics never resolve a current line`() {
        // 任意播放进度都没有当前行（包括最后一行）
        assertEquals(-1, untimestamped.getCurrentLineIndex(0L))
        assertEquals(-1, untimestamped.getCurrentLineIndex(30_000L))
        assertEquals(-1, untimestamped.getCurrentLineIndex(Long.MAX_VALUE / 2))
        // 不取预滚动提前量时同样没有当前行
        assertEquals(-1, untimestamped.getCurrentLineIndex(30_000L, leadMs = 0L))
    }

    @Test
    fun `timestamped lyrics keep the existing current line behaviour`() {
        val lyrics = Lyrics(
            lines = listOf(
                LyricLine(10_000L, "第一句"),
                LyricLine(20_000L, "第二句"),
            ),
        )
        assertTrue(lyrics.hasTimestamps)
        assertEquals(-1, lyrics.getCurrentLineIndex(0L))
        assertEquals(0, lyrics.getCurrentLineIndex(10_000L))
        assertEquals(1, lyrics.getCurrentLineIndex(25_000L))
    }
}
