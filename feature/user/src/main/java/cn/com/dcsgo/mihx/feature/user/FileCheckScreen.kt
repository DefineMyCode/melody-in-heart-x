package cn.com.dcsgo.mihx.feature.user

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cn.com.dcsgo.mihx.domain.model.DuplicateSongGroup
import cn.com.dcsgo.mihx.domain.model.FileCheckMode
import cn.com.dcsgo.mihx.domain.model.LocalFileValidationResult
import java.time.LocalDateTime

/**
 * 本地歌曲文件校验结果页（显式状态模型，R-50）。
 *
 * 校验在后台运行，不暂停播放；本页可在任意时刻进入查看进度或结果，
 * 直到用户「确认完成」清除结果。
 *
 * 校验 / 去重失败时旧结果会原样留在页面上，用户容易把上一次的结果当成本次的结果。
 * 这里把状态显式建模为 进行中 / 结果（带产生时间）/ 失败：
 * 失败时给出原因与重试入口，旧结果标注为旧结果并显示它产生的时间。
 *
 * @param state          校验状态（空闲 / 进行中 / 结果 / 失败）
 * @param duplicateState 重复扫描状态（与文件校验相互独立）
 * @param onBack         返回
 * @param onRunValidation 启动校验（快速 / 深度由 UI 按钮决定）
 * @param onAcknowledge  确认结果完成（清除结果并返回）
 * @param onScanDuplicates 启动重复扫描
 * @param onDeduplicateAll 一键清理全部重复
 * @param onOpenDetail   打开重复文件详情页
 * @param onRetryValidation 校验失败后的重试（默认重新跑一次快速校验）
 * @param onRetryDuplicateScan 重复扫描失败后的重试（默认重新扫描）
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FileCheckScreen(
    state: FileCheckUiState,
    duplicateState: DuplicateScanUiState,
    onBack: () -> Unit,
    onRunValidation: (FileCheckMode) -> Unit,
    onAcknowledge: () -> Unit,
    onScanDuplicates: () -> Unit = {},
    onDeduplicateAll: () -> Unit = {},
    onOpenDetail: () -> Unit = {},
    onRetryValidation: () -> Unit = { onRunValidation(FileCheckMode.QUICK) },
    onRetryDuplicateScan: () -> Unit = onScanDuplicates,
) {
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "文件校验",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "返回",
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                ),
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            when (state) {
                FileCheckUiState.Idle -> IdleContent(onRunValidation = onRunValidation)
                FileCheckUiState.InProgress -> ValidatingContent()
                is FileCheckUiState.Result -> ResultContent(
                    result = state.result,
                    producedAt = state.producedAt,
                    isStale = state.isStale,
                    onRerun = onRunValidation,
                    onAcknowledge = onAcknowledge,
                )
                is FileCheckUiState.Error -> ErrorContent(
                    message = state.message,
                    failedAt = state.failedAt,
                    previousResult = state.previousResult,
                    onRetry = onRetryValidation,
                    onRerun = onRunValidation,
                )
            }

            // ── 重复文件去重区块（独立于文件校验） ──
            Spacer(modifier = Modifier.height(28.dp))
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Spacer(modifier = Modifier.height(20.dp))
            DuplicateContent(
                state = duplicateState,
                onScan = onScanDuplicates,
                onDeduplicateAll = onDeduplicateAll,
                onOpenDetail = onOpenDetail,
                onRetry = onRetryDuplicateScan,
            )
        }
    }
}

/**
 * 过渡兼容入口（R-50）：把旧的散装参数映射为显式状态模型。
 *
 * 仅供尚未改造的 [FileCheckRoute] 使用；新代码请直接调用接受
 * [FileCheckUiState] / [DuplicateScanUiState] 的重载。
 */
