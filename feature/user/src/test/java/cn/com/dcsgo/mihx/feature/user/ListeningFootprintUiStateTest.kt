package cn.com.dcsgo.mihx.feature.user

import cn.com.dcsgo.mihx.domain.repository.ListeningFootprint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 听歌足迹页状态模型（R-49）的回归测试。
 *
 * 旧实现把「还在加载」与「读取失败」都表达成 `footprint == null`，
 * 读取失败后页面永远停在转圈状态，既没有错误提示也没有重试入口。
 * 这里锁定新的显式状态映射：加载中 / 有数据 / 失败。
 */
class ListeningFootprintUiStateTest {

    private val footprint = ListeningFootprint(
        lifetimeTotalMs = 3_600_000L,
        yearDaily = emptyList(),
        yearStats = emptyList(),
    )

    @Test
    fun `no footprint and no error means loading`() {
        val state = listeningFootprintUiStateOf(footprint = null, errorMessage = null)

        assertEquals(ListeningFootprintUiState.Loading, state)
    }

    @Test
    fun `footprint maps to content together with its year`() {
        val state = listeningFootprintUiStateOf(footprint = footprint, currentYear = 2026)

        assertEquals(ListeningFootprintUiState.Content(footprint, 2026), state)
    }

    @Test
    fun `error message maps to the error state`() {
        val state = listeningFootprintUiStateOf(footprint = null, errorMessage = "数据库不可用")

        assertEquals(ListeningFootprintUiState.Error("数据库不可用"), state)
    }

    @Test
    fun `error wins over an outdated footprint`() {
        val state = listeningFootprintUiStateOf(
            footprint = footprint,
            errorMessage = "读取失败",
            currentYear = 2026,
        )

        val error = state as ListeningFootprintUiState.Error
        assertEquals("读取失败", error.message)
    }

    @Test
    fun `blank error message is treated as no error`() {
        val state = listeningFootprintUiStateOf(footprint = footprint, errorMessage = "  ", currentYear = 2026)

        assertTrue(state is ListeningFootprintUiState.Content)
    }

    @Test
    fun `header is rendered without successful data`() {
        // 头部不得依赖成功数据：加载中 / 失败都要渲染标题与返回按钮（R-49）。
        val source = sourceOf("ListeningFootprintScreen.kt")

        assertTrue(source.contains("private fun FootprintHeader(lifetimeTotalMs: Long?"))
        assertTrue(source.contains("FootprintHeader(lifetimeTotalMs = null, onBack = onBack)"))
    }
}

private fun sourceOf(fileName: String): String {
    val directory = listOf(
        "src/main/java/cn/com/dcsgo/mihx/feature/user",
        "feature/user/src/main/java/cn/com/dcsgo/mihx/feature/user",
    ).map(::File).first { it.exists() }
    return directory.resolve(fileName).readText()
}
