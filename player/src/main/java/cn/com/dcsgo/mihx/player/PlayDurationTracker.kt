package cn.com.dcsgo.mihx.player

import cn.com.dcsgo.mihx.core.common.AppLog
import cn.com.dcsgo.mihx.domain.playback.PlaybackDurationMonitor
import cn.com.dcsgo.mihx.domain.repository.PlayStatsRepository
import cn.com.dcsgo.mihx.domain.repository.QuickSkipRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

private const val TAG = "PlayDurationTracker"
private const val UPDATE_INTERVAL_MS = 1000L // 每秒更新一次（仅累计播放时长统计，1s 粒度足够）
private const val SHORT_PLAY_THRESHOLD_MS = 5000L // 短时长阈值：5秒
private const val SHORT_PLAY_COUNT_THRESHOLD = 2 // 短时长播放次数阈值：累计2次
private const val COMPLETION_RATE_THRESHOLD = 0.9
private const val LONG_PLAY_THRESHOLD_MS = 5 * 60 * 1000L // 长歌兜底阈值：5分钟

/**
 * 播放时长跟踪器
 *
 * 负责：
 * - 在独立线程中实时跟踪音乐播放时长
 * - 处理播放状态变化（开始、暂停、停止）
 * - 累计播放时长并持久化
 * - 新播放会话开始时增加原始播放次数
 * - 当播放时长达到歌曲时长的90%或超过5分钟时增加有效播放次数
 * - 如果歌曲在秒切歌曲列表中，有效播放次数加1后自动移除
 * - 自动检测短时长播放，累计超过2次后自动添加到秒切列表
 */
