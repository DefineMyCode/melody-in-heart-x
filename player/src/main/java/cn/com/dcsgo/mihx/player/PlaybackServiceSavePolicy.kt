package cn.com.dcsgo.mihx.player

import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

internal enum class PlaybackSnapshotSaveMode(
    val finalizePlaylistSource: Boolean,
    val awaitFlush: Boolean,
) {
    TASK_REMOVED(finalizePlaylistSource = false, awaitFlush = false),
    DESTROY(finalizePlaylistSource = true, awaitFlush = true),
}

internal const val FINAL_SNAPSHOT_FLUSH_TIMEOUT_MS = 2_000L

/** 只在服务销毁路径调用：给最终快照一次有界落盘机会，超时后仍继续释放服务资源。 */
internal fun awaitFinalSnapshotFlush(
    job: Job?,
    timeoutMs: Long = FINAL_SNAPSHOT_FLUSH_TIMEOUT_MS,
): Boolean {
    if (job == null) return true
    return runBlocking {
        withTimeoutOrNull(timeoutMs) {
            job.join()
        } != null
    }
}
