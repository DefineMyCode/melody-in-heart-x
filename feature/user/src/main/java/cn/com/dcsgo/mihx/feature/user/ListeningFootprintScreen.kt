package cn.com.dcsgo.mihx.feature.user

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import cn.com.dcsgo.mihx.core.common.time.formatHoursMinutes
import cn.com.dcsgo.mihx.domain.repository.DayDuration
import cn.com.dcsgo.mihx.domain.repository.ListeningFootprint
import cn.com.dcsgo.mihx.domain.repository.YearListeningStat
import java.time.Clock
import java.time.LocalDate
import kotlinx.coroutines.delay

private val WEEK_LABELS = listOf("一", "二", "三", "四", "五", "六", "日")
private val TAB_LABELS = listOf("周", "月", "年")

/**
 * 听歌足迹页（显式状态模型，R-49 / R-51）。
 *
 * 结构（单个 LazyColumn，标题与总时长随滚动滚出，周/月/年 Tab 吸顶）：
 * - 顶部：标题栏（返回 + 听歌足迹）+ 全局累计总时长；
 * - 吸顶：周 / 月 / 年 切换；
 * - 内容：周 → 本年第 N 周柱状图（左右切换）；月 → 本月日历热力图（左右切换）；年 → 年度卡片。
 *
 * 状态由 [ListeningFootprintUiState] 显式给出：加载中 / 有数据 / 读取失败。
 * 读取失败时展示错误信息并提供重试；头部（标题 + 返回）在三种状态下都渲染。
 *
 * @param state          页面状态（加载中 / 有数据 / 读取失败）
 * @param onBack         返回
 * @param dailyListeningGoalMinutes 每日听歌时长目标（分钟）
 * @param clock          可注入时钟（决定「今天」；默认系统时钟）
 * @param onDateChanged  跨午夜时回调新日期，上层据此重新查询统计
 * @param onRetry        读取失败后的重试
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ListeningFootprintScreen(
    state: ListeningFootprintUiState,
    onBack: () -> Unit,
    dailyListeningGoalMinutes: Int = 120,
    clock: Clock = Clock.systemDefaultZone(),
    onDateChanged: (LocalDate) -> Unit = {},
    onRetry: () -> Unit = {},
) {
    var tab by rememberSaveable { mutableIntStateOf(0) }

    // 「今天」不再被 remember 固定：跨午夜由时钟检测后刷新，并通知上层重新查询（R-51）。
    var today by remember { mutableStateOf(LocalDate.now(clock)) }
    val currentClock by rememberUpdatedState(clock)
    val currentOnDateChanged by rememberUpdatedState(onDateChanged)
    LaunchedEffect(Unit) {
        while (true) {
            val now = LocalDate.now(currentClock)
            if (isCalendarDateChanged(today, now)) {
                today = now
                currentOnDateChanged(now)
            }
            delay(millisUntilNextDateCheck(currentClock))
        }
    }

    Scaffold(containerColor = MaterialTheme.colorScheme.surface) { padding ->
        val content = state as? ListeningFootprintUiState.Content
        if (content == null) {
            FootprintStatusSection(
                onBack = onBack,
                modifier = Modifier.fillMaxSize().padding(padding),
            ) {
                when (state) {
                    ListeningFootprintUiState.Loading -> {
                        CircularProgressIndicator()
                        Spacer(modifier = Modifier.height(16.dp))
                        Text(
                            text = "正在加载听歌数据…",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    is ListeningFootprintUiState.Error -> {
                        Text(
                            text = "读取听歌数据失败",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.error,
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = state.message,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                        Spacer(modifier = Modifier.height(20.dp))
                        Button(
                            onClick = onRetry,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("重试")
                        }
                    }

                    else -> Unit
                }
            }
            return@Scaffold
        }

        val footprint = content.footprint
        val currentYear = content.currentYear.takeIf { it > 0 } ?: today.year
        val dailyMap = remember(footprint.yearDaily) {
            footprint.yearDaily.associate { it.day to it.durationMs }
        }
        val weekMondays = remember(currentYear, today) { mondaysOfYear(currentYear, today) }
        var weekIndex by rememberSaveable(currentYear, weekMondays.size) {
            mutableIntStateOf((weekMondays.size - 1).coerceAtLeast(0))
        }
        val currentMonth = today.monthValue
        var monthIndex by rememberSaveable(currentYear, currentMonth) { mutableIntStateOf(currentMonth) }
        val sortedYearStats = remember(footprint.yearStats) { footprint.yearStats.sortedByDescending { it.year } }
        // 热力图分档基准：每日听歌目标；0（无目标）或低于 60 分钟统一按 60 分钟。
        val monthGoalMinutes = dailyListeningGoalMinutes.coerceAtLeast(60)

        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(bottom = 28.dp),
        ) {
            item(key = "header") {
                FootprintHeader(lifetimeTotalMs = footprint.lifetimeTotalMs, onBack = onBack)
            }
            stickyHeader(key = "tabs") {
                FootprintTabs(selected = tab, onSelect = { tab = it })
            }
            when (tab) {
                0 -> item(key = "week") {
                    WeekSection(
                        monday = weekMondays.getOrNull(weekIndex),
                        dailyMap = dailyMap,
                        today = today,
                        index = weekIndex,
                        count = weekMondays.size,
                        onPrev = { if (weekIndex > 0) weekIndex-- },
                        onNext = { if (weekIndex < weekMondays.size - 1) weekIndex++ },
                    )
                }

                1 -> item(key = "month") {
                    MonthSection(
                        year = currentYear,
                        month = monthIndex,
                        dailyMap = dailyMap,
                        today = today,
                        maxMonth = currentMonth,
                        goalMinutes = monthGoalMinutes,
                        onPrev = { if (monthIndex > 1) monthIndex-- },
                        onNext = { if (monthIndex < currentMonth) monthIndex++ },
                    )
                }

                else -> {
                    if (sortedYearStats.isEmpty()) {
                        item(key = "year_empty") { EmptyHint("还没有年度数据") }
                    } else {
                        items(sortedYearStats, key = { "year_${it.year}" }) { stat ->
                            YearCard(stat)
                        }
                    }
                }
            }
        }
    }
}

/**
 * 过渡兼容入口（R-49）：把旧的「footprint + isLoading」参数映射为显式状态模型。
 *
 * 仅供尚未改造的 [ListeningFootprintRoute] 使用；新代码请直接调用接受
 * [ListeningFootprintUiState] 的重载，避免再次出现「null 既表示加载中又表示读取失败」。
 */
