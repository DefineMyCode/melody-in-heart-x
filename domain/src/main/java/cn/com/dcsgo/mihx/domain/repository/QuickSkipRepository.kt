package cn.com.dcsgo.mihx.domain.repository

import kotlinx.coroutines.flow.Flow

/**
 * 秒切歌曲仓库接口（域层）。
 * M-5（评审 2026-10-15）：全部改为 suspend —— 实现是 Room runBlocking 桥，
 * 同步签名曾迫使 AppNavHost 组合期、UI 点击线程直查数据库。
 */
interface QuickSkipRepository {
    suspend fun getSongIds(): Set<Int>

    /**
     * 秒切列表的**可观察**查询（R-47）。
     *
     * 表内容变化（用户手动增删、播放结算自动增删）都会自动发射，
     * 调用方据此刷新 UI，不必再靠"记得什么时候刷新"的手工时机。
     */
    fun observeSongIds(): Flow<Set<Int>>

    suspend fun add(songId: Int): Boolean
    suspend fun remove(songId: Int): Boolean
    suspend fun contains(songId: Int): Boolean
    suspend fun incrementShortPlayCount(songId: Int): Int
    suspend fun resetShortPlayCount(songId: Int)
}
