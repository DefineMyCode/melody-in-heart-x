package cn.com.dcsgo.mihx.data.local.entity

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * 听歌足迹 · 全局累计总时长（单行单调计数器）。
 *
 * 只增不减：删歌清理 play_stats / playback_events 时也不会回退这里的累计值，
 * 用于「听歌足迹」页顶部的总听歌时长展示。
 *
 * 首次上线时用近 12 个月的 playback_events 求和作为初值（更早历史已被
 * 12 个月保留策略清除，无法回溯），此后每次播放结算增量累加。
 *
 * 固定只有 id = [SINGLETON_ID] 一行。
 */
@Entity(tableName = "listening_lifetime")
data class ListeningLifetimeEntity(
    @PrimaryKey val id: Int = SINGLETON_ID,
    val totalDurationMs: Long,
) {
    companion object {
        const val SINGLETON_ID = 1
    }
}