@Composable
fun ListeningFootprintScreen(
    footprint: ListeningFootprint?,
    isLoading: Boolean,
    currentYear: Int,
    dailyListeningGoalMinutes: Int,
    onBack: () -> Unit,
) {
    val state = when {
        isLoading -> ListeningFootprintUiState.Loading
        footprint != null -> ListeningFootprintUiState.Content(footprint, currentYear)
        else -> ListeningFootprintUiState.Error("未能读取听歌数据")
    }
    ListeningFootprintScreen(
        state = state,
        onBack = onBack,
        dailyListeningGoalMinutes = dailyListeningGoalMinutes,
    )
}

// ─────────────────────────────────────────────────────────────────
// 状态骨架（加载中 / 读取失败）
// ─────────────────────────────────────────────────────────────────

/**
 * 加载中 / 读取失败时的页面骨架：头部照常渲染，数据区居中展示状态。
 */
@Composable
private fun FootprintStatusSection(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Column(modifier = modifier) {
        FootprintHeader(lifetimeTotalMs = null, onBack = onBack)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 24.dp),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                content()
            }
        }
    }
}

// ─────────────────────────────────────────────────────────────────
// 头部（标题 + 总时长）
// ─────────────────────────────────────────────────────────────────

/**
 * 页面头部：标题 + 返回 + 累计总时长。
 *
 * 头部不依赖成功数据：[lifetimeTotalMs] 为 null（加载中 / 读取失败）时总时长显示「—」，
 * 但标题与返回按钮照常渲染（R-49）。
 */
@Composable
private fun FootprintHeader(lifetimeTotalMs: Long?, onBack: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface)
            .padding(start = 4.dp, end = 16.dp, top = 4.dp, bottom = 8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "返回",
                    tint = MaterialTheme.colorScheme.onSurface,
                )
            }
            Text(
                text = "听歌足迹",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = "总时长",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 12.dp),
        )
        Text(
            text = lifetimeTotalMs?.let { formatHoursMinutes(it) } ?: "—",
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.ExtraBold,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(start = 12.dp),
        )
    }
}

