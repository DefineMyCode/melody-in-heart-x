package cn.com.dcsgo.mihx.feature.player

import android.os.SystemClock
import cn.com.dcsgo.mihx.core.common.CoroutineDispatchers
import cn.com.dcsgo.mihx.core.model.PlayQueue
import cn.com.dcsgo.mihx.core.model.Song
import cn.com.dcsgo.mihx.domain.playback.PlaybackRestoreCoordinator
import cn.com.dcsgo.mihx.domain.playback.PlaybackRestoreResult
import cn.com.dcsgo.mihx.domain.playback.PlaybackStateStorageFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.consumeEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class PlayerPersistenceGraph(
    playbackStateStorageFactory: PlaybackStateStorageFactory,
    private val scope: CoroutineScope,
    private val dispatchers: CoroutineDispatchers,
    private val state: () -> PlayerUiState,
    private val updateState: ((PlayerUiState) -> PlayerUiState) -> Unit,
    private val syncPlaybackState: () -> Unit,
    private val currentPlaybackPositionMs: () -> Long,
    private val prepareControllerQueue: (PlayQueue, Int, Long) -> Boolean,
    /** 是否存在正在播放的 live session: 若是，restorePlaybackState 不覆盖 live player */
    private val hasLiveSession: () -> Boolean,
    private val log: (String) -> Unit,
    /** 恢复可播判定（默认按 uri 非空）；测试可注入不依赖 android.net.Uri 的判据 */
    private val isPlayable: (Song) -> Boolean = { it.uri != null },
    private val writeGuard: PlayerPersistenceWriteGuard = PlayerPersistenceWriteGuard.shared,
    private val writerGeneration: Long = writeGuard.activate(),
) {
    /**
     * 持久化写入队列：**单消费者 + 无界通道**，保证写操作严格 FIFO。
     *
     * 评审 2026-10-27 · N-1：原先「清空快照」是同步阻塞调用、「写快照」是
     * `scope.launch(dispatchers.io)` 异步调用，两者混用时序靠「同步那个先跑完」
     * 保证。全异步化后若都挂到多线程的 `Dispatchers.IO` 上，**顺序不再保证**——
     * 可能出现「快照刚写完又被清掉」，队列与进度丢失。
     *
     * 用「通道 + 单消费者」而不是 `limitedParallelism(1)`：前者与调度器无关
     * （`Dispatchers.Unconfined` 不支持 `limitedParallelism`），且天然 FIFO。
     *
     * 该消费者**不挂在 ViewModel 生命周期上**：`onCleared` 时排队的最后一次写入
     * 仍能落盘（原同步实现靠阻塞主线程来保证写入完成，现改为「队列保活直到写完」）。
     */
    private val persistCommands = Channel<suspend () -> Unit>(Channel.UNLIMITED)
    private val persistScope = CoroutineScope(SupervisorJob() + dispatchers.io)

    /**
     * 持久化写入消费者协程。
     *
     * [release] 关闭 [persistCommands] 后，本协程经 [consumeEach] 排空已入队命令、
     * 正常退出；[release] 通过 [Job.join] 等待排空完成后再取消 [persistScope]。
     */
    private val persistConsumer: Job = persistScope.launch {
        persistCommands.consumeEach { command ->
            try {
                command()
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                // 单条写失败不应终止消费者，否则后续所有写入永久排队不执行
                log("persist command failed: ${t.message}")
            }
        }
    }

    /**
     * 把一次持久化写入排入 FIFO 队列（不阻塞调用线程）。
     *
     * 评审 2026-12-21 · R-26：命令**真正执行前**在写者锁内校验代际——
     * 旧 Runtime 排队未落盘的写（切歌/暂停/退出时的最后一次保存）不得覆盖
     * 新 Runtime 已经写入的状态。校验放在执行侧而非入队侧，是因为入队时
     * 新 Runtime 可能尚未创建（那时旧写还是有效的）。
     */
    private fun enqueuePersist(command: suspend () -> Unit) {
        persistCommands.trySend {
            writeGuard.runIfCurrent(writerGeneration) { command() }
        }
    }

    private val playbackStateStore by lazy {
        playbackStateStorageFactory.create()
    }
    private val playbackRestoreCoordinator: PlaybackRestoreCoordinator by lazy {
        PlaybackRestoreCoordinator(playbackStateStore::restore, isPlayable)
    }
    private val persistenceFacade: PlayerPersistenceFacade by lazy {
        PlayerPersistenceFacade(
            state = state,
            updateState = updateState,
            playbackStateStore = playbackStateStore,
            playbackRestoreCoordinator = playbackRestoreCoordinator,
            currentPlaybackPositionMs = currentPlaybackPositionMs,
            prepareControllerQueue = prepareControllerQueue,
            launchIo = { task -> enqueuePersist(task) },
            log = log,
        )
    }
    private val playbackStateAutosaver = PlayerPlaybackStateAutosaver(
        currentTimeMs = { SystemClock.elapsedRealtime() },
        syncPlaybackState = syncPlaybackState,
        savePlaybackState = { positionMs -> savePlaybackStateAsync(positionMs) },
    )

    /**
     * controller 连接尝试是否已成功结束（MediaController 可用，状态可查询）。
     *
     * 评审 M-6：由 [onControllerReady]（可能来自 Media3 binder 线程）写入，由
     * [maybeApplyRestore]（Main 线程）读取，跨线程可见性由 [Volatile] 保证。
     */
    @Volatile
    private var controllerReady = false

    /**
     * IO 线程读出的快照恢复结果，等待 [controllerReady] 后统一决策应用。
     *
     * 评审 M-6：由 [restorePlaybackState] 在 Main 线程写入，由 [maybeApplyRestore]
     * （可能来自 binder 线程的 [onControllerReady] 路径）读取。
     */
    @Volatile
    private var pendingRestore: PendingPlaybackRestore? = null

    private val queueSessionLock = Any()

    @Volatile
    private var queueSessionGeneration = 0L

    private data class PendingPlaybackRestore(
        val result: PlaybackRestoreResult,
        val generation: Long,
    )

    /** 用户队列操作先于状态修改调用，使尚未应用的恢复快照立即失效。 */
    fun onQueueSessionChanged() {
        synchronized(queueSessionLock) {
            queueSessionGeneration++
        }
    }

    fun savePlaybackStateAsync(positionMs: Long = currentPlaybackPositionMs()) {
        persistenceFacade.savePlaybackStateAsync(positionMs)
    }

    /** 排队写入快照（不阻塞调用线程）。 */
    fun savePlaybackState(positionMs: Long = currentPlaybackPositionMs()) {
        persistenceFacade.savePlaybackStateAsync(positionMs)
    }

    /** 排队清空快照（不阻塞调用线程）。与写入同一条 FIFO 队列，顺序得到保证。 */
    fun clearPlaybackState() {
        enqueuePersist { persistenceFacade.clearPlaybackState() }
    }

    /**
     * 释放持久化图：关闭写入队列、排空已入队命令后取消 [persistScope]。
     *
     * 评审 M-5：原实现 [persistScope] 的消费者协程永远挂起在 channel 上、从不取消，
     * ViewModel 每次重建都会泄漏一个 scope（SupervisorJob + 调度器资源）。
     * 此处先关闭通道让消费者排空退出，再通过 [Job.join] 等待排空完成、取消 scope，
     * 避免 cancel 中断正在落盘的写操作。
     */
    fun release() {
        // 关闭通道：consumeEach 排空已入队命令后正常返回
        persistCommands.close()
        // 等待消费者排空完成，再取消 scope——避免 cancel 中断正在落盘的写操作
        persistScope.launch {
            persistConsumer.join()
            persistScope.cancel()
        }
    }

    /**
     * MediaController 连接成功后由外层回调（此时已同步过一次 controller snapshot）。
     *
     * restore 的最终决策必须等 controller 状态确定之后再做：在此之前判断
     * 「是否存在 live 会话」只能靠猜（position > 0 / queueInfo 为 null 的竞态），
     * 猜错就会拿 DataStore 快照去覆盖服务端正在播放的会话。
     */
    fun onControllerReady() {
        controllerReady = true
        maybeApplyRestore()
    }

    fun restorePlaybackState() {
        val restoreGeneration = synchronized(queueSessionLock) { queueSessionGeneration }
        // DataStore 读取/解码（内部 runBlocking）放 IO，启动路径不被阻塞。
        // 读取与 controller 连接并行：谁先完成都等另一方，再在 maybeApplyRestore 里
        // 依据 controller 真实状态做「完整恢复 or 仅恢复 UI 队列」的决策，消除竞态。
        scope.launch(dispatchers.io) {
            // 兜底：协调器/解码任何未预期的异常都不该静默吞掉恢复，留日志可查（2026-10-06）。
            val result = runCatching { persistenceFacade.restorePlaybackState() }
                .onFailure { e -> log("restore read FAILED: ${e.message}") }
                .getOrNull()
            if (result != null) {
                withContext(dispatchers.main) {
                    pendingRestore = PendingPlaybackRestore(result, restoreGeneration)
                    maybeApplyRestore()
                }
            }
        }
    }

    private fun maybeApplyRestore() {
        if (!controllerReady) return
        if (pendingRestore == null) return

        synchronized(queueSessionLock) {
            val pending = pendingRestore ?: return
            if (pending.generation != queueSessionGeneration) {
                pendingRestore = null
                log("restorePlaybackState skipped: queue session changed")
                return
            }
            pendingRestore = null
            val result = pending.result

            // controller 已连接，queueInfo 反映真实媒体项：非空即 live session。
            // live session：快照只回填 UI 队列影子，真实播放状态由 controller snapshot 同步。
            // 无 live session（冷启动/服务端空）：快照完整恢复（UI + 灌 controller，不自动播放）。
            val live = hasLiveSession()
            log(
                "restorePlaybackState decision: liveSession=$live, snapshot=${result.queue.songs.size} songs, " +
                    "index=${result.queue.currentIndex}, mode=${result.queue.playMode.name}" +
                    if (live) " -> UI queue only" else " -> full restore"
            )
            persistenceFacade.applyRestoreResult(result, restoreController = !live)
        }
    }

    fun onPlaybackPosition(positionMs: Long) {
        playbackStateAutosaver.onPlaybackPosition(positionMs)
    }
}
