package cn.com.dcsgo.mihx.data.repository

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class LatestSnapshotPersisterTest {
    @Test
    fun failedWriteKeepsDirtyLatestSnapshotAndNewerSubmitRetriesIt() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val writes = mutableListOf<Int>()
            val persister = LatestSnapshotPersister<Int>(scope) { snapshot ->
                writes += snapshot
                if (snapshot == 1) throw IOException("disk full")
            }

            persister.submit(1)

            assertTrue(persister.status.dirty)
            assertEquals(1, persister.pendingSnapshot())
            assertNotNull(persister.status.error)

            persister.submit(2)

            assertFalse(persister.status.dirty)
            assertNull(persister.status.error)
            assertNull(persister.pendingSnapshot())
            assertEquals(listOf(1, 2), writes)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun explicitRetryUsesTheFailedSnapshotWithoutANewMemoryEdit() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            var attempts = 0
            val persister = LatestSnapshotPersister<Int>(scope) {
                attempts += 1
                if (attempts == 1) throw IOException("temporarily locked")
            }

            persister.submit(7)
            persister.retry()

            assertEquals(2, attempts)
            assertFalse(persister.status.dirty)
            assertNull(persister.status.error)
        } finally {
            scope.cancel()
        }
    }
}