@Composable
fun FileCheckScreen(
    validationResult: LocalFileValidationResult?,
    isValidating: Boolean,
    duplicateGroups: List<DuplicateSongGroup>,
    isScanningDuplicates: Boolean,
    hasScannedDuplicates: Boolean,
    onBack: () -> Unit,
    onRunValidation: (FileCheckMode) -> Unit,
    onAcknowledge: () -> Unit,
    onScanDuplicates: () -> Unit = {},
    onDeduplicateAll: () -> Unit = {},
    onOpenDetail: () -> Unit = {},
) {
    FileCheckScreen(
        state = fileCheckUiStateOf(
            validationResult = validationResult,
            isValidating = isValidating,
        ),
        duplicateState = duplicateScanUiStateOf(
            duplicateGroups = duplicateGroups,
            isScanning = isScanningDuplicates,
            hasScanned = hasScannedDuplicates,
        ),
        onBack = onBack,
        onRunValidation = onRunValidation,
        onAcknowledge = onAcknowledge,
        onScanDuplicates = onScanDuplicates,
        onDeduplicateAll = onDeduplicateAll,
        onOpenDetail = onOpenDetail,
    )
}

@Composable
private fun ValidatingContent() {
    Spacer(modifier = Modifier.height(48.dp))
    CircularProgressIndicator(
        modifier = Modifier.size(44.dp),
        strokeWidth = 3.dp,
    )
    Spacer(modifier = Modifier.height(20.dp))
    Text(
        text = "正在后台校验本地歌曲文件…",
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Bold,
        textAlign = TextAlign.Center,
    )
    Spacer(modifier = Modifier.height(8.dp))
    Text(
        text = "校验在后台运行，不会暂停播放；可继续听歌或浏览其它页面，完成后回到本页即可查看结果。",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Start,
    )
}

@Composable
private fun IdleContent(onRunValidation: (FileCheckMode) -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(18.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = "校验本地歌曲文件",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "扫描每首歌曲对应的本地文件是否存在，并检查与数据库是否一致。\n文件已缺失（如被外部删除）的歌曲将从曲库与歌单中移除，\n同时清理播放统计、秒切、播放事件等关联数据。\n\n快速校验还会按文件指纹（大小+修改时间）预筛，重新提取有变化歌曲的元数据（歌手/专辑/封面），歌曲的播放统计与情绪标记保留。\n深度校验则对全部歌曲重新提取元数据，耗时更长。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth(),
                textAlign = TextAlign.Start,
            )
            Spacer(modifier = Modifier.height(20.dp))
            Button(
                onClick = { onRunValidation(FileCheckMode.QUICK) },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("快速校验")
            }
            Spacer(modifier = Modifier.height(10.dp))
            OutlinedButton(
                onClick = { onRunValidation(FileCheckMode.DEEP) },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("深度校验（全库重新读取元数据）")
            }
        }
    }
}

@Composable
private fun ResultContent(
    result: LocalFileValidationResult,
    producedAt: LocalDateTime?,
    isStale: Boolean,
    onRerun: (FileCheckMode) -> Unit,
    onAcknowledge: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(64.dp),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = if (result.hasMissingFiles) Icons.Default.WarningAmber else Icons.Default.CheckCircle,
            contentDescription = null,
            modifier = Modifier.size(64.dp),
            tint = if (result.hasMissingFiles) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.primaryContainer
            },
        )
    }
    Spacer(modifier = Modifier.height(16.dp))
    Text(
        text = if (result.hasMissingFiles) "校验完成，发现失效文件" else "校验完成，数据一致",
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Bold,
    )
    Spacer(modifier = Modifier.height(4.dp))
    Text(
        text = "产生时间：${formatResultTimestamp(producedAt)}",
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    if (isStale) {
        Spacer(modifier = Modifier.height(10.dp))
        StaleNotice(text = "这是上一次校验留下的旧结果（本次校验没有产出新结果），请重新校验后再看。")
    }
    Spacer(modifier = Modifier.height(20.dp))

    ValidationSummaryCard(result = result)

    Spacer(modifier = Modifier.height(28.dp))
    Button(
        onClick = onAcknowledge,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text("确认完成")
    }
    Spacer(modifier = Modifier.height(10.dp))
    OutlinedButton(
        onClick = { onRerun(FileCheckMode.QUICK) },
        modifier = Modifier.fillMaxWidth(),
    ) {
        Icon(
            imageVector = Icons.Default.Refresh,
            contentDescription = null,
            modifier = Modifier.size(16.dp),
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text("重新快速校验")
    }
    Spacer(modifier = Modifier.height(10.dp))
    OutlinedButton(
        onClick = { onRerun(FileCheckMode.DEEP) },
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text("深度校验（全库重新读取元数据）")
    }
}

/** 校验结果摘要卡（结果态与失败态里的旧结果共用）。 */
@Composable
private fun ValidationSummaryCard(result: LocalFileValidationResult) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface,
        ),
    ) {
        Column(modifier = Modifier.padding(18.dp)) {
            ResultRow(label = "扫描歌曲", value = "${result.totalSongs} 首")
            ResultRow(label = "文件缺失", value = "${result.missingCount} 首", emphasized = result.hasMissingFiles)
            ResultRow(label = "歌单引用清理", value = "${result.removedPlaylistRefs} 处")
            if (result.hasMetadataUpdates) {
                ResultRow(
                    label = "元数据更新",
                    value = "${result.metadataUpdatedCount} 首",
                    emphasized = true,
                )
            }
            if (result.hasMissingFiles) {
                ResultRow(label = "关联数据清理", value = "播放统计 / 秒切 / 播放事件")
            }
        }
    }
}

