package cn.com.dcsgo.mihx.feature.user

import cn.com.dcsgo.mihx.domain.model.DuplicateSongGroup
import cn.com.dcsgo.mihx.domain.model.FileCheckMode
import cn.com.dcsgo.mihx.domain.model.LocalFileValidationResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.LocalDateTime

/**
 * 文件校验页状态模型（R-50）的回归测试。
 *
 * 旧实现里校验 / 去重失败只写日志，旧结果原样留在页面上，
 * 用户会把上一次的结果当成本次的结果。这里锁定：
 * 进行中 / 结果（带产生时间）/ 失败，以及旧结果判定这个纯函数。
 */
class FileCheckUiStateTest {

    private val validationResult = LocalFileValidationResult(
        totalSongs = 120,
        missingCount = 2,
        removedPlaylistRefs = 3,
        removedSongIds = listOf(1, 2),
        metadataUpdatedCount = 5,
        mode = FileCheckMode.QUICK,
    )

    private val attemptStartedAt = LocalDateTime.of(2026, 12, 21, 15, 0)
    private val producedAt = LocalDateTime.of(2026, 12, 21, 15, 5)

    @Test
    fun `validating maps to in progress`() {
        val state = fileCheckUiStateOf(validationResult = validationResult, isValidating = true)

        assertEquals(FileCheckUiState.InProgress, state)
    }

    @Test
    fun `nothing happened yet means idle`() {
        assertEquals(FileCheckUiState.Idle, fileCheckUiStateOf())
    }

    @Test
    fun `result keeps the time it was produced`() {
        val state = fileCheckUiStateOf(
            validationResult = validationResult,
            attemptStartedAt = attemptStartedAt,
            resultProducedAt = producedAt,
        )

        val ok = state as FileCheckUiState.Result
        assertEquals(validationResult, ok.result)
        assertEquals(producedAt, ok.producedAt)
        assertFalse(ok.isStale)
    }

    @Test
    fun `result produced before the current attempt is an old result`() {
        val state = fileCheckUiStateOf(
            validationResult = validationResult,
            attemptStartedAt = producedAt.plusMinutes(10),
            resultProducedAt = producedAt,
        )

        assertTrue((state as FileCheckUiState.Result).isStale)
    }

    @Test
    fun `result without timestamp is an old result once an attempt is known`() {
        val state = fileCheckUiStateOf(
            validationResult = validationResult,
            attemptStartedAt = attemptStartedAt,
            resultProducedAt = null,
        )

        assertTrue((state as FileCheckUiState.Result).isStale)
    }

    @Test
    fun `result is not marked stale without any attempt timestamp`() {
        val state = fileCheckUiStateOf(validationResult = validationResult)

        assertFalse((state as FileCheckUiState.Result).isStale)
    }

    @Test
    fun `failure keeps the previous result as an old result`() {
        val state = fileCheckUiStateOf(
            validationResult = validationResult,
            validationError = "存储权限被拒绝",
            attemptStartedAt = producedAt.plusMinutes(10),
            resultProducedAt = producedAt,
            now = attemptStartedAt,
        )

        val error = state as FileCheckUiState.Error
        assertEquals("存储权限被拒绝", error.message)
        assertEquals(attemptStartedAt, error.failedAt)
        val previous = error.previousResult
        assertNotNull(previous)
        assertTrue(previous!!.isStale)
        assertEquals(validationResult, previous.result)
    }

    @Test
    fun `failure without previous result has nothing to label`() {
        val state = fileCheckUiStateOf(validationError = "扫描失败")

        assertNull((state as FileCheckUiState.Error).previousResult)
    }

    @Test
    fun `stale detection is a pure function`() {
        assertFalse(isStaleResult(producedAt, null))
        assertFalse(isStaleResult(producedAt, attemptStartedAt))
        assertTrue(isStaleResult(producedAt, producedAt))
        assertTrue(isStaleResult(producedAt, producedAt.plusSeconds(1)))
        assertTrue(isStaleResult(null, attemptStartedAt))
    }

    @Test
    fun `duplicate scan states are mapped the same way`() {
        val groups = listOf(DuplicateSongGroup("/music/a.flac", emptyList()))

        assertEquals(DuplicateScanUiState.Idle, duplicateScanUiStateOf())
        assertEquals(DuplicateScanUiState.InProgress, duplicateScanUiStateOf(isScanning = true))

        val ok = duplicateScanUiStateOf(
            duplicateGroups = groups,
            hasScanned = true,
            resultProducedAt = producedAt,
        ) as DuplicateScanUiState.Result
        assertEquals(groups, ok.groups)
        assertFalse(ok.isStale)

        val failed = duplicateScanUiStateOf(
            duplicateGroups = groups,
            hasScanned = true,
            scanError = "数据库错误",
            attemptStartedAt = producedAt.plusMinutes(10),
            resultProducedAt = producedAt,
        ) as DuplicateScanUiState.Error
        assertEquals("数据库错误", failed.message)
        val previous = failed.previousResult
        assertNotNull(previous)
        assertTrue(previous!!.isStale)
    }

    @Test
    fun `timestamp formatting falls back to unknown`() {
        assertEquals("2026-12-21 15:05", formatResultTimestamp(producedAt))
        assertEquals("时间未知", formatResultTimestamp(null))
    }

    @Test
    fun `result and failure both show their time`() {
        // 结果必须标注产生时间，失败必须标注失败时间（R-50）。
        val source = sourceOf("FileCheckScreen.kt")

        assertTrue(source.contains("产生时间："))
        assertTrue(source.contains("失败时间："))
        assertTrue(source.contains("formatResultTimestamp"))
    }
}

private fun sourceOf(fileName: String): String {
    val directory = listOf(
        "src/main/java/cn/com/dcsgo/mihx/feature/user",
        "feature/user/src/main/java/cn/com/dcsgo/mihx/feature/user",
    ).map(::File).first { it.exists() }
    return directory.resolve(fileName).readText()
}
