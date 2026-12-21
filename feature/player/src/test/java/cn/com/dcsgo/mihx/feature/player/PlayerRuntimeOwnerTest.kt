package cn.com.dcsgo.mihx.feature.player

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerRuntimeOwnerTest {

    @Test
    fun activityCleanupWhileServiceAliveDoesNotReleaseRuntime() {
        val fixture = Fixture()
        val runtime = fixture.owner.acquireClient()
        fixture.owner.attachService()

        fixture.owner.releaseClient(runtime)

        assertEquals(0, fixture.released.size)
        assertTrue(runtime.scope.isActive)
        assertEquals(0, fixture.scheduled.size)

        fixture.owner.detachService()
    }

    @Test
    fun serviceDestroyReleasesRuntimeAndItsScopeExactlyOnce() {
        val fixture = Fixture()
        fixture.owner.attachService()
        val runtime = fixture.created.single()

        fixture.owner.detachService()
        fixture.owner.detachService()

        assertEquals(listOf(runtime), fixture.released)
        assertFalse(runtime.scope.isActive)
        // Service 已处于创建流程，初始化不得再次请求 startService。
        assertEquals(listOf(false), fixture.startRequests)
    }

    @Test
    fun repeatedClientsAndServiceCreationShareRuntimeAndStartOnce() {
        val fixture = Fixture()
        val first = fixture.owner.acquireClient()
        val second = fixture.owner.acquireClient()

        fixture.owner.attachService()
        fixture.owner.attachService()

        assertSame(first, second)
        assertEquals(1, fixture.created.size)
        assertEquals(listOf(true), fixture.startRequests)

        fixture.owner.releaseClient(first)
        fixture.owner.releaseClient(second)
        assertEquals(0, fixture.released.size)
        fixture.owner.detachService()
    }

    @Test
    fun lastClientWithoutServiceSchedulesFinalRelease() {
        val fixture = Fixture()
        val runtime = fixture.owner.acquireClient()

        fixture.owner.releaseClient(runtime)
        fixture.runNextCleanup()

        assertEquals(listOf(runtime), fixture.released)
        assertFalse(runtime.scope.isActive)
    }

    @Test
    fun recreatedClientCancelsPendingReleaseWithoutRestarting() {
        val fixture = Fixture()
        val oldRuntime = fixture.owner.acquireClient()
        fixture.owner.releaseClient(oldRuntime)

        val newRuntime = fixture.owner.acquireClient()
        fixture.runNextCleanup()

        assertSame(oldRuntime, newRuntime)
        assertEquals(1, fixture.created.size)
        assertEquals(listOf(true), fixture.startRequests)
        assertEquals(0, fixture.released.size)

        fixture.owner.releaseClient(newRuntime)
        fixture.runNextCleanup()
        assertEquals(listOf(newRuntime), fixture.released)
    }

    @Test
    fun serviceCreationCancelsPendingRelease() {
        val fixture = Fixture()
        val runtime = fixture.owner.acquireClient()
        fixture.owner.releaseClient(runtime)

        fixture.owner.attachService()
        fixture.runNextCleanup()

        assertEquals(0, fixture.released.size)
        assertTrue(runtime.scope.isActive)
        fixture.owner.detachService()
    }

    private class FakeRuntime(val scope: CoroutineScope)

    private data class ScheduledCleanup(val job: Job, val action: () -> Unit)

    private class Fixture {
        val created = mutableListOf<FakeRuntime>()
        val released = mutableListOf<FakeRuntime>()
        val startRequests = mutableListOf<Boolean>()
        val scheduled = mutableListOf<ScheduledCleanup>()
        val owner = PlaybackRuntimeOwner(
            dispatcher = Dispatchers.Unconfined,
            createRuntime = { scope -> FakeRuntime(scope).also(created::add) },
            startRuntime = { _, requestServiceStart -> startRequests += requestServiceStart },
            releaseRuntime = released::add,
            cleanupScheduler = { action ->
                Job().also { job -> scheduled += ScheduledCleanup(job, action) }
            },
        )

        fun runNextCleanup() {
            // 注意：不能用 List.removeFirst()——那是 Java 21 的 SequencedCollection API，
            // CI 与本仓库的 jvmTarget 都是 11/17，运行时会出现 NoSuchMethodError。
            val cleanup = scheduled.removeAt(0)
            if (cleanup.job.isActive) cleanup.action()
        }
    }
}
