package cn.com.dcsgo.mihx.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TerminalPlaybackEndCoordinatorTest {
    @Test
    fun endOfMediaAndStateEndedSettleExactlyOnce() {
        val coordinator = TerminalPlaybackEndCoordinator()
        var mediaItemSettlements = 0
        var playbackEndNotifications = 0

        val first = coordinator.onTerminalEnd {
            mediaItemSettlements++
            playbackEndNotifications++
        }
        val second = coordinator.onTerminalEnd {
            mediaItemSettlements++
            playbackEndNotifications++
        }

        assertTrue(first)
        assertFalse(second)
        assertEquals(1, mediaItemSettlements)
        assertEquals(1, playbackEndNotifications)
    }

    @Test
    fun replayingAfterTerminalEndAllowsOneNewSettlement() {
        val coordinator = TerminalPlaybackEndCoordinator()
        var settlements = 0

        coordinator.onTerminalEnd { settlements++ }
        coordinator.onPlaybackStarted()
        coordinator.onTerminalEnd { settlements++ }
        coordinator.onTerminalEnd { settlements++ }

        assertEquals(2, settlements)
    }
}