@Composable
private fun FootprintTabs(selected: Int, onSelect: (Int) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        TAB_LABELS.forEachIndexed { index, label ->
            val sel = index == selected
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(999.dp))
                    .background(
                        if (sel) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.surfaceVariant,
                    )
                    .clickable { onSelect(index) }
                    .padding(vertical = 9.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = if (sel) MaterialTheme.colorScheme.onPrimary
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

// ─────────────────────────────────────────────────────────────────
// 周类目：柱状图（左右切换周）
// ─────────────────────────────────────────────────────────────────

@Composable
private fun WeekSection(
    monday: LocalDate?,
    dailyMap: Map<LocalDate, Long>,
    today: LocalDate,
    index: Int,
    count: Int,
    onPrev: () -> Unit,
    onNext: () -> Unit,
) {
    val days = remember(monday) {
        monday?.let { start -> (0L..6L).map { start.plusDays(it) } }.orEmpty()
    }
    val durations = remember(days, dailyMap) { days.map { dailyMap[it] ?: 0L } }
    val weekTotal = durations.sum()

    FootprintCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onPrev, enabled = index > 0) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                    contentDescription = "上一周",
                    tint = if (index > 0) MaterialTheme.colorScheme.onSurface
                    else MaterialTheme.colorScheme.outlineVariant,
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = if (monday == null) "—" else weekTitle(monday, today),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = "合计 ${formatHoursMinutes(weekTotal)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            IconButton(onClick = onNext, enabled = index < count - 1) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = "下一周",
                    tint = if (index < count - 1) MaterialTheme.colorScheme.onSurface
                    else MaterialTheme.colorScheme.outlineVariant,
                )
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        if (days.isEmpty()) {
            EmptyHint("本周没有记录")
        } else {
            WeekBar(days = days, durations = durations, today = today)
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "柱体数值单位：分钟 · 无听歌记录的日期留空",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun WeekBar(days: List<LocalDate>, durations: List<Long>, today: LocalDate) {
    val maxMs = (durations.maxOrNull() ?: 0L).coerceAtLeast(1L)
    Row(
        modifier = Modifier.fillMaxWidth().height(150.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        days.forEachIndexed { i, day ->
            val durationMs = durations[i]
            Column(
                modifier = Modifier.weight(1f),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = (durationMs / 60_000).toString(),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(modifier = Modifier.height(5.dp))
                val fraction = (durationMs.toFloat() / maxMs).coerceIn(0f, 1f)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 5.dp)
                        .height((104 * fraction).dp)
                        .clip(
                            RoundedCornerShape(
                                topStart = 6.dp, topEnd = 6.dp, bottomStart = 2.dp, bottomEnd = 2.dp,
                            ),
                        )
                        .background(
                            if (day == today) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.surfaceVariant,
                        ),
                )
                Spacer(modifier = Modifier.height(5.dp))
                Text(
                    text = WEEK_LABELS[i],
                    style = MaterialTheme.typography.labelMedium,
                    color = if (day == today) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                    fontWeight = if (day == today) FontWeight.Bold else FontWeight.Normal,
                )
            }
        }
    }
}

// ─────────────────────────────────────────────────────────────────
// 月类目：日历热力图（左右切换月）
// ─────────────────────────────────────────────────────────────────

@Composable
private fun MonthSection(
    year: Int,
    month: Int,
    dailyMap: Map<LocalDate, Long>,
    today: LocalDate,
    maxMonth: Int,
    goalMinutes: Int,
    onPrev: () -> Unit,
    onNext: () -> Unit,
) {
    val firstDay = LocalDate.of(year, month, 1)
    val daysInMonth = firstDay.lengthOfMonth()
    val monthTotal = remember(year, month, dailyMap) {
        (1..daysInMonth).sumOf { dailyMap[LocalDate.of(year, month, it)] ?: 0L }
    }

    FootprintCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onPrev, enabled = month > 1) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                    contentDescription = "上一月",
                    tint = if (month > 1) MaterialTheme.colorScheme.onSurface
                    else MaterialTheme.colorScheme.outlineVariant,
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = "${year}年${month}月",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = "合计 ${formatHoursMinutes(monthTotal)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            IconButton(onClick = onNext, enabled = month < maxMonth) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = "下一月",
                    tint = if (month < maxMonth) MaterialTheme.colorScheme.onSurface
                    else MaterialTheme.colorScheme.outlineVariant,
                )
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        MonthHeatmap(
            year = year,
            month = month,
            dailyMap = dailyMap,
            today = today,
            goalMs = goalMinutes * 60_000L,
        )

        MonthHeatLegend(goalMinutes = goalMinutes)
    }
}

