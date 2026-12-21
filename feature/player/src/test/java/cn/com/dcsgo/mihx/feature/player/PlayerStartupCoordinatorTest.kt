package cn.com.dcsgo.mihx.feature.player

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerStartupCoordinatorTest {
    @Test
    fun settingsFailureDoesNotBlockTimerOrBasicStartup() = runBlocking {
        val calls = mutableListOf<String>()
        val errors = mutableListOf<StartupStage>()
        val coordinator = PlayerStartupCoordinator { stage, _ -> errors += stage }

        coordinator.start(
            loadSettings = { throw IOException("settings") },
            restoreSleepTimer = { calls += "timer" },
            startBasicStartup = { calls += "basic" },
        )

        assertEquals(listOf("timer", "basic"), calls)
        assertEquals(listOf(StartupStage.SETTINGS), errors)
    }

    @Test
    fun timerFailureDoesNotBlockBasicStartup() = runBlocking {
        val calls = mutableListOf<String>()
        val errors = mutableListOf<StartupStage>()
        val coordinator = PlayerStartupCoordinator { stage, _ -> errors += stage }

        coordinator.start(
            loadSettings = { calls += "settings" },
            restoreSleepTimer = { throw IOException("timer") },
            startBasicStartup = { calls += "basic" },
        )

        assertEquals(listOf("settings", "basic"), calls)
        assertEquals(listOf(StartupStage.SLEEP_TIMER), errors)
    }

    @Test
    fun basicStartupFailureIsReportedForLoadingFallback() = runBlocking {
        var basicCalled = false
        var failedStage: StartupStage? = null
        val coordinator = PlayerStartupCoordinator { stage, _ -> failedStage = stage }

        coordinator.start(
            loadSettings = {},
            restoreSleepTimer = {},
            startBasicStartup = {
                basicCalled = true
                throw IOException("startup")
            },
        )

        assertTrue(basicCalled)
        assertEquals(StartupStage.BASIC_STARTUP, failedStage)
    }

    @Test
    fun cancellationIsRethrownAndDoesNotRunBasicStartup() {
        val cancellation = CancellationException("cancelled")
        var basicCalled = false
        var errorReported = false
        val coordinator = PlayerStartupCoordinator { _, _ -> errorReported = true }

        val actual = org.junit.Assert.assertThrows(CancellationException::class.java) {
            runBlocking {
                coordinator.start(
                    loadSettings = { throw cancellation },
                    restoreSleepTimer = {},
                    startBasicStartup = { basicCalled = true },
                )
            }
        }

        assertSame(cancellation, actual)
        assertFalse(basicCalled)
        assertFalse(errorReported)
    }
}
