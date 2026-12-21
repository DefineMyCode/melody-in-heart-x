package cn.com.dcsgo.mihx.feature.user

import cn.com.dcsgo.mihx.domain.repository.ListeningFootprint

/**
 * 听歌足迹页的显式状态模型（R-49）。
 *
 * 旧实现用 `footprint == null` 同时表示「还在加载」与「读取失败」，
 * 读取失败后页面永远停在转圈状态，既没有错误提示也没有重试入口。
 * 这里把三种状态拆开，头部（标题 / 返回）不再依赖成功数据。
 *
 * 本类型不依赖 Compose，可直接做 JVM 单元测试。
 */
sealed interface ListeningFootprintUiState {

    /** 正在读取听歌足迹（头部仍然渲染）。 */
    data object Loading : ListeningFootprintUiState

    /**
     * 读取成功。
     *
     * @param footprint   听歌足迹快照
     * @param currentYear 快照所属年份（周 / 月类目限定在本年，跨年后需要重新加载）
     */
    data class Content(
        val footprint: ListeningFootprint,
        val currentYear: Int,
    ) : ListeningFootprintUiState

    /**
     * 读取失败。
     *
     * @param message 面向用户的错误说明（页面上直接展示，并提供重试）
     */
    data class Error(val message: String) : ListeningFootprintUiState
}

/**
 * 把「快照 + 错误信息」映射为显式状态（纯函数）。
 *
 * 规则：
 * - 有错误信息 → [ListeningFootprintUiState.Error]；
 * - 有快照 → [ListeningFootprintUiState.Content]；
 * - 都没有 → [ListeningFootprintUiState.Loading]。
 */
fun listeningFootprintUiStateOf(
    footprint: ListeningFootprint? = null,
    errorMessage: String? = null,
    currentYear: Int = 0,
): ListeningFootprintUiState {
    val error = errorMessage?.takeIf { it.isNotBlank() }
    return when {
        error != null -> ListeningFootprintUiState.Error(error)
        footprint != null -> ListeningFootprintUiState.Content(footprint, currentYear)
        else -> ListeningFootprintUiState.Loading
    }
}
