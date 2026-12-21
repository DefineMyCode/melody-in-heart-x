package cn.com.dcsgo.mihx.feature.user

import cn.com.dcsgo.mihx.domain.model.DuplicateSongGroup
import cn.com.dcsgo.mihx.domain.model.LocalFileValidationResult
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * 文件校验页的显式状态模型（R-50）。
 *
 * 旧实现里校验 / 去重失败只写日志，旧结果原样留在页面上，
 * 用户会把上一次的结果当成本次的结果。这里把三种状态拆开：
 *
 * - [FileCheckUiState.InProgress]：本次校验正在后台跑；
 * - [FileCheckUiState.Result]：本次校验完成，带上**产生时间**，过期结果标记为旧结果；
 * - [FileCheckUiState.Error]：本次校验失败，带上失败信息与重试入口。
 *
 * 本类型不依赖 Compose，可直接做 JVM 单元测试。
 */
sealed interface FileCheckUiState {

    /** 尚未开始校验。 */
    data object Idle : FileCheckUiState

    /** 校验进行中。 */
    data object InProgress : FileCheckUiState

    /**
     * 校验完成。
     *
     * @param result     校验结果
     * @param producedAt 结果产生时间；null 表示来源未记录时间（页面上显示「时间未知」）
     * @param isStale    是否为上一次尝试留下的旧结果（本次尝试失败或尚未产出新结果）
     */
    data class Result(
        val result: LocalFileValidationResult,
        val producedAt: LocalDateTime?,
        val isStale: Boolean,
    ) : FileCheckUiState

    /**
     * 校验失败。
     *
     * @param message       面向用户的失败原因
     * @param failedAt      失败时间；null 表示来源未记录时间
     * @param previousResult 上一次成功的结果（仍在页面上展示时必须标注为旧结果）
     */
    data class Error(
        val message: String,
        val failedAt: LocalDateTime?,
        val previousResult: Result?,
    ) : FileCheckUiState
}

/**
 * 重复文件扫描的显式状态模型（与 [FileCheckUiState] 同构，独立于文件校验）。
 */
sealed interface DuplicateScanUiState {

    /** 尚未扫描。 */
    data object Idle : DuplicateScanUiState

    /** 扫描进行中。 */
    data object InProgress : DuplicateScanUiState

    /**
     * 扫描完成。
     *
     * @param groups      重复分组
     * @param producedAt 结果产生时间；null 表示来源未记录时间
     * @param isStale     是否为上一次尝试留下的旧结果
     */
    data class Result(
        val groups: List<DuplicateSongGroup>,
        val producedAt: LocalDateTime?,
        val isStale: Boolean,
    ) : DuplicateScanUiState

    /**
     * 扫描失败。
     *
     * @param message        面向用户的失败原因
     * @param failedAt       失败时间；null 表示来源未记录时间
     * @param previousResult 上一次成功的结果（仍在页面上展示时必须标注为旧结果）
     */
    data class Error(
        val message: String,
        val failedAt: LocalDateTime?,
        val previousResult: Result?,
    ) : DuplicateScanUiState
}

/**
 * 旧结果判定（纯函数）。
 *
 * 规则：
 * - 没有本次尝试的开始时间 → 无法判断，一律**不**标记为旧结果（避免误标）；
 * - 有尝试开始时间但结果没有时间 → 无法证明是本次产物，保守标记为旧结果；
 * - 结果时间早于尝试开始时间 → 旧结果。
 */
fun isStaleResult(producedAt: LocalDateTime?, attemptStartedAt: LocalDateTime?): Boolean {
    // 没有本次尝试的时间戳 → 无法判定，不误标为旧结果
    if (attemptStartedAt == null) return false
    // 有本次尝试但没有结果时间戳 → 结果无从确认来源，按旧结果处理
    if (producedAt == null) return true
    // 结果不晚于本次尝试开始 → 只能是旧结果（保守判定：宁可标旧也不把旧结果当新的）
    return !producedAt.isAfter(attemptStartedAt)
}

/**
 * 把校验相关的散装参数映射为 [FileCheckUiState]（纯函数）。
 *
 * 优先级：进行中 > 失败 > 成功结果 > 空闲。
 *
 * @param validationResult  最近一次成功的结果（失败时它就是「旧结果」）
 * @param isValidating      本次校验是否在跑
 * @param validationError   本次校验的失败原因（null 表示没有失败）
 * @param attemptStartedAt  本次（或最近一次）尝试的开始时间
 * @param resultProducedAt  结果产生时间
 * @param now               当前时间（默认系统时钟，测试可注入）
 */
fun fileCheckUiStateOf(
    validationResult: LocalFileValidationResult? = null,
    isValidating: Boolean = false,
    validationError: String? = null,
    attemptStartedAt: LocalDateTime? = null,
    resultProducedAt: LocalDateTime? = null,
    now: LocalDateTime = LocalDateTime.now(),
): FileCheckUiState {
    if (isValidating) return FileCheckUiState.InProgress

    val error = validationError?.takeIf { it.isNotBlank() }
    if (error != null) {
        return FileCheckUiState.Error(
            message = error,
            failedAt = now,
            previousResult = validationResult?.let {
                FileCheckUiState.Result(
                    result = it,
                    producedAt = resultProducedAt,
                    isStale = isStaleResult(resultProducedAt, attemptStartedAt),
                )
            },
        )
    }

    if (validationResult != null) {
        return FileCheckUiState.Result(
            result = validationResult,
            producedAt = resultProducedAt,
            isStale = isStaleResult(resultProducedAt, attemptStartedAt),
        )
    }

    return FileCheckUiState.Idle
}

/**
 * 把重复扫描相关的散装参数映射为 [DuplicateScanUiState]（纯函数）。
 *
 * 优先级：进行中 > 失败 > 成功结果 > 空闲。
 */
fun duplicateScanUiStateOf(
    duplicateGroups: List<DuplicateSongGroup> = emptyList(),
    isScanning: Boolean = false,
    hasScanned: Boolean = false,
    scanError: String? = null,
    attemptStartedAt: LocalDateTime? = null,
    resultProducedAt: LocalDateTime? = null,
    now: LocalDateTime = LocalDateTime.now(),
): DuplicateScanUiState {
    if (isScanning) return DuplicateScanUiState.InProgress

    val error = scanError?.takeIf { it.isNotBlank() }
    val hasResult = hasScanned || duplicateGroups.isNotEmpty()
    if (error != null) {
        return DuplicateScanUiState.Error(
            message = error,
            failedAt = now,
            previousResult = if (hasResult) {
                DuplicateScanUiState.Result(
                    groups = duplicateGroups,
                    producedAt = resultProducedAt,
                    isStale = isStaleResult(resultProducedAt, attemptStartedAt),
                )
            } else {
                null
            },
        )
    }

    if (hasResult) {
        return DuplicateScanUiState.Result(
            groups = duplicateGroups,
            producedAt = resultProducedAt,
            isStale = isStaleResult(resultProducedAt, attemptStartedAt),
        )
    }

    return DuplicateScanUiState.Idle
}

/** 结果 / 失败时间的展示格式。 */
private val RESULT_TIMESTAMP_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

/** 结果时间未知时的占位文案。 */
const val UNKNOWN_TIMESTAMP_TEXT: String = "时间未知"

/**
 * 把结果产生时间格式化成「yyyy-MM-dd HH:mm」；时间为 null 时返回「时间未知」。
 */
fun formatResultTimestamp(at: LocalDateTime?): String =
    at?.format(RESULT_TIMESTAMP_FORMATTER) ?: UNKNOWN_TIMESTAMP_TEXT
