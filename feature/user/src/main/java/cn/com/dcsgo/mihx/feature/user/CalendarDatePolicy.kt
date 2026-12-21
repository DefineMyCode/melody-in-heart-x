package cn.com.dcsgo.mihx.feature.user

import java.time.Clock
import java.time.DayOfWeek
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.temporal.TemporalAdjusters

/**
 * 日历日期变化策略（R-51）。
 *
 * 听歌足迹页原先用 `remember { LocalDate.now() }` 把「今天 / 本周 / 本月」
 * 固定在进入页面那一刻，跨午夜后不再更新。
 * 这里把判断抽成纯函数，便于 JVM 单元测试：
 * 页面拿到新日期后既刷新本地展示，也要通知上层重新查询统计。
 */

/** 两次采样是否落在不同的日历日（跨午夜即为变化）。 */
fun isCalendarDateChanged(previous: LocalDate, current: LocalDate): Boolean = previous != current

/** 是否需要重新拉取听歌足迹（跨日即需要；跨周、跨月必然跨日）。 */
fun needsFootprintReload(previous: LocalDate, current: LocalDate): Boolean =
    isCalendarDateChanged(previous, current)

/** 该日期所在周的周一（以周一为一周起点）。 */
fun weekStartOf(date: LocalDate): LocalDate =
    date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))

/** 是否跨周（以周一为界）。 */
fun isWeekChanged(previous: LocalDate, current: LocalDate): Boolean =
    weekStartOf(previous) != weekStartOf(current)

/** 是否跨月。 */
fun isMonthChanged(previous: LocalDate, current: LocalDate): Boolean =
    previous.year != current.year || previous.monthValue != current.monthValue

/** 日期检查的最长间隔：1 小时（兜底复核手动改表 / 时区变化）。 */
const val MAX_DATE_CHECK_INTERVAL_MS: Long = 60L * 60L * 1000L

/** 日期检查的最短间隔：1 秒（避免忙等）。 */
const val MIN_DATE_CHECK_INTERVAL_MS: Long = 1_000L

/**
 * 距离下一次日期检查的等待时长（毫秒）。
 *
 * 优先等到下一个午夜（跨午夜能立刻被发现），最长不超过 [MAX_DATE_CHECK_INTERVAL_MS]。
 *
 * @param clock 可注入时钟（测试用固定时钟钉住时间）
 * @param now   当前时间，默认取自 [clock]
 */
fun millisUntilNextDateCheck(
    clock: Clock,
    now: LocalDateTime = LocalDateTime.now(clock),
): Long {
    val nextMidnight = now.toLocalDate().plusDays(1).atStartOfDay()
    val untilMidnight = Duration.between(now, nextMidnight).toMillis()
    return untilMidnight.coerceIn(MIN_DATE_CHECK_INTERVAL_MS, MAX_DATE_CHECK_INTERVAL_MS)
}
