package cn.com.dcsgo.mihx.feature.user

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import cn.com.dcsgo.mihx.domain.repository.ListeningFootprint

/**
 * 听歌足迹页状态。
 *
 * @param footprint   听歌足迹快照（null 表示尚未加载完成）
 * @param isLoading   是否加载中
 * @param currentYear 当前年份（周/月类目限定在本年）
 */
@Stable
data class ListeningFootprintRouteState(
    val footprint: ListeningFootprint? = null,
    val isLoading: Boolean = true,
    val currentYear: Int = 0,
    /** 每日听歌时长目标（分钟）；0 或低于 60 时按 60 分钟作为分档基准。 */
    val dailyListeningGoalMinutes: Int = 120,
)

@Stable
data class ListeningFootprintRouteActions(
    val onBack: () -> Unit,
)

@Composable
fun ListeningFootprintRoute(
    state: ListeningFootprintRouteState,
    actions: ListeningFootprintRouteActions,
) {
    ListeningFootprintScreen(
        footprint = state.footprint,
        isLoading = state.isLoading,
        currentYear = state.currentYear,
        dailyListeningGoalMinutes = state.dailyListeningGoalMinutes,
        onBack = actions.onBack,
    )
}
