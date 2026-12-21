package cn.com.dcsgo.mihx.feature.player

import kotlinx.coroutines.CancellationException

internal enum class StartupStage {
    SETTINGS,
    SLEEP_TIMER,
    BASIC_STARTUP,
}

/** 启动阶段彼此隔离：普通读取失败可降级，协程取消必须继续传播。 */
internal class PlayerStartupCoordinator(
    private val onError: (StartupStage, Throwable) -> Unit,
) {
    suspend fun start(
        loadSettings: suspend () -> Unit,
        restoreSleepTimer: suspend () -> Unit,
        startBasicStartup: () -> Unit,
    ) {
        runStage(StartupStage.SETTINGS, loadSettings)
        runStage(StartupStage.SLEEP_TIMER, restoreSleepTimer)
        runStage(StartupStage.BASIC_STARTUP) { startBasicStartup() }
    }

    private suspend fun runStage(stage: StartupStage, action: suspend () -> Unit) {
        try {
            action()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            onError(stage, e)
        }
    }
}
