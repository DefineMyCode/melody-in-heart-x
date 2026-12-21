package cn.com.dcsgo.mihx.feature.player

import cn.com.dcsgo.mihx.domain.model.SongSortMode
import cn.com.dcsgo.mihx.domain.repository.PlayerSettingsRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 定时关闭协调器的窄流交互回归（2026-09-03）：
 * - M-6 后倒计时 tick 只写窄流，uiState.sleepTimerRemainingMs 恒为初值；
 * - 因此 cancel/fire 对窄流的归零必须走显式复位入口 [PlayerSleepTimerCoordinator]
 *   的 resetRemainingMs，而不是依赖 uiState 值对比传播。
 * M-5（2026-10-15）：设置仓库 suspend 化后 fake 以 MutableStateFlow 承载数据，
 * start/cancel 变为挂起调用（runBlocking 驱动）。
 */
class PlayerSleepTimerCoordinatorTest {

    private var state = PlayerUiState()
    private val remainingWrites = mutableListOf<Long>()
    private var narrowReset = false
    private var paused = false
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    private val settings = object : PlayerSettingsRepository {
        var endAtMs = 0L
        var playLastSong = false

        private val endAtMsFlow = MutableStateFlow(0L)
        private val playLastSongFlow = MutableStateFlow(false)

        var combinedWrites = 0
        var writeStarted: CompletableDeferred<Unit>? = null
        var writeGate: CompletableDeferred<Unit>? = null

        override val sleepTimerEndAtMs: Flow<Long> = endAtMsFlow
        override val sleepTimerPlayLastSong: Flow<Boolean> = playLastSongFlow
        override suspend fun setSleepTimerEndAtMs(endAtMs: Long) {
            this.endAtMs = endAtMs
            endAtMsFlow.value = endAtMs
        }
        override suspend fun setSleepTimerPlayLastSong(enabled: Boolean) {
            playLastSong = enabled
            playLastSongFlow.value = enabled
        }
        override suspend fun setSleepTimer(endAtMs: Long, playLastSong: Boolean) {
            combinedWrites++
            writeStarted?.complete(Unit)
            writeStarted = null
            val gate = writeGate
            writeGate = null
            gate?.await()
            setSleepTimerEndAtMs(endAtMs)
            setSleepTimerPlayLastSong(playLastSong)
        }

        override val themeMode: Flow<cn.com.dcsgo.mihx.core.model.ThemeMode> = emptyFlow()
        override val themeVariant: Flow<cn.com.dcsgo.mihx.core.model.ThemeVariant> = emptyFlow()
        override val screenOrientationMode: Flow<cn.com.dcsgo.mihx.core.model.ScreenOrientationMode> = emptyFlow()
        override val globalUniformRandomEnabled: Flow<Boolean> = emptyFlow()
        override val bluetoothPlaybackMonitoringEnabled: Flow<Boolean> = emptyFlow()
        override val playbackNotificationEnabled: Flow<Boolean> = emptyFlow()
        override val lyricFontScale: Flow<Float> = emptyFlow()
        override val dailyListeningGoalMinutes: Flow<Int> = emptyFlow()
        override val emotionScanPaused: Flow<Boolean> = emptyFlow()
        override val moodTimeSlotEnabled: Flow<Boolean> = emptyFlow()
        override val randomEnhanceMode: Flow<cn.com.dcsgo.mihx.core.model.RandomEnhanceMode> = emptyFlow()
        override val songSortMode: Flow<SongSortMode> = emptyFlow()
        override val songSortAscending: Flow<Boolean> = emptyFlow()
        override suspend fun setEmotionScanPaused(paused: Boolean) = Unit
        override suspend fun setMoodTimeSlotEnabled(enabled: Boolean) = Unit
        override suspend fun setRandomEnhanceMode(mode: cn.com.dcsgo.mihx.core.model.RandomEnhanceMode) = Unit
        override suspend fun setSongSortMode(mode: SongSortMode) = Unit
        override suspend fun setSongSortAscending(ascending: Boolean) = Unit
        override suspend fun setThemeMode(mode: cn.com.dcsgo.mihx.core.model.ThemeMode) = Unit
        override suspend fun setThemeVariant(variant: cn.com.dcsgo.mihx.core.model.ThemeVariant) = Unit
        override suspend fun setScreenOrientationMode(mode: cn.com.dcsgo.mihx.core.model.ScreenOrientationMode) = Unit
        override suspend fun setGlobalUniformRandomEnabled(enabled: Boolean) = Unit
        override suspend fun setBluetoothPlaybackMonitoringEnabled(enabled: Boolean) = Unit
        override suspend fun setPlaybackNotificationEnabled(enabled: Boolean) = Unit
        override suspend fun setLyricFontScale(scale: Float) = Unit
        override suspend fun setDailyListeningGoalMinutes(minutes: Int) = Unit
    }

