package cn.com.dcsgo.mihx.feature.user

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import cn.com.dcsgo.mihx.domain.model.DuplicateSongGroup
import cn.com.dcsgo.mihx.domain.model.FileCheckMode
import cn.com.dcsgo.mihx.domain.model.LocalFileValidationResult
import java.time.LocalDateTime

@Stable
data class FileCheckRouteState(
    /** 校验结果（未确认前保留） */
    val validationResult: LocalFileValidationResult? = null,
    /** 校验是否正在后台运行 */
    val isValidating: Boolean = false,
    /** 校验失败信息（R-50）：失败必须有可见文案，不能只写日志。 */
    val validationError: String? = null,
    /** 本次校验的开始时间（R-50）：用于区分"本次结果"与"上次遗留的结果"。 */
    val validationStartedAt: LocalDateTime? = null,
    /** 校验结果产生时间（R-50）：旧结果必须带时间戳。 */
    val validationResultAt: LocalDateTime? = null,
    /** 重复歌曲分组（真实路径相同） */
    val duplicateGroups: List<DuplicateSongGroup> = emptyList(),
    /** 是否正在扫描重复 */
    val isScanningDuplicates: Boolean = false,
    /** 是否已执行过重复扫描（区分"未扫"与"扫描后无重复"） */
    val hasScannedDuplicates: Boolean = false,
    /** 重复扫描失败信息（R-50）。 */
    val duplicateScanError: String? = null,
    /** 重复扫描的开始时间（R-50）。 */
    val duplicateScanStartedAt: LocalDateTime? = null,
    /** 重复扫描结果产生时间（R-50）。 */
    val duplicateScanResultAt: LocalDateTime? = null,
)

@Stable
data class FileCheckRouteActions(
    val onBack: () -> Unit,
    /** 启动后台校验（快速/深度由 UI 按钮决定） */
    val onRunValidation: (FileCheckMode) -> Unit,
    /** 确认结果完成（清除结果并返回） */
    val onAcknowledge: () -> Unit,
    /** 启动重复扫描 */
    val onScanDuplicates: () -> Unit = {},
    /** 一键清理全部重复 */
    val onDeduplicateAll: () -> Unit = {},
    /** 打开重复文件详情页 */
    val onOpenDetail: () -> Unit = {},
)

@Composable
fun FileCheckRoute(
    state: FileCheckRouteState,
    actions: FileCheckRouteActions,
) {
    FileCheckScreen(
        state = fileCheckUiStateOf(
            validationResult = state.validationResult,
            isValidating = state.isValidating,
            validationError = state.validationError,
            attemptStartedAt = state.validationStartedAt,
            resultProducedAt = state.validationResultAt,
        ),
        duplicateState = duplicateScanUiStateOf(
            duplicateGroups = state.duplicateGroups,
            isScanning = state.isScanningDuplicates,
            hasScanned = state.hasScannedDuplicates,
            scanError = state.duplicateScanError,
            attemptStartedAt = state.duplicateScanStartedAt,
            resultProducedAt = state.duplicateScanResultAt,
        ),
        onBack = actions.onBack,
        onRunValidation = actions.onRunValidation,
        onAcknowledge = actions.onAcknowledge,
        onScanDuplicates = actions.onScanDuplicates,
        onDeduplicateAll = actions.onDeduplicateAll,
        onOpenDetail = actions.onOpenDetail,
    )
}
