package cn.com.dcsgo.mihx.data.repository

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

internal data class AsyncPersistenceStatus(
    val dirty: Boolean,
    val error: String?,
)

/**
 * 保留最新待写快照的异步持久化器。写入失败后 dirty 保持为 true，显式 retry
 * 或后续 submit 会重试最新快照；成功版本检查避免旧写完成误清更新快照的 dirty。
 */
internal class LatestSnapshotPersister<T>(
    private val scope: CoroutineScope,
    private val onError: (T, Exception) -> Unit = { _, _ -> },
    private val write: suspend (T) -> Unit,
) {
    private val monitor = Any()
    private var pending: T? = null
    private var version = 0L
    private var lastError: String? = null

    val status: AsyncPersistenceStatus
        get() = synchronized(monitor) {
            AsyncPersistenceStatus(dirty = pending != null, error = lastError)
        }

    fun submit(snapshot: T) {
        val submissionVersion = synchronized(monitor) {
            pending = snapshot
            version += 1
            version
        }
        scope.launch { persist(snapshot, submissionVersion) }
    }

    fun retry() {
        val snapshot = synchronized(monitor) { pending } ?: return
        submit(snapshot)
    }

    fun pendingSnapshot(): T? = synchronized(monitor) { pending }

    private suspend fun persist(snapshot: T, submissionVersion: Long) {
        try {
            write(snapshot)
            synchronized(monitor) {
                if (version == submissionVersion) {
                    pending = null
                    lastError = null
                }
            }
        } catch (e: CancellationException) {
            synchronized(monitor) {
                lastError = e.message ?: e.javaClass.simpleName
            }
            throw e
        } catch (e: Exception) {
            synchronized(monitor) {
                lastError = e.message ?: e.javaClass.simpleName
            }
            onError(snapshot, e)
        }
    }
}
