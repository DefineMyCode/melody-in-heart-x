package cn.com.dcsgo.mihx.feature.player

import cn.com.dcsgo.mihx.core.model.PlayQueue
import cn.com.dcsgo.mihx.core.model.Song
import cn.com.dcsgo.mihx.domain.playback.ControllerPlaybackSnapshot
import cn.com.dcsgo.mihx.domain.playback.ControllerQueuePlan
import cn.com.dcsgo.mihx.domain.playback.ControllerQueueSnapshot
import cn.com.dcsgo.mihx.domain.playback.PlaybackControllerPort
import cn.com.dcsgo.mihx.domain.playback.PlaybackControllerPortFactory
import cn.com.dcsgo.mihx.domain.playback.PlaybackStartResult
import org.junit.Assert.assertEquals
import org.junit.Test

class PlayerMediaControllerGraphTest {
    @Test
    fun syncAddsControllerWindowCoordinatesToSnapshot() {
        var received: ControllerPlaybackSnapshot? = null
        val adapter = PlayerControllerStateAdapter(
            syncControllerPlaybackState = { received = it },
            handleControllerIsPlayingChanged = { _, _ -> },
        )
        val original = snapshot()
        val graph = PlayerMediaControllerGraph(
            playbackControllerPortFactory = PlaybackControllerPortFactory {
                FakePlaybackControllerPort(original)
            },
            controllerStateAdapter = adapter,
            handleMediaItemEnded = { _, _, _ -> },
            handlePlaybackEnded = {},
        )

        graph.syncCurrentPlaybackState()

        assertEquals("2", received?.mediaId)
        assertEquals(2, received?.controllerMediaItemIndex)
        assertEquals(4, received?.controllerMediaItemCount)
    }

    private fun snapshot(): ControllerPlaybackSnapshot {
        return ControllerPlaybackSnapshot(
            mediaId = "2",
            isPlaying = false,
            isBuffering = false,
            currentPositionMs = 0L,
            durationMs = 100L,
        )
    }

    private class FakePlaybackControllerPort(
        private val currentSnapshot: ControllerPlaybackSnapshot,
    ) : PlaybackControllerPort {
        override val hasCurrentMediaItem: Boolean = true
        override val isPlaying: Boolean? = false
        override fun playQueue(plan: ControllerQueuePlan): PlaybackStartResult = PlaybackStartResult.STARTED
        override fun prepareQueue(plan: ControllerQueuePlan, positionMs: Long) {}
        override fun playSingle(song: Song): Boolean = false
        override fun pause() {}
        override fun play() {}
        override fun seekTo(positionMs: Long) {}
        override fun currentPositionMs(fallback: Long): Long = fallback
        override fun durationMs(fallback: Long): Long = fallback
        override fun startService() {}
        override fun connect(onConnected: (ControllerPlaybackSnapshot) -> Unit) {}
        override fun snapshot(): ControllerPlaybackSnapshot = currentSnapshot
        override fun queueInfo(): ControllerQueueSnapshot = ControllerQueueSnapshot(4, 2)
        override fun clearPlaylist() {}
        override fun playPrevious() {}
        override fun playNext() {}
        override fun syncQueue(plan: ControllerQueuePlan) {}
        override fun release() {}
    }
}