class PlayDurationTracker(
    private val playStatsRepository: PlayStatsRepository,
    private val quickSkipRepository: QuickSkipRepository,
    // 测试可注入的 tick 间隔（生产恒为 UPDATE_INTERVAL_MS，1s 粒度足够）
    private val updateIntervalMs: Long = UPDATE_INTERVAL_MS,
    private val monotonicNowMs: () -> Long = { android.os.SystemClock.elapsedRealtime() },
    private val wallClockNowMs: () -> Long = { System.currentTimeMillis() },
) : PlaybackDurationMonitor {

    // 协程作用域，用于在后台线程中计时。
    // M-5（评审 2026-09-03）：必须用 SupervisorJob —— 普通 Job 下任一次 settle/increment 的
    // Room 异常会取消整个 scope，之后"播放不计次、时长不累计"且无日志，静默死亡。
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // 当前正在播放的歌曲ID
    // M-3（评审）：@Volatile —— startPlayback 在主线程（Media3 监听器）写入，
    // stopPlayback/settlePlayback 在 IO 线程读取/重置，跨线程读写须保证可见性
    @Volatile
    private var currentSongId: Int? = null

    // 当前歌曲的总时长（毫秒）
    // M-3（评审）：同上，跨线程读写须 @Volatile 保护
    @Volatile
    private var currentSongDurationMs: Long = 0L

    // 当前歌曲的累计播放时长（毫秒）
    private val currentPlayDurationMs = AtomicLong(0L)

    // 上次更新时间戳
    private val lastUpdateTimeMs = AtomicLong(0L)

    // 是否正在播放
    private val isPlaying = AtomicBoolean(false)

    // 是否正在拖动进度条
    private val isSeeking = AtomicBoolean(false)

    // 是否正在运行计时任务
    private val isTracking = AtomicBoolean(false)

    // M-3 复审（2026-11-21）：release() 的 scope 取消是异步的（等结算协程跑完再 cancel），
    // 取消落地前若调用方再次 startPlayback，会在尚未取消的 scope 里启动新的计时循环。
    // 用 released 标志锁死生命周期：release 之后不再接受新的播放会话。
    @Volatile
    private var released = false

    // M-1（评审 2026-10-15）修复：持有当前计时循环的 Job，停止/切歌时显式 cancel。
    // 旧实现只翻 isTracking 标志位：旧循环还在 delay() 中休眠时 startPlayback 先 stop
    // （标志位=false）再 start（compareAndSet(false,true) 放行新循环、标志位=true），
    // 旧循环醒来看到 true 继续运行 → 每次切歌泄漏一个永不退出的计时循环，
    // 并对 lastUpdateTimeMs 做非原子读改写、重复累加播放时长。
    private var trackingJob: Job? = null

    // 诊断/测试探针：当前存活（未退出）的计时循环数量。正常恒为 0（停止）或 1（播放中）；
    // 大于 1 即存在计时循环泄漏。见 PlayDurationTrackerTest。
    internal val activeTrackingLoops = AtomicInteger(0)

    /**
     * 开始播放新歌曲
     *
     * @param songId 歌曲ID
     * @param durationMs 歌曲总时长（毫秒）
     * @param initialPlayedMs 会话开始前已播放的时长（毫秒）：杀进程恢复播放时传入恢复点进度，
     *                        被杀前已播的部分计入累计，避免"听完整首却因计时器归零不计数"；
     *                        正常从头播放为 0
     */
    @Synchronized
    override fun startPlayback(songId: Int, durationMs: Long, initialPlayedMs: Long) {
        // release 之后 tracker 生命周期已结束，不再启动新的计时循环
        if (released) return

        // 停止当前播放的歌曲计时
        stopPlayback()

        // 初始化新歌曲的计时：从 0 或恢复点开始
        currentSongId = songId
        currentSongDurationMs = durationMs
        currentPlayDurationMs.set(initialPlayedMs.coerceIn(0L, durationMs.coerceAtLeast(0L)))
        lastUpdateTimeMs.set(monotonicNowMs())
        isPlaying.set(true)

        // 原始播放次数 +1 移到 IO 协程，避免在主线程（Media3 监听器）上阻塞。
        launchTracked("incrementRawPlayCount") { playStatsRepository.incrementRawPlayCount(songId) }

        // 开始计时
        startTracking()

        AppLog.debug(TAG, "开始播放歌曲: id=$songId, 总时长=${durationMs}ms, 开始计时")
    }

    @Synchronized
    override fun updateDuration(songId: Int, durationMs: Long) {
        if (durationMs <= 0L || currentSongId != songId) return
        currentSongDurationMs = durationMs
        AppLog.debug(TAG, "更新当前歌曲总时长: id=$songId, duration=${durationMs}ms")
    }

    /**
     * 暂停播放
     */
    @Synchronized
    override fun pausePlayback() {
        accumulateUntil(monotonicNowMs())
        isPlaying.set(false)
        AppLog.debug(TAG, "暂停播放，当前累计时长=${currentPlayDurationMs.get()}ms")
    }

    /**
     * 恢复播放
     */
    @Synchronized
    override fun resumePlayback() {
        lastUpdateTimeMs.set(monotonicNowMs())
        isPlaying.set(true)
        AppLog.debug(TAG, "恢复播放")
    }

    /**
     * 停止播放
     */
    @Synchronized
    override fun stopPlayback() {
        accumulateUntil(monotonicNowMs())
        isPlaying.set(false)
        isTracking.set(false)

        // M-1：取消计时循环本身。只翻标志位不够——旧循环可能正在 delay() 中，
        // 若随后 startPlayback 又把标志位拉回 true，旧循环将永不退出（协程泄漏）。
        trackingJob?.cancel()
        trackingJob = null

        // 捕获待结算数据并同步重置状态，结算整体搬到 IO 协程，避免在主线程阻塞 Room 事务。
        val songId = currentSongId
        val totalDuration = currentPlayDurationMs.get()
        val songDurationMs = currentSongDurationMs

        // 重置状态
        currentSongId = null
        currentSongDurationMs = 0L
        currentPlayDurationMs.set(0L)
        lastUpdateTimeMs.set(0L)
        isSeeking.set(false)

        if (songId != null) {
            launchTracked("settlePlayback") { settlePlayback(songId, songDurationMs, totalDuration) }
        }

        AppLog.debug(TAG, "停止播放")
    }

    /**
     * 在 [scope]（Dispatchers.IO）中结算单曲播放统计：有效/原始播放次数、秒切列表维护、播放会话记录。
     * 全部为 Room 写操作，故放在后台执行，主线程不再被阻塞。
     */
    private suspend fun settlePlayback(songId: Int, songDurationMs: Long, totalDuration: Long) {
        var isEffective = false

        // 检查是否达到播放次数计数条件：完播率达标或长歌播放超过5分钟
        if (songDurationMs > 0) {
            val completionThreshold = (songDurationMs * COMPLETION_RATE_THRESHOLD).toLong()
            val isCompletionReached = totalDuration >= completionThreshold
            val isLongPlayReached = totalDuration >= LONG_PLAY_THRESHOLD_MS
            isEffective = isCompletionReached || isLongPlayReached
            if (isEffective) {
                playStatsRepository.increment(songId)

                // 如果歌曲在秒切歌曲列表中，播放次数加1后自动移除
                if (quickSkipRepository.contains(songId)) {
                    quickSkipRepository.remove(songId)
                    AppLog.debug(TAG, "秒切歌曲播放计数达标，已移除: song=$songId")
                }

                // 重置短时长播放计数（因为正常播放完了）
                quickSkipRepository.resetShortPlayCount(songId)

                AppLog.debug(
                    TAG,
                    "播放计数 +1: song=$songId, 播放时长=${totalDuration}ms, " +
                        "90%阈值=${completionThreshold}ms, 5分钟阈值=${LONG_PLAY_THRESHOLD_MS}ms"
                )
            } else {
                // 如果播放时长小于5秒，增加短时长播放计数
                if (totalDuration < SHORT_PLAY_THRESHOLD_MS && !quickSkipRepository.contains(songId)) {
                    val shortPlayCount = quickSkipRepository.incrementShortPlayCount(songId)
                    AppLog.debug(TAG, "短时长播放检测: song=$songId, 播放时长=${totalDuration}ms, 短时长次数=$shortPlayCount")

                    // 如果短时长播放次数累计超过2次，自动添加到秒切列表
                    if (shortPlayCount >= SHORT_PLAY_COUNT_THRESHOLD) {
                        quickSkipRepository.add(songId)
                        AppLog.debug(TAG, "短时长播放次数超标，自动添加到秒切列表: song=$songId")
                    }
                }

                AppLog.debug(
                    TAG,
                    "播放时长未达到阈值: song=$songId, 播放时长=${totalDuration}ms, " +
                        "90%阈值=${completionThreshold}ms, 5分钟阈值=${LONG_PLAY_THRESHOLD_MS}ms"
                )
            }
        }

        // 记录本次播放会话（供今日/本周/本月统计聚合）
        if (totalDuration > 0L) {
            val startedAtMs = wallClockNowMs() - totalDuration
            playStatsRepository.recordPlaybackSession(
                songId = songId,
                startedAtMs = startedAtMs,
                durationMs = totalDuration,
                isEffectivePlay = isEffective,
            )
        }
    }

    /** 与所有播放状态边界共用对象锁，保证“检查状态、累计、推进基准”整体原子。 */
    @Synchronized
    private fun accumulateUntil(nowMs: Long) {
        if (!isPlaying.get() || isSeeking.get()) return
        val elapsedMs = nowMs - lastUpdateTimeMs.get()
        if (elapsedMs > 0L) {
            currentPlayDurationMs.addAndGet(elapsedMs)
            lastUpdateTimeMs.set(nowMs)
        }
    }

    /**
     * 计时任务：while 循环中定时累计播放时长，配合 [isTracking] 停止。
     */
    private fun startTracking() {
        if (isTracking.compareAndSet(false, true)) {
            trackingJob = launchTracked("trackingLoop") {
                activeTrackingLoops.incrementAndGet()
                try {
                    while (isTracking.get()) {
                        accumulateUntil(monotonicNowMs())
                        delay(updateIntervalMs)
                    }
                } finally {
                    activeTrackingLoops.decrementAndGet()
                }
            }
        }
    }

    /**
     * M-5（评审 2026-09-03）：统一的后台执行入口 —— SupervisorJob 防止单次异常取消整个 scope，
     * try/catch 保证 Room/IO 异常有日志、不再静默吞掉（取消异常必须原样上抛）。
     * 返回 Job（M-1：计时循环用它做显式取消）。
     */
    private fun launchTracked(what: String, block: suspend () -> Unit): Job = scope.launch {
        try {
            block()
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            AppLog.error(TAG, "$what failed: ${t.message}", t)
        }
    }

    /**
     * 获取当前歌曲的累计播放时长
     */
    fun getCurrentPlayDuration(): Long {
        return currentPlayDurationMs.get()
    }

    override fun currentPlayedMs(): Long = currentPlayDurationMs.get()

    /**
     * 标记开始拖动进度条
     */
    @Synchronized
    override fun startSeeking() {
        accumulateUntil(monotonicNowMs())
        isSeeking.set(true)
        AppLog.debug(TAG, "开始拖动进度条")
    }

    /**
     * 标记结束拖动进度条
     */
    @Synchronized
    override fun endSeeking() {
        isSeeking.set(false)
        // 重置上次更新时间，避免拖动后的时间被计入
        lastUpdateTimeMs.set(monotonicNowMs())
        AppLog.debug(TAG, "结束拖动进度条")
    }

    /**
     * 清理资源
     */
    override fun release() {
        released = true
        stopPlayback()
        // M-3 复审（2026-11-21）：stopPlayback 只是把 settlePlayback 提交到 scope，
        // 立即 scope.cancel() 会把尚未执行的结算一并取消，退出时丢掉最后一段播放统计。
        // 改为等 scope 内已提交的协程（settle/increment）跑完再取消；等待在 IO 线程，
        // 不阻塞调用方，也不影响 trackingJob（stopPlayback 已显式 cancel）。
        val scopeJob = scope.coroutineContext[Job]
        CoroutineScope(Dispatchers.IO).launch {
            scopeJob?.children?.toList()?.forEach { child ->
                try {
                    child.join()
                } catch (_: CancellationException) {
                    // tracking 循环等已被主动取消：无需处理
                }
            }
            scope.cancel()
        }
    }
}
