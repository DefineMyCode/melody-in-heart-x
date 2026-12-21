package cn.com.dcsgo.mihx.feature.player

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** 进程级播放快照写者：锁内验证代际，保证新 Runtime 的写入最终不会被旧 Runtime 覆盖。 */
internal class PlayerPersistenceWriteGuard {
    private val writeMutex = Mutex()

    @Volatile
    private var latestGeneration = 0L

    @Synchronized
    fun activate(): Long = ++latestGeneration

    suspend fun runIfCurrent(generation: Long, block: suspend () -> Unit): Boolean {
        return writeMutex.withLock {
            if (generation != latestGeneration) return@withLock false
            block()
            true
        }
    }

    companion object {
        val shared = PlayerPersistenceWriteGuard()
    }
}
