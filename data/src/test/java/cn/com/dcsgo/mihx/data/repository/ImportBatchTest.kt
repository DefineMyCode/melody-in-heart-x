package cn.com.dcsgo.mihx.data.repository

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class ImportBatchTest {
    @Test
    fun singleItemFailureKeepsEverySuccessfulItemForFinalCommit() = runBlocking {
        val failures = mutableListOf<Int>()

        val results = importInParallel(
            items = listOf(1, 2, 3),
            parallelism = 2,
            onFailure = { item, _ -> failures += item },
        ) { item ->
            if (item == 2) throw IOException("broken file")
            item
        }

        assertEquals(setOf(1, 3), results.toSet())
        assertEquals(listOf(2), failures)
    }

    @Test
    fun cancellationIsNotMisclassifiedAsAnItemFailure() = runBlocking {
        val failure = runCatching {
            withTimeout(50L) {
                importInParallel<Int, Int>(items = listOf(1), parallelism = 1) {
                    awaitCancellation()
                }
            }
        }.exceptionOrNull()

        assertTrue(failure is CancellationException)
    }
}