@Composable
private fun MonthHeatmap(
    year: Int,
    month: Int,
    dailyMap: Map<LocalDate, Long>,
    today: LocalDate,
    goalMs: Long,
) {
    val firstDay = LocalDate.of(year, month, 1)
    val daysInMonth = firstDay.lengthOfMonth()
    val leadingBlanks = firstDay.dayOfWeek.value - 1
    val totalCells = leadingBlanks + daysInMonth
    val rows = (totalCells + 6) / 7

    Row(modifier = Modifier.fillMaxWidth()) {
        WEEK_LABELS.forEach { label ->
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.weight(1f),
            )
        }
    }
    Spacer(modifier = Modifier.height(6.dp))
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        for (r in 0 until rows) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (c in 0 until 7) {
                    val cellIndex = r * 7 + c
                    val dayNumber = cellIndex - leadingBlanks + 1
                    if (dayNumber in 1..daysInMonth) {
                        val date = LocalDate.of(year, month, dayNumber)
                        val ms = dailyMap[date] ?: 0L
                        val background = heatColor(ms, goalMs)
                        val strong = ms > 0 && ms >= goalMs * 0.62f
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .aspectRatio(1f)
                                .clip(RoundedCornerShape(7.dp))
                                .background(background)
                                .then(
                                    if (date == today) {
                                        Modifier.border(
                                            width = 1.5.dp,
                                            color = MaterialTheme.colorScheme.primary,
                                            shape = RoundedCornerShape(7.dp),
                                        )
                                    } else {
                                        Modifier
                                    },
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = dayNumber.toString(),
                                style = MaterialTheme.typography.labelSmall,
                                color = if (strong) MaterialTheme.colorScheme.onPrimary
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    } else {
                        Box(modifier = Modifier.weight(1f).aspectRatio(1f))
                    }
                }
            }
        }
    }
}

@Composable
private fun heatColor(durationMs: Long, goalMs: Long): Color {
    val primary = MaterialTheme.colorScheme.primary
    val variant = MaterialTheme.colorScheme.surfaceVariant
    return when {
        durationMs <= 0L -> variant
        durationMs <= goalMs * 0.25f -> primary.copy(alpha = 0.18f)
        durationMs <= goalMs * 0.5f -> primary.copy(alpha = 0.38f)
        durationMs <= goalMs * 0.75f -> primary.copy(alpha = 0.62f)
        else -> primary.copy(alpha = 0.88f)
    }
}

/**
 * 月热力图的染色图例与分档说明。
 *
 * 有听歌记录的日期按「当日时长 ÷ 每日目标」的相对比例分 4 档（浅→深），
 * 无记录为灰色；今天那一格额外描边高亮。目标低于 60 分钟或无目标时按 60 分钟。
 */
@Composable
private fun MonthHeatLegend(goalMinutes: Int) {
    val primary = MaterialTheme.colorScheme.primary
    val steps = listOf(
        MaterialTheme.colorScheme.surfaceVariant,
        primary.copy(alpha = 0.18f),
        primary.copy(alpha = 0.38f),
        primary.copy(alpha = 0.62f),
        primary.copy(alpha = 0.88f),
    )
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Text(
            text = "少",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        steps.forEach { color ->
            Box(
                modifier = Modifier
                    .size(13.dp)
                    .clip(RoundedCornerShape(3.dp))
                    .background(color),
            )
        }
        Text(
            text = "多",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    Text(
        text = "每格按当日听歌时长相对设置的每日听歌时长目标与60分钟取较大值（当前${goalMinutes} 分钟）分 4 档染色（浅→深），今天描边高亮。",
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 6.dp),
    )
}

// ─────────────────────────────────────────────────────────────────
// 年类目：年度卡片
// ─────────────────────────────────────────────────────────────────

@Composable
private fun YearCard(stat: YearListeningStat) {
    FootprintCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "${stat.year} 年",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = formatHoursMinutes(stat.totalDurationMs),
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.ExtraBold,
                    color = MaterialTheme.colorScheme.primary,
                )
                Text(
                    text = "有效播放 ${stat.effectivePlayCount} 次",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                text = if (stat.frozen) "已归档" else "进行中",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = if (stat.frozen) MaterialTheme.colorScheme.onSurfaceVariant
                else MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            )
        }
    }
}

// ─────────────────────────────────────────────────────────────────
// 通用
// ─────────────────────────────────────────────────────────────────

@Composable
private fun FootprintCard(content: @Composable () -> Unit) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
        ),
        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
    ) {
        Column(modifier = Modifier.padding(16.dp)) { content() }
    }
}

@Composable
private fun EmptyHint(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp),
        textAlign = TextAlign.Center,
    )
}

/** 该年从年初所在周一 → 今天所在周一，逐周（周一为起点）。 */
private fun mondaysOfYear(year: Int, today: LocalDate): List<LocalDate> {
    val lastMonday = weekStartOf(today)
    var cursor = weekStartOf(LocalDate.of(year, 1, 1))
    val result = mutableListOf<LocalDate>()
    while (!cursor.isAfter(lastMonday)) {
        result.add(cursor)
        cursor = cursor.plusWeeks(1)
    }
    return result
}

private fun weekTitle(monday: LocalDate, today: LocalDate): String {
    val sunday = monday.plusDays(6)
    val containsToday = !today.isBefore(monday) && !today.isAfter(sunday)
    val range = "${monday.monthValue}月${monday.dayOfMonth}日 - ${sunday.monthValue}月${sunday.dayOfMonth}日"
    return if (containsToday) "本周 · $range" else range
}
