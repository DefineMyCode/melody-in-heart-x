package cn.com.dcsgo.mihx.feature.player

import cn.com.dcsgo.mihx.core.common.CoroutineDispatchers
import cn.com.dcsgo.mihx.core.model.PlayQueue
import cn.com.dcsgo.mihx.core.model.Song
import cn.com.dcsgo.mihx.domain.playback.PlaybackStateStorage
import cn.com.dcsgo.mihx.domain.playback.PlaybackStateStorageFactory
import cn.com.dcsgo.mihx.domain.playback.RestoredPlaybackState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 播放快照写者代际（R-26）。
 *
 * 旧 Runtime 退出时排队的最后一次保存可能在新 Runtime 恢复之后才落盘，
 * 从而把新状态覆盖成旧状态。写者锁在**命令执行前**校验代际，旧代际的写被丢弃。
 *
 * 用 Dispatchers.Unconfined 让 graph 内部的写入同步执行，
 * 不引入 kotlinx-coroutines-test 依赖（与 PlayerPersistenceGraphTest 同款做法）。
 */
class PlayerPersistenceWriteGuardTest {

    @Test
    fun `writes from an outdated generation are rejected`() = runBlocking {
        val guard = PlayerPersistenceWriteGuard()
        val oldGeneration = guard.activate()
        var written = false

        assertTrue(guard.runIfCurrent(oldGeneration) { written = true })
        assertTrue(written)

        // 新 Runtime 接管写者
        val newGeneration = guard.activate()
        written = false

        assertFalse(guard.runIfCurrent(oldGeneration) { written = true })
        assertFalse(written)

        assertTrue(guard.runIfCurrent(newGeneration) { written = true })
        assertTrue(written)
    }

    @Test
    fun `old runtime queued write does not overwrite the new runtime state`() = runBlocking {
        val guard = PlayerPersistenceWriteGuard()
        val store = RecordingStorage()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val dispatchers = CoroutineDispatchers(
            main = Dispatchers.Unconfined,
            io = Dispatchers.Unconfined,
            default = Dispatchers.Unconfined,
        )
        val songs = listOf(
            Song(id = 1, title = "A", artist = "X", sampleRate = 44_100),
            Song(id = 2, title = "B", artist = "X", sampleRate = 44_100),
        )

        var oldState = PlayerUiState(songs = songs, playQueue = PlayQueue().setQueue(songs, startIndex = 0))
        val oldGeneration = guard.activate()
        val oldGraph = PlayerPersistenceGraph(
            playbackStateStorageFactory = PlaybackStateStorageFactory { store },
            scope = scope,
            dispatchers = dispatchers,
            state = { oldState },
            updateState = { transform -> oldState = transform(oldState) },
            syncPlaybackState = { },
            currentPlaybackPositionMs = { 0L },
            prepareControllerQueue = { _, _, _ -> true },
            hasLiveSession = { false },
            log = { },
            isPlayable = { it.sampleRate > 0 },
            writeGuard = guard,
            writerGeneration = oldGeneration,
        )

        // 新 Runtime 接管写者：代际推进
        var newState = PlayerUiState(songs = songs, playQueue = PlayQueue().setQueue(songs, startIndex = 1))
        val newGeneration = guard.activate()
        val newGraph = PlayerPersistenceGraph(
            playbackStateStorageFactory = PlaybackStateStorageFactory { store },
            scope = scope,
            dispatchers = dispatchers,
            state = { newState },
            updateState = { transform -> newState = transform(newState) },
            syncPlaybackState = { },
            currentPlaybackPositionMs = { 0L },
            prepareControllerQueue = { _, _, _ -> true },
            hasLiveSession = { false },
            log = { },
            isPlayable = { it.sampleRate > 0 },
            writeGuard = guard,
            writerGeneration = newGeneration,
        )

        // 新 Runtime 先写
        newGraph.savePlaybackState(positionMs = 500L)
        assertEquals(500L, store.saved?.positionMs)

        // 旧 Runtime 随后排队的写必须被丢弃，不能覆盖新状态
        oldGraph.savePlaybackState(positionMs = 100L)
        assertEquals(500L, store.saved?.positionMs)
    }

    @Test
    fun `no write happens when the only writer is outdated`() = runBlocking {
        val guard = PlayerPersistenceWriteGuard()
        val store = RecordingStorage()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val dispatchers = CoroutineDispatchers(
            main = Dispatchers.Unconfined,
            io = Dispatchers.Unconfined,
            default = Dispatchers.Unconfined,
        )
        val songs = listOf(Song(id = 1, title = "A", artist = "X", sampleRate = 44_100))
        var state = PlayerUiState(songs = songs, playQueue = PlayQueue().setQueue(songs, startIndex = 0))
        val oldGeneration = guard.activate()
        val graph = PlayerPersistenceGraph(
            playbackStateStorageFactory = PlaybackStateStorageFactory { store },
            scope = scope,
            dispatchers = dispatchers,
            state = { state },
            updateState = { transform -> state = transform(state) },
            syncPlaybackState = { },
            currentPlaybackPositionMs = { 0L },
            prepareControllerQueue = { _, _, _ -> true },
            hasLiveSession = { false },
            log = { },
            isPlayable = { it.sampleRate > 0 },
            writeGuard = guard,
            writerGeneration = oldGeneration,
        )

        // 另一个写者接管后，旧代际的写全部落空
        guard.activate()
        graph.savePlaybackState(positionMs = 100L)

        assertNull(store.saved)
    }

    private class RecordingStorage : PlaybackStateStorage {
        var saved: SavedPlaybackState? = null

        override suspend fun save(
            queue: PlayQueue,
            positionMs: Long,
            isInfinitePlay: Boolean,
            infinitePlayedSongIds: Set<Int>,
            isExplorePlay: Boolean,
            currentSongId: Int?,
        ) {
            saved = SavedPlaybackState(
                queue = queue,
                positionMs = positionMs.coerceAtLeast(0L),
                isInfinitePlay = isInfinitePlay,
                infinitePlayedSongIds = infinitePlayedSongIds,
                isExplorePlay = isExplorePlay,
                currentSongId = currentSongId,
            )
        }

        override suspend fun saveCurrentPlaybackSnapshot(songId: Int, positionMs: Long) {
            saved = SavedPlaybackState(
                queue = saved?.queue ?: PlayQueue(),
                positionMs = positionMs.coerceAtLeast(0L),
                isInfinitePlay = saved?.isInfinitePlay ?: false,
                infinitePlayedSongIds = saved?.infinitePlayedSongIds ?: emptySet(),
                isExplorePlay = saved?.isExplorePlay ?: false,
                currentSongId = songId,
            )
        }

        override suspend fun clear() {
            saved = null
        }

        override suspend fun restore(allSongs: List<Song>): RestoredPlaybackState? = null
    }

    private data class SavedPlaybackState(
        val queue: PlayQueue,
        val positionMs: Long,
        val isInfinitePlay: Boolean,
        val infinitePlayedSongIds: Set<Int>,
        val isExplorePlay: Boolean = false,
        val currentSongId: Int?,
    )
}