    private fun coordinator(playLastSong: Boolean = false) = PlayerSleepTimerCoordinator(
        scope = scope,
        settings = settings.apply { this.playLastSong = playLastSong },
        state = { state },
        updateState = { transform -> state = transform(state) },
        updateRemainingMs = { remainingWrites += it },
        resetRemainingMs = { narrowReset = true },
        pausePlayback = { paused = true },
    )

    @Test
    fun cancelResetsNarrowFlowAndClearsState() {
        val coordinator = coordinator()
        runBlocking {
            coordinator.start(durationMinutes = 5, playLastSong = false)
            coordinator.cancel()
        }

        assertEquals(0L, state.sleepTimerEndAtMs)
        assertFalse(state.isSleepTimerActive)
        assertEquals(0L, state.sleepTimerRemainingMs)
        // 显式窄流复位被调用（tick 值不在 uiState，值对比感知不到）
        assertEquals(true, narrowReset)
        scope.cancel()
    }

    @Test
    fun startWritesDiscreteStateAndPersistsEndAt() {
        val coordinator = coordinator()

        runBlocking { coordinator.start(durationMinutes = 15, playLastSong = true) }

        assertTrue(state.isSleepTimerActive)
        assertTrue(state.sleepTimerEndAtMs > System.currentTimeMillis())
        assertTrue(state.sleepTimerPlayLastSong)
        assertEquals(state.sleepTimerEndAtMs, settings.endAtMs)
        scope.cancel()
    }

    @Test
    fun fireWithPlayLastSongOnlyMarksPendingAndResetsNarrowFlow() {
        val coordinator = coordinator(playLastSong = true)
        // endAt 设为 50ms 后：ticker 首拍(未到点,写窄流)→ delay 1s → 第二拍 fire
        // （Unconfined scope：launch 后立即执行到第一个挂起点 delay,join 等待整个循环退出）
        runBlocking { coordinator.start(durationMinutes = 5, playLastSong = true) }
        settings.endAtMs = System.currentTimeMillis() + 50L
        state = state.copy(
            isSleepTimerActive = true,
            sleepTimerEndAtMs = settings.endAtMs,
            isPlaying = true,
            currentSong = song(1),
        )
        narrowReset = false

        runBlocking {
            scope.coroutineContext[Job]?.children?.forEach { it.join() }
        }

        // fire：pending 置位 + 窄流复位；不立即 cancel（等歌曲播完）
        assertTrue(state.sleepTimerPausePending)
        assertEquals(true, narrowReset)
        scope.cancel()
    }

    @Test
    fun onSongEndedAfterFirePausesAndCancels() {
        val coordinator = coordinator(playLastSong = true)
        runBlocking {
            coordinator.start(durationMinutes = 5, playLastSong = true)
        }
        state = state.copy(isPlaying = true, currentSong = song(1), sleepTimerPausePending = true)
        narrowReset = false

        runBlocking {
            coordinator.onSongEnded()
        }

        // 「播完最后一曲」收尾：暂停 + cancel（cancel 内部再次显式复位窄流）
        assertTrue(paused)
        assertFalse(state.isSleepTimerActive)
        assertEquals(true, narrowReset)
        scope.cancel()
    }

    @Test
    fun cancelWinsWhenPreviousStartIsSuspendedDuringPersistence() {
        val coordinator = coordinator()
        val firstWriteStarted = CompletableDeferred<Unit>()
        val releaseFirstWrite = CompletableDeferred<Unit>()
        settings.writeStarted = firstWriteStarted
        settings.writeGate = releaseFirstWrite

        val startJob = scope.async {
            coordinator.start(durationMinutes = 5, playLastSong = true)
        }
        runBlocking { firstWriteStarted.await() }
        val cancelJob = scope.async { coordinator.cancel() }
        releaseFirstWrite.complete(Unit)
        runBlocking {
            startJob.await()
            cancelJob.await()
        }

        assertEquals(2, settings.combinedWrites)
        assertEquals(0L, settings.endAtMs)
        assertFalse(settings.playLastSong)
        assertFalse(state.isSleepTimerActive)
        assertEquals(0L, state.sleepTimerEndAtMs)
        scope.cancel()
    }

    private fun song(id: Int) = cn.com.dcsgo.mihx.core.model.Song(
        id = id,
        title = "Song $id",
        artist = "Artist",
    )
}
