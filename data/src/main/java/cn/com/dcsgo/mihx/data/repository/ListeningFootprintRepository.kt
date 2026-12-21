package cn.com.dcsgo.mihx.data.repository

import androidx.room.withTransaction
import cn.com.dcsgo.mihx.core.common.AppLog
import cn.com.dcsgo.mihx.data.local.MelodyDatabase
import cn.com.dcsgo.mihx.data.local.dao.MelodyDao
import cn.com.dcsgo.mihx.data.local.entity.ListeningLifetimeEntity
import cn.com.dcsgo.mihx.data.local.entity.ListeningYearStatEntity
import cn.com.dcsgo.mihx.domain.repository.DayDuration
import cn.com.dcsgo.mihx.domain.repository.ListeningFootprint
import cn.com.dcsgo.mihx.domain.repository.YearListeningStat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

private const val TAG = "ListeningFootprintRepo"

/**
 * 听歌足迹仓库实现。
 *
 * 维护两张新表：
 * - `listening_year_stats`：年度统计（每年一行，跨多年持久化）；
 * - `listening_lifetime`：全局累计总时长单行单调计数器。
 *
 * 核心流程见 [ensureInitializedAndSettle]：
 * 1. 首次（lifetime 表为空）用全部 playback_events 求和作为全局累计初值；
 * 2. 对「当前年」与「去年」两个候选年：
 *    - 已过当年 12/20 23:00 且未冻结 → 聚合 [年初, 结算点) 写入并冻结；
 *    - 未到结算点（仅当前年）→ 实时回显 [年初, 现在) 的聚合值（未冻结）。
 *
 * playback_events 明细仅保留 12 个月，故历史年度只能在冻结时聚合一次；
 * 一旦冻结即保留固定值，不再重算，避免明细被清理后把历史年覆盖成 0。
 */
class ListeningFootprintRepository(
    private val melodyDao: MelodyDao,
    private val database: MelodyDatabase? = null,
    /** 当前时间提供器；默认取系统时钟，测试可注入固定时间以验证 12/20 边界。 */
    private val nowProvider: () -> Long = System::currentTimeMillis,
) : cn.com.dcsgo.mihx.domain.repository.ListeningFootprintRepository {

    override suspend fun loadFootprint(currentYear: Int): ListeningFootprint = withContext(Dispatchers.IO) {
        val zone = ZoneId.systemDefault()
        ensureUpToDateInternal()

        val lifetime = melodyDao.listeningLifetime()?.totalDurationMs ?: 0L
        val yearDaily = melodyDao
            .dailyDurationsBetween(startOfYear(currentYear, zone), startOfYear(currentYear + 1, zone))
            .mapNotNull { row ->
                runCatching { DayDuration(LocalDate.parse(row.day), row.totalMs) }.getOrNull()
            }
        val yearStats = melodyDao.listeningYearStats().map {
            YearListeningStat(
                year = it.year,
                totalDurationMs = it.totalDurationMs,
                effectivePlayCount = it.effectivePlayCount,
                frozen = it.frozenAtMs != null,
            )
        }
        ListeningFootprint(
            lifetimeTotalMs = lifetime,
            yearDaily = yearDaily,
            yearStats = yearStats,
        )
    }

    override suspend fun ensureUpToDate() {
        withContext(Dispatchers.IO) {
            ensureUpToDateInternal()
        }
    }

    /** 生产路径以数据库事务保护完整的读改写；无 database 的旧测试/fake 路径保持原行为。 */
    private suspend fun ensureUpToDateInternal() {
        val now = nowProvider()
        val zone = ZoneId.systemDefault()
        if (database == null) {
            ensureInitializedAndSettle(now, zone)
        } else {
            database.withTransaction {
                ensureInitializedAndSettle(now, zone)
            }
        }
    }

    /** 供播放结算在既有事务中调用，避免再次进入公开入口开启嵌套事务。 */
    internal suspend fun ensureUpToDateInTransaction() {
        ensureInitializedAndSettle(nowProvider(), ZoneId.systemDefault())
    }

    /** 首次回填 + 到期年度结算补齐。 */
    private suspend fun ensureInitializedAndSettle(now: Long, zone: ZoneId) {
        val currentYear = Instant.ofEpochMilli(now).atZone(zone).toLocalDate().year

        // 1) 首次初始化：全局累计初值 = 全部 playback_events 时长之和（≈近 12 个月，覆盖今年）。
        if (melodyDao.listeningLifetime() == null) {
            val allSum = melodyDao.totalDurationBetween(0L, Long.MAX_VALUE)
            melodyDao.upsertListeningLifetime(ListeningLifetimeEntity(totalDurationMs = allSum))
            AppLog.info(TAG, "首次初始化听歌足迹：lifetime=${allSum}ms")
        }

        // 2) 结算补齐 / 当年回显：近 12 个月最多涉及「去年 + 今年」两个自然年。
        val candidates = intArrayOf(currentYear - 1, currentYear)
        for (year in candidates) {
            if (year < 1) continue
            val yearStart = startOfYear(year, zone)
            val settlePointMs = settlePointOf(year, zone)
            val existing = melodyDao.listeningYearStat(year)

            if (now >= settlePointMs) {
                // 已过结算点：若该年尚未冻结，则聚合固定区间 [年初, 结算点) 并冻结。
                if (existing?.frozenAtMs != null) continue
                val total = melodyDao.totalDurationBetween(yearStart, settlePointMs)
                val effectiveCount = melodyDao.effectivePlayCountBetween(yearStart, settlePointMs)
                if (existing == null && total == 0L && effectiveCount == 0) continue
                melodyDao.upsertListeningYearStat(
                    ListeningYearStatEntity(
                        year = year,
                        totalDurationMs = total,
                        effectivePlayCount = effectiveCount,
                        frozenAtMs = now,
                    ),
                )
                AppLog.info(TAG, "年度结算冻结：year=$year total=${total}ms effective=$effectiveCount")
            } else {
                // 当前年且未到结算点：实时回显，写入未冻结行。
                val total = melodyDao.totalDurationBetween(yearStart, now)
                val effectiveCount = melodyDao.effectivePlayCountBetween(yearStart, now)
                melodyDao.upsertListeningYearStat(
                    ListeningYearStatEntity(
                        year = year,
                        totalDurationMs = total,
                        effectivePlayCount = effectiveCount,
                        frozenAtMs = null,
                    ),
                )
            }
        }
    }

    /** 当年 1 月 1 日 00:00 的 epoch 毫秒。 */
    private fun startOfYear(year: Int, zone: ZoneId): Long =
        LocalDate.of(year, 1, 1).atStartOfDay(zone).toInstant().toEpochMilli()

    /** 当年 12 月 20 日 23:00 的 epoch 毫秒（年度结算截止点，不含之后）。 */
    private fun settlePointOf(year: Int, zone: ZoneId): Long =
        LocalDateTime.of(year, 12, 20, 23, 0).atZone(zone).toInstant().toEpochMilli()
}
