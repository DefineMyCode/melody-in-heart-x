package cn.com.dcsgo.mihx.domain.repository

/**
 * 听歌足迹 · 年度统计（供年类目卡片展示）。
 *
 * @param year               年份
 * @param totalDurationMs    该统计年度累计听歌时长（毫秒）
 * @param effectivePlayCount 该统计年度有效播放总次数
 * @param frozen             是否已结算冻结（已过当年 12/20 23:00）
 */
data class YearListeningStat(
    val year: Int,
    val totalDurationMs: Long,
    val effectivePlayCount: Int,
    val frozen: Boolean,
)

/**
 * 听歌足迹页的一次数据快照。
 *
 * @param lifetimeTotalMs 全局累计总时长（单调，只增不减）
 * @param yearDaily       指定年份逐日听歌时长（稀疏，只含有记录的天）
 * @param yearStats       全部年度统计，按年份升序
 */
data class ListeningFootprint(
    val lifetimeTotalMs: Long,
    val yearDaily: List<DayDuration>,
    val yearStats: List<YearListeningStat>,
)

/**
 * 听歌足迹仓库接口（域层）。
 *
 * 数据来源说明：
 * - 周 / 月逐日时长从 `playback_events` 明细实时聚合（明细仅保留 12 个月，够覆盖本年）；
 * - 年卡片从独立的年度统计表读取，跨多年持久化；
 * - 全局累计总时长为单行单调计数器。
 *
 * 每次 [loadFootprint] 会先做「首次回填 + 到期年度结算补齐」，再返回数据。
 */
interface ListeningFootprintRepository {
    /**
     * 加载听歌足迹快照（含首次回填与到期年度结算补齐）。
     *
     * @param currentYear 需要逐日明细的年份（通常为当前年）
     */
    suspend fun loadFootprint(currentYear: Int): ListeningFootprint

    /**
     * 仅执行「首次回填 + 到期年度结算补齐」，不返回数据。
     *
     * 供播放会话结算、打开播放统计页等时机调用，确保跨年 / 12-20 后即便用户
     * 没有打开听歌足迹页，也能在明细被 12 个月保留策略清理前把当年冻结入年表。
     */
    suspend fun ensureUpToDate()
}
