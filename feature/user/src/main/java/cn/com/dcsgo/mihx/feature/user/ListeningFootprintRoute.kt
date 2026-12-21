package cn.com.dcsgo.mihx.feature.user

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import cn.com.dcsgo.mihx.domain.repository.ListeningFootprint
import java.time.LocalDate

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
    /**
     * 读取失败信息（R-49）。
     *
     * 原先 `footprint == null` 同时表示"加载中"和"读取失败"，
     * 读取失败时页面会永远转圈。现在失败有独立状态与重试入口。
     */
    val errorMessage: String? = null,
)

@Stable
data class ListeningFootprintRouteActions(
    val onBack: () -> Unit,
    /** 读取失败后重试（R-49）。 */
    val onRetry: () -> Unit = {},
    /** 跨午夜：上层据此重新查询（R-51）。 */
    val onDateChanged: (LocalDate) -> Unit = {},
)

@Composable
fun ListeningFootprintRoute(
    state: ListeningFootprintRouteState,
    actions: ListeningFootprintRouteActions,
) {
    ListeningFootprintScreen(
        state = listeningFootprintUiStateOf(
            footprint = state.footprint,
            errorMessage = state.errorMessage,
            currentYear = state.currentYear,
        ),
        onBack = actions.onBack,
        dailyListeningGoalMinutes = state.dailyListeningGoalMinutes,
        onDateChanged = actions.onDateChanged,
        onRetry = actions.onRetry,
    )
}
