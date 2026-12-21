package cn.com.dcsgo.mihx.feature.player

import cn.com.dcsgo.mihx.domain.model.DeleteSongResult
import cn.com.dcsgo.mihx.domain.model.SongDeletionActions
import cn.com.dcsgo.mihx.domain.model.SongDeletionPlan

class PlayerSongDeletionFacade(
    private val songDeletionCoordinator: SongDeletionActions,
    private val removeSongsFromPlayQueue: (Collection<Int>) -> Unit,
    private val refreshPlaylists: () -> Unit,
) {
    suspend fun deleteSong(songId: Int): DeleteSongResult {
        val plan = songDeletionCoordinator.delete(songId)
        applySongDeletionPlan(plan)
        return plan.result
    }

    /** 文件校验与去重共用单删的队列清理路径，避免只清数据库而留下播放引用。 */
    fun removeDeletedSongs(songIds: Collection<Int>) {
        if (songIds.isEmpty()) return
        removeSongsFromPlayQueue(songIds)
        refreshPlaylists()
    }

    private fun applySongDeletionPlan(plan: SongDeletionPlan) {
        plan.removeFromQueueSongId?.let { songId -> removeSongsFromPlayQueue(listOf(songId)) }
        if (plan.shouldRefreshLibrary) {
            refreshPlaylists()
        }
    }
}
