package cn.com.dcsgo.mihx.data.repository

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Semaphore

/**
 * 并行处理导入项：普通单文件失败只跳过该项，成功项由调用方统一提交；
 * 协程取消绝不当成文件错误吞掉，而由 supervisorScope 等待子项收尾后继续抛出。
 */
internal suspend fun <T, R : Any> importInParallel(
    items: List<T>,
    parallelism: Int,
    onFailure: (T, Exception) -> Unit = { _, _ -> },
    process: suspend (T) -> R?,
): List<R> = supervisorScope {
    val semaphore = Semaphore(parallelism.coerceAtLeast(1))
    items.map { item ->
        async(Dispatchers.IO) {
            semaphore.acquire()
            try {
                process(item)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onFailure(item, e)
                null
            } finally {
                semaphore.release()
            }
        }
    }.awaitAll().filterNotNull()
}