/**
 * 校验失败态：错误原因 + 失败时间 + 重试入口。
 *
 * 若上一次的结果还留在页面上，必须标注为旧结果并给出它产生的时间，
 * 否则用户会把旧结果当成本次结果（R-50）。
 */
@Composable
private fun ErrorContent(
    message: String,
    failedAt: LocalDateTime?,
    previousResult: FileCheckUiState.Result?,
    onRetry: () -> Unit,
    onRerun: (FileCheckMode) -> Unit,
) {
    Box(
        modifier = Modifier
            .size(64.dp),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = Icons.Default.WarningAmber,
            contentDescription = null,
            modifier = Modifier.size(64.dp),
            tint = MaterialTheme.colorScheme.error,
        )
    }
    Spacer(modifier = Modifier.height(16.dp))
    Text(
        text = "校验失败",
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.error,
    )
    Spacer(modifier = Modifier.height(8.dp))
    Text(
        text = message,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
    )
    Spacer(modifier = Modifier.height(4.dp))
    Text(
        text = "失败时间：${formatResultTimestamp(failedAt)}",
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Spacer(modifier = Modifier.height(20.dp))
    Button(
        onClick = onRetry,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text("重试（快速校验）")
    }
    Spacer(modifier = Modifier.height(10.dp))
    OutlinedButton(
        onClick = { onRerun(FileCheckMode.DEEP) },
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text("深度校验（全库重新读取元数据）")
    }

    if (previousResult != null) {
        Spacer(modifier = Modifier.height(24.dp))
        StaleNotice(
            text = "下面是上一次校验留下的旧结果（产生于 ${formatResultTimestamp(previousResult.producedAt)}），" +
                "不代表本次校验结果。",
        )
        Spacer(modifier = Modifier.height(10.dp))
        ValidationSummaryCard(result = previousResult.result)
    }
}

/** 旧结果提示条：明确告诉用户屏幕上这份结果是上一次留下的。 */
@Composable
private fun StaleNotice(text: String) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer,
        ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Default.WarningAmber,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = MaterialTheme.colorScheme.onSecondaryContainer,
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = text,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
        }
    }
}

@Composable
private fun ResultRow(label: String, value: String, emphasized: Boolean = false) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Bold,
            color = if (emphasized) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
        )
    }
}

