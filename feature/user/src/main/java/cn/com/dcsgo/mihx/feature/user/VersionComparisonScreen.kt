package cn.com.dcsgo.mihx.feature.user

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cn.com.dcsgo.mihx.core.model.Song
import cn.com.dcsgo.mihx.core.model.SongInfo
import cn.com.dcsgo.mihx.domain.playback.SongVersionComparer
import cn.com.dcsgo.mihx.ui.components.loadSongInfoSafely

// ─────────────────────────────────────────────────────────────────
// 版本对比页容器：基准切换 + 差异总览 + 规格表 + 文件路径 + A/B 聆听
//
// 本文件只负责状态编排与区块拼装，具体区块分别位于：
// - [ComparisonActionBar]     → VersionComparisonActionBar.kt（播放控制）
// - [ReferenceStripSection]   → VersionReferenceStrip.kt（版本横滑条）
// - [DiffSummaryCard]/[CommonInfoCard] → VersionComparisonSummary.kt（差异总览）
// - [ComparisonTableCard]     → VersionComparisonTable.kt（规格差异表）
// - [FilePathCard]            → VersionFilePathCard.kt（文件路径）
// ─────────────────────────────────────────────────────────────────

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VersionComparisonScreen(
    songs: List<Song>,
    allSongs: List<Song>,
    currentSong: Song?,
    isPlaying: Boolean,
    currentPositionMs: Long,
    durationMs: Long,
    onBack: () -> Unit,
    /** 播放某个版本；第二个参数是**当前展示顺序**的版本列表（R-59）。 */
    onPlayVersion: (Song, List<Song>) -> Unit,
    onSeekTo: (Long) -> Unit,
    onDeleteSong: (Song) -> Unit,
    onDetachVersion: (Song) -> Unit,
    onReassignVersion: (song: Song, targetSong: Song) -> Unit,
    /** 上一组/下一组 groupKey；null = 已在开头/末尾 */
    previousGroupKey: String? = null,
    nextGroupKey: String? = null,
    onNavigateGroup: (groupKey: String) -> Unit = {},
    loadSongInfo: suspend (Song) -> SongInfo? = { null },
) {
    // ── 各版本完整元数据（文件路径 + 比特率，与「查看歌曲详情」同源） ──
    var versionInfos by remember { mutableStateOf<Map<Int, SongInfo>>(emptyMap()) }
    // 元数据是否已加载完；用于把“一直加载中”区分为“加载完成但无数据/失败”。
    var loadFinished by remember(songs) { mutableStateOf(false) }
    LaunchedEffect(songs) {
        loadFinished = false
        val loaded = buildMap {
            songs.forEach { song ->
                song.uri?.let {
                    loadSongInfoSafely(loadSongInfo, song)?.let { info -> put(song.id, info) }
                }
            }
        }
        versionInfos = loaded
        loadFinished = true
    }

    val comparison = remember(songs, versionInfos) {
        SongVersionComparer.compare(
            songs,
            bitRateOf = { song ->
                versionInfos[song.id]?.bitRate
                    ?.takeIf { it.isNotBlank() && it != "未知" }
                    .orEmpty()
            },
            fileSizeOf = { song ->
                versionInfos[song.id]?.fileSize
                    ?.takeIf { it.isNotBlank() && it != "未知" }
                    .orEmpty()
            },
        )
    }
    // 仅在歌曲列表变化时重置对比基准；元数据异步回填不应重置用户手动选择
    var referenceIndex by remember(songs) { mutableStateOf(comparison.recommendedIndex) }
    // 用户一旦手动选过基准，就不再被“推荐索引异步回填”覆盖；
    // 未手动选择时，metadata 加载后推荐变化要同步过来（否则首屏推荐/已选不一致）。
    var userPickedReference by remember(songs) { mutableStateOf(false) }
    LaunchedEffect(comparison.recommendedIndex) {
        if (!userPickedReference) referenceIndex = comparison.recommendedIndex
    }
    var showCommon by remember { mutableStateOf(false) }

    // ── 删除确认 ──
    var songToDelete: Song? by remember { mutableStateOf(null) }
    songToDelete?.let { song ->
        DeleteVersionConfirmDialog(
            song = song,
            onDismiss = { songToDelete = null },
            onConfirm = {
                onDeleteSong(song)
                songToDelete = null
            },
        )
    }

    // ── 关联选择 ──
    var songToReassign: Song? by remember { mutableStateOf(null) }
    songToReassign?.let { song ->
        ReassignVersionDialog(
            song = song,
            allSongs = allSongs,
            onDismiss = { songToReassign = null },
            onConfirm = { targetSong ->
                onReassignVersion(song, targetSong)
                songToReassign = null
            },

        )
    }

    if (comparison.isEmpty) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background),
            contentAlignment = Alignment.Center,
        ) {
            androidx.compose.foundation.layout.Column(
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = "没有可对比的版本",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                androidx.compose.material3.TextButton(onClick = onBack) {
                    Text("返回")
                }
            }
        }
        return
    }

    val referenceSong = comparison.versions[referenceIndex].song

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = "版本对比",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = "${referenceSong.title} · ${referenceSong.artist} · ${comparison.versions.size} 版",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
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
        bottomBar = {
            ComparisonActionBar(
                currentPositionMs = currentPositionMs,
                durationMs = durationMs,
                seekEnabled = canSeekInVersionComparison(currentSong?.id, songs.map { it.id }),
                onSeekTo = onSeekTo,
                // R-59：队列上下文用**当前展示顺序**
                onPlayReference = { onPlayVersion(referenceSong, comparison.versions.map { it.song }) },
            )
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(bottom = 16.dp),
            ) {
                ReferenceStripSection(
                    comparison = comparison,
                    referenceIndex = referenceIndex,
                    currentSong = currentSong,
                    isPlaying = isPlaying,
                    onSelectReference = { userPickedReference = true; referenceIndex = it },
                    onDelete = { songToDelete = it },
                )

                DiffSummaryCard(
                    comparison = comparison,
                    referenceIndex = referenceIndex,
                )

                CommonInfoCard(
                    commonFields = comparison.commonFields,
                    expanded = showCommon,
                    onToggle = { showCommon = !showCommon },
                )

                ComparisonTableCard(
                    comparison = comparison,
                    referenceIndex = referenceIndex,
                    onSelectReference = { userPickedReference = true; referenceIndex = it },
                )

                FilePathCard(
                    versions = comparison.versions,
                    songInfos = versionInfos,
                    loadFinished = loadFinished,
                    referenceIndex = referenceIndex,
                    onSelectReference = { userPickedReference = true; referenceIndex = it },
                    onDelete = { songToDelete = it },
                    onDetach = { onDetachVersion(it) },
                    onReassign = { songToReassign = it },
                )
            }

            // 上一组 / 下一组：两侧垂直居中；到开头/末尾置灰不可点
            GroupNavigationButton(
                enabled = previousGroupKey != null,
                description = "上一组",
                icon = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .padding(start = 8.dp),
                onClick = { previousGroupKey?.let(onNavigateGroup) },
            )
            GroupNavigationButton(
                enabled = nextGroupKey != null,
                description = "下一组",
                icon = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .padding(end = 8.dp),
                onClick = { nextGroupKey?.let(onNavigateGroup) },
            )
        }
    }
}

/**
 * 版本组切换按钮：40dp 圆形 tonal 按钮，禁用时自动置灰。
 */
@Composable
private fun GroupNavigationButton(
    enabled: Boolean,
    description: String,
    icon: ImageVector,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    FilledTonalIconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier,
        colors = IconButtonDefaults.filledTonalIconButtonColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.primary,
            disabledContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
            disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
        ),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = description,
            modifier = Modifier.size(20.dp),
        )
    }
}
