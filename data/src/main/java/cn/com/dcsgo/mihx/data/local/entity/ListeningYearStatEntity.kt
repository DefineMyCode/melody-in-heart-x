package cn.com.dcsgo.mihx.data.local.entity

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * 听歌足迹 · 年度统计（每年一行）。
 *
 * 由 [cn.com.dcsgo.mihx.data.repository.ListeningFootprintRepository] 维护：
 * - 首次上线时用近 12 个月的 playback_events 回填当年；
 * - 每年 12 月 20 日 23:00 之后，访问统计页时补结算并写 [frozenAtMs]（冻结），
 *   此后到年末的新增不再刷新该行。
 *
 * playback_events 明细仅保留 12 个月，跨多年的年度数据无法再从明细聚合，
 * 故单独落这张表持久化。
 *
 * @property year               年份（如 2026）
 * @property totalDurationMs    该统计年度累计听歌时长（毫秒）
 * @property effectivePlayCount 该统计年度有效播放总次数
 * @property frozenAtMs         冻结时间（epoch 毫秒）；null 表示当年仍在累计、未冻结
 */
@Entity(tableName = "listening_year_stats")
data class ListeningYearStatEntity(
    @PrimaryKey val year: Int,
    val totalDurationMs: Long,
    val effectivePlayCount: Int,
    val frozenAtMs: Long?,
)
