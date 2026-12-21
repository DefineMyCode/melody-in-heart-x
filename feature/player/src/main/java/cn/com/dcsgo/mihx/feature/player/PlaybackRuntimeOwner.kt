package cn.com.dcsgo.mihx.feature.player

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val SERVICE_START_CLEANUP_DELAY_MS = 15_000L

/**
 * 播放运行时的应用级所有权状态机。
 *
 * ViewModel 只持有客户端租约；Service 存活时强制保留。最后一个客户端离开且 Service
 * 尚未创建时延迟释放，既覆盖旋转/重建竞态，也避免 startService 失败后永久持有资源。
 */
internal class PlaybackRuntimeOwner<T : Any>(
    private val dispatcher: CoroutineDispatcher,
    private val createRuntime: (CoroutineScope) -> T,
    private val startRuntime: (T, requestServiceStart: Boolean) -> Unit,
    private val releaseRuntime: (T) -> Unit,
    private val cleanupDelayMs: Long = SERVICE_START_CLEANUP_DELAY_MS,
    private val cleanupScheduler: ((() -> Unit) -> Job)? = null,
) {
    private data class ActiveRuntime<T : Any>(
        val instance: T,
        val scope: CoroutineScope,
        val generation: Long,
    )

    private val lock = Any()
    private val cleanupScope = CoroutineScope(SupervisorJob() + dispatcher)
    private var activeRuntime: ActiveRuntime<T>? = null
    private var clientCount = 0
    private var serviceAttached = false
    private var cleanupJob: Job? = null
    private var nextGeneration = 0L

    fun acquireClient(): T = synchronized(lock) {
        cancelCleanupLocked()
        clientCount += 1
        getOrCreateLocked(requestServiceStart = true).instance
    }

    fun releaseClient(clientRuntime: T) {
        synchronized(lock) {
            val active = activeRuntime ?: return
            // 旧 ViewModel 不得清理 Service 销毁后由新 ViewModel 创建的运行时。
            if (active.instance !== clientRuntime) return
            if (clientCount > 0) clientCount -= 1
            if (serviceAttached || clientCount > 0 || cleanupJob != null) return

            val generation = active.generation
            cleanupJob = cleanupScheduler?.invoke { releaseUnused(generation) }
                ?: cleanupScope.launch {
                    delay(cleanupDelayMs)
                    releaseUnused(generation)
                }
        }
    }

    fun attachService() {
        synchronized(lock) {
            cancelCleanupLocked()
            serviceAttached = true
            // Service 已经处于创建流程，不能再次请求 startService。
            getOrCreateLocked(requestServiceStart = false)
        }
    }

    fun detachService() {
        val active = synchronized(lock) {
            serviceAttached = false
            clientCount = 0
            cancelCleanupLocked()
            detachLocked()
        } ?: return
        release(active)
    }

    private fun getOrCreateLocked(requestServiceStart: Boolean): ActiveRuntime<T> {
        activeRuntime?.let { return it }

        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val instance = try {
            createRuntime(scope)
        } catch (error: Throwable) {
            scope.cancel()
            throw error
        }
        val active = ActiveRuntime(
            instance = instance,
            scope = scope,
            generation = ++nextGeneration,
        )
        // 启动前发布引用；即使启动回调同步进入 Service，也不会重复创建或启动。
        activeRuntime = active
        try {
            startRuntime(instance, requestServiceStart)
        } catch (error: Throwable) {
            activeRuntime = null
            try {
                releaseRuntime(instance)
            } catch (releaseError: Throwable) {
                error.addSuppressed(releaseError)
            }
            scope.cancel()
            throw error
        }
        return active
    }

    private fun releaseUnused(generation: Long) {
        val active = synchronized(lock) {
            val current = activeRuntime ?: return
            if (current.generation != generation || serviceAttached || clientCount > 0) return
            cleanupJob = null
            detachLocked()
        } ?: return
        release(active)
    }

    private fun detachLocked(): ActiveRuntime<T>? {
        val active = activeRuntime ?: return null
        activeRuntime = null
        cleanupJob = null
        return active
    }

    private fun cancelCleanupLocked() {
        cleanupJob?.cancel()
        cleanupJob = null
    }

    private fun release(active: ActiveRuntime<T>) {
        try {
            releaseRuntime(active.instance)
        } finally {
            active.scope.cancel()
        }
    }
}