/** 重复分组概述卡：展示发现组数与可清理记录数，完整列表进详情页。 */
@Composable
private fun DuplicateSummaryCard(
    groups: List<DuplicateSongGroup>,
    onOpenDetail: () -> Unit,
) {
    val groupCount = groups.size
    val dupCount = groups.sumOf { it.duplicates.size }
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpenDetail),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer,
        ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "$groupCount",
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.ExtraBold,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
            Spacer(modifier = Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "发现重复的歌曲",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = "共 $groupCount 组 · 清理后将移除 $dupCount 条重复记录",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.7f),
                )
            }
            Spacer(modifier = Modifier.width(10.dp))
            Text(
                text = "查看详情",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

/** 重复文件去重区块：扫描曲库中真实路径相同的重复歌曲，一键清理。 */
@Composable
private fun DuplicateContent(
    state: DuplicateScanUiState,
    onScan: () -> Unit,
    onDeduplicateAll: () -> Unit,
    onOpenDetail: () -> Unit,
    onRetry: () -> Unit,
) {
    // m-8（评审 2026-10-15）：一键清理属于破坏性批量操作（副本的播放统计/秒切标记会被清除），
    // 先弹确认对话框再执行，防止误触。
    var showDeduplicateConfirm by remember { mutableStateOf(false) }
    val dupCount = ((state as? DuplicateScanUiState.Result)?.groups ?: emptyList())
        .sumOf { it.duplicates.size }

    if (showDeduplicateConfirm) {
        AlertDialog(
            onDismissRequest = { showDeduplicateConfirm = false },
            title = { Text("确认清理全部重复？") },
            text = {
                Text(
                    text = "将移除 $dupCount 条重复记录（每组保留一条），" +
                        "被移除记录的播放统计与秒切标记会一并清除。\n\n" +
                        "此操作仅删除数据库中的重复条目，不会删除任何音乐文件。",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showDeduplicateConfirm = false
                    onDeduplicateAll()
                }) {
                    Text("清理", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeduplicateConfirm = false }) {
                    Text("取消")
                }
            },
        )
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
        ),
    ) {
        Column(modifier = Modifier.padding(18.dp)) {
            Text(
                text = "重复文件清理",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "同一首歌曲因从不同文件夹（父目录/子目录）重复导入，可能出现多条重复记录。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(10.dp))
            DuplicateSafeNote()
            Spacer(modifier = Modifier.height(14.dp))

            when (state) {
                DuplicateScanUiState.InProgress -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.dp,
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(
                            text = "正在扫描重复…",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                DuplicateScanUiState.Idle -> {
                    // 尚未扫描：显示扫描按钮
                    OutlinedButton(
                        onClick = onScan,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Search,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("扫描重复歌曲")
                    }
                }
                is DuplicateScanUiState.Error -> {
                    // 扫描失败：给出原因与重试入口；旧结果必须标注（R-50）
                    Text(
                        text = state.message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "失败时间：${formatResultTimestamp(state.failedAt)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    OutlinedButton(
                        onClick = onRetry,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("重新扫描")
                    }
                    val previous = state.previousResult
                    if (previous != null) {
                        Spacer(modifier = Modifier.height(12.dp))
                        StaleNotice(
                            text = "下面是上一次扫描留下的旧结果（产生于 ${formatResultTimestamp(previous.producedAt)}）。",
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        DuplicateSummaryCard(groups = previous.groups, onOpenDetail = onOpenDetail)
                    }
                }
                is DuplicateScanUiState.Result -> {
                    if (state.isStale) {
                        StaleNotice(text = "这是上一次扫描留下的旧结果（本次扫描没有产出新结果），请重新扫描。")
                        Spacer(modifier = Modifier.height(10.dp))
                    }
                    if (state.groups.isEmpty()) {
                        // 已扫描但未发现重复：给明确结果，避免用户以为功能没执行
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = Icons.Default.CheckCircle,
                                contentDescription = null,
                                modifier = Modifier.size(20.dp),
                                tint = MaterialTheme.colorScheme.primary,
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Text(
                                text = "未发现重复文件，曲库干净",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(modifier = Modifier.height(10.dp))
                        OutlinedButton(
                            onClick = onScan,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("重新扫描")
                        }
                    } else {
                        // 概述卡：展示发现组数与可清理记录数，完整列表进详情页
                        DuplicateSummaryCard(groups = state.groups, onOpenDetail = onOpenDetail)
                        Spacer(modifier = Modifier.height(10.dp))
                        OutlinedButton(
                            onClick = onScan,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("重新扫描")
                        }
                        Spacer(modifier = Modifier.height(10.dp))
                        Button(
                            onClick = { showDeduplicateConfirm = true },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Icon(
                                imageVector = Icons.Default.DeleteSweep,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("一键清理全部重复（移除 $dupCount 条）")
                        }
                    }
                }
            }
        }
    }
}

/** “仅删除数据库中的重复数据，不删除音乐文件” 提示条。 */
@Composable
private fun DuplicateSafeNote() {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
        ),
    ) {
        Text(
            text = "仅删除数据库中的重复数据 · 不会删除任何音乐文件",
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
