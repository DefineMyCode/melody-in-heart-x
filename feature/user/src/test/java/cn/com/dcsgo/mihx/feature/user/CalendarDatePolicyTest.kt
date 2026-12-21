package cn.com.dcsgo.mihx.feature.user

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * 跨午夜检测（R-51）的回归测试。
 *
 * 听歌足迹页原先用 `remember { LocalDate.now() }` 把「今天 / 本周 / 本月」
 * 固定在进入页面那一刻，跨午夜后不再更新；这里锁定纯函数版的判定逻辑。
 */
class CalendarDatePolicyTest {

    @Test
    fun `same calendar date is not a change`() {
        assertFalse(isCalendarDateChanged(LocalDate.of(2026, 12, 21), LocalDate.of(2026, 12, 21)))
    }

    @Test
    fun `crossing midnight is a change`() {
        assertTrue(isCalendarDateChanged(LocalDate.of(2026, 12, 21), LocalDate.of(2026, 12, 22)))
    }

    @Test
    fun `reload is needed only when the calendar date changed`() {
        val before = LocalDate.of(2026, 12, 21)

        assertFalse(needsFootprintReload(before, before))
        assertTrue(needsFootprintReload(before, before.plusDays(1)))
    }

    @Test
    fun `week start is monday`() {
        assertEquals(LocalDate.of(2026, 12, 21), weekStartOf(LocalDate.of(2026, 12, 21)))
        assertEquals(LocalDate.of(2026, 12, 21), weekStartOf(LocalDate.of(2026, 12, 27)))
    }

    @Test
    fun `week and month changes are detected`() {
        val monday = LocalDate.of(2026, 12, 21)

        assertFalse(isWeekChanged(monday, monday.plusDays(6)))
        assertTrue(isWeekChanged(monday, monday.plusDays(7)))
        assertFalse(isMonthChanged(monday, LocalDate.of(2026, 12, 31)))
        assertTrue(isMonthChanged(monday, LocalDate.of(2027, 1, 1)))
    }

    @Test
    fun `next check waits at most one hour`() {
        val clock = fixedClock("2026-12-21T07:30:00Z")

        val wait = millisUntilNextDateCheck(clock, LocalDateTime.of(2026, 12, 21, 15, 30))

        assertEquals(MAX_DATE_CHECK_INTERVAL_MS, wait)
    }

    @Test
    fun `next check waits until midnight when midnight is close`() {
        val clock = fixedClock("2026-12-21T15:59:30Z")

        val wait = millisUntilNextDateCheck(clock)

        assertEquals(30_000L, wait)
    }

    private fun fixedClock(instant: String): Clock =
        Clock.fixed(Instant.parse(instant), ZoneId.of("Asia/Shanghai"))
}
