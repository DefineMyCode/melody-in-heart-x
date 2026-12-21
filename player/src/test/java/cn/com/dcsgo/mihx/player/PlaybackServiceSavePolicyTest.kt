package cn.com.dcsgo.mihx.player

import kotlinx.coroutines.Job
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackServiceSavePolicyTest {

    @Test
    fun taskRemovedKeepsPlaylistSourceAndDoesNotBlock() {
        val mode = PlaybackSnapshotSaveMode.TASK_REMOVED

        assertFalse(mode.finalizePlaylistSource)
        assertFalse(mode.awaitFlush)
    }

    @Test
    fun destroyFinalizesPlaylistSourceAndWaitsForFlush() {
        val mode = PlaybackSnapshotSaveMode.DESTROY

        assertTrue(mode.finalizePlaylistSource)
        assertTrue(mode.awaitFlush)
    }

    @Test
    fun completedFinalSnapshotFlushReturnsTrue() {
        val completed = Job().apply { complete() }

        assertTrue(awaitFinalSnapshotFlush(completed, timeoutMs = 100L))
    }

    @Test
    fun incompleteFinalSnapshotFlushTimesOutAndCanBeCancelled() {
        val incomplete = Job()
        try {
            assertFalse(awaitFinalSnapshotFlush(incomplete, timeoutMs = 20L))
        } finally {
            incomplete.cancel()
        }
    }
}
