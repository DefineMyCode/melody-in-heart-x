package cn.com.dcsgo.mihx.feature.playlist

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.MyLocation

import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import cn.com.dcsgo.mihx.core.model.Playlist
import cn.com.dcsgo.mihx.core.model.Song
import cn.com.dcsgo.mihx.core.model.SongInfo
import cn.com.dcsgo.mihx.domain.model.SongSortMode
import cn.com.dcsgo.mihx.ui.components.BatchAddToPlaylistDialog
import cn.com.dcsgo.mihx.ui.components.SingleSongAddToPlaylistDialog
import cn.com.dcsgo.mihx.ui.components.SongInfoDialog
import cn.com.dcsgo.mihx.ui.components.loadSongInfoSafely
import cn.com.dcsgo.mihx.ui.components.locateHighlightFlash
import cn.com.dcsgo.mihx.ui.components.rememberLocateHighlightState
import kotlinx.coroutines.launch

/**
 * 本地音乐管理视图
 *
 * 提供本地歌曲的搜索、多选、添加歌单、删除、信息查看和文件管理入口。
 * 多选 / 搜索 / 添加到歌单逻辑与组件由 [SongSelectionController] / [SongListActionBar] /
 * [SongSearchField] / [SongItem] 提供，与详情页共用。
 */
@Composable
fun LocalMusicManagementView(
    songs: List<Song>,
    playlists: List<Playlist>,
    currentSong: Song? = null,
    isPlaying: Boolean = false,
    isImporting: Boolean = false,
    importProgress: Int = 0,
    importTotal: Int = 0,
    sortMode: SongSortMode = SongSortMode.IMPORT_ORDER,
    sortAscending: Boolean = true,
    playCounts: Map<Int, Int> = emptyMap(),
    lastPlayedAt: Map<Int, Long> = emptyMap(),
    onSortModeSelected: (SongSortMode) -> Unit = {},
    onSortDirectionToggled: () -> Unit = {},
    onAddFolderClick: () -> Unit,
    onSongClick: (Song) -> Unit = {},
    onAddSongsToPlaylist: (List<Song>, Playlist) -> Unit = { _, _ -> },
    onDeleteSong: (Song) -> Unit = {},
    onCreatePlaylist: (String) -> Playlist? = { _ -> null },
    onShowVersionManagement: () -> Unit = {},
    onShowQuickSkipSongs: () -> Unit = {},
    onShowStorageStats: () -> Unit = {},
    loadSongInfo: suspend (Song) -> SongInfo? = { null },
) {
    // 只显示有本地 URI 的歌曲（用户真正导入的文件）
    val localSongs = remember(songs) { songs.filter { it.uri != null } }

    // ── 排序状态（由调用方传入持久化值） ──
    // 指纹键：Map 每次刷新都是新实例，直接放 remember 键会无谓重排全列表；
    // 改用内容摘要做失效键，内容不变则复用上次排序结果。
    val playCountsKey = remember(playCounts) { playCounts.entries.sortedBy { it.key }.hashCode() }
    val lastPlayedKey = remember(lastPlayedAt) { lastPlayedAt.entries.sortedBy { it.key }.hashCode() }
    val displaySortedSongs = remember(localSongs, sortMode, sortAscending, playCountsKey, lastPlayedKey) {
        SongSorter.sort(localSongs, sortMode, sortAscending, playCounts, lastPlayedAt)
    }

    // ── 搜索 / 多选状态 ──
    val selection = rememberSongSelectionController()
    BackHandler(enabled = selection.isSelectMode) { selection.exitSelectMode() }

    // ── Dialog 状态 ──
    var showAddToPlaylistDialog by remember { mutableStateOf(false) }
    var songForSinglePlaylist: Song? by remember { mutableStateOf(null) }
    var songForInfo: Song? by remember { mutableStateOf(null) }
    var songInfo by remember { mutableStateOf<SongInfo?>(null) }
    var songForDelete: Song? by remember { mutableStateOf(null) }

    // 搜索过滤 + 选中派生
    val displaySongs = selection.filterSongs(displaySortedSongs)
    // 多选作用域 = 当前可见（过滤后）列表：计数与批量操作同源（R-46）
    val effectiveSelectedSongs = selection.effectiveSelectedSongs(displaySongs)
    val effectiveSelectedCount = selection.effectiveSelectedCount(displaySongs)
    val isAllSelected = selection.isAllSelected(displaySongs)

    // ── Dialog 渲染 ──
    if (showAddToPlaylistDialog && effectiveSelectedSongs.isNotEmpty()) {
        BatchAddToPlaylistDialog(
            songs = effectiveSelectedSongs,
            playlists = playlists,
            onDismiss = { showAddToPlaylistDialog = false },
            onSelectPlaylist = { playlist ->
                onAddSongsToPlaylist(effectiveSelectedSongs, playlist)
                showAddToPlaylistDialog = false
                selection.exitSelectMode()
            },
            onCreatePlaylist = onCreatePlaylist
        )
    }

    val singleSong = songForSinglePlaylist
    if (singleSong != null) {
        SingleSongAddToPlaylistDialog(
            song = singleSong,
            playlists = playlists,
            onDismiss = { songForSinglePlaylist = null },
            onSelectPlaylist = { playlist ->
                onAddSongsToPlaylist(listOf(singleSong), playlist)
                songForSinglePlaylist = null
            },
            onCreatePlaylist = onCreatePlaylist
        )
    }

    val infoSong = songForInfo
    LaunchedEffect(infoSong) {
        // 切换歌曲时先清空，避免用新歌标题配旧元数据
        songInfo = null
        val uri = infoSong?.uri
        if (uri != null) {
            songInfo = loadSongInfoSafely(loadSongInfo, infoSong)
        }
    }
    val currentSongInfo = songInfo
    if (infoSong != null && currentSongInfo != null) {
        SongInfoDialog(
            song = infoSong,
            songInfo = currentSongInfo,
            onDismiss = { songForInfo = null; songInfo = null }
        )
    }

    val deleteSong = songForDelete
    if (deleteSong != null) {
        DeleteSongConfirmDialog(
            song = deleteSong,
            onDismiss = { songForDelete = null },
            onConfirm = {
                onDeleteSong(deleteSong)
                songForDelete = null
            }
        )
    }

    // ── 滚动状态 ──
    val listState = rememberLazyListState()
    val coroutineScope = rememberCoroutineScope()
    val locateHighlight = rememberLocateHighlightState()

    // 计算当前播放歌曲在列表中的索引
    // key 的顺序：file_mgmt(0), local_header(1), [search_box(2)], song_0, song_1, ...
    val currentSongIndexInList by remember(currentSong, displaySongs, selection.isSearching) {
        derivedStateOf {
            if (currentSong == null) -1
            else {
                val posInDisplay = displaySongs.indexOfFirst { it.id == currentSong.id }
                if (posInDisplay < 0) -1
                else {
                    val headerCount = if (selection.isSearching) 3 else 2
                    headerCount + posInDisplay
                }
            }
        }
    }

    val canLocate by remember(currentSongIndexInList) {
        derivedStateOf { currentSongIndexInList >= 0 }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface),
    ) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 16.dp, end = 16.dp, top = 8.dp,
                // 右下角有两个 FAB（回到顶部 + 定位）：非多选时留 116dp，
                // 多选时 FAB 上移 88dp，再叠加多选栏高度
                bottom = when {
                    selection.isSelectMode -> 196.dp
                    canLocate -> 116.dp
                    else -> 72.dp
                }
            ),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // 文件管理区域
            item(key = "file_mgmt", contentType = "header") {
                FileManagementSection(
                    isImporting = isImporting,
                    importProgress = importProgress,
                    importTotal = importTotal,
                    onAddFolderClick = onAddFolderClick,
                    onVersionManagementClick = onShowVersionManagement,
                    onQuickSkipSongsClick = onShowQuickSkipSongs,
                    onStorageStatsClick = onShowStorageStats
                )
            }

            // 本地音乐标题 + 操作按钮
            item(key = "local_header", contentType = "header") {
                var showSortMenu by remember { mutableStateOf(false) }
                // ⚠️ 必须是 Column：SongListActionBar 会发射「第一行 + 多选时第二行」两个顶层节点，
                // 若用 Box(非堆叠)两行会重叠(2026-10-02 修:全选压住'本地音乐'/排序与'已选N首'叠一起)。
                Column {
                    SongListActionBar(
                        title = "本地音乐",
                        totalCount = localSongs.size,
                        displayCount = displaySongs.size,
                        isSearching = selection.isSearching,
                        isSelectMode = selection.isSelectMode,
                        isAllSelected = isAllSelected,
                        selectedCount = effectiveSelectedCount,
                        canSelect = localSongs.isNotEmpty(),
                        onToggleSearch = selection::toggleSearch,
                        onToggleSelectMode = selection::toggleSelectMode,
                        onSelectAll = { selection.setAllSelected(displaySongs) },
                        trailingContent = {
                            IconButton(onClick = { showSortMenu = !showSortMenu }) {
                                Icon(
                                    painter = painterResource(R.drawable.sort_24),
                                    contentDescription = "排序",
                                    modifier = Modifier.size(20.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        },
                    )
                    SortModeDropdownMenu(
                        expanded = showSortMenu,
                        currentMode = sortMode,
                        ascending = sortAscending,
                        onDismiss = { showSortMenu = false },
                        onModeSelected = { mode ->
                            showSortMenu = false
                            onSortModeSelected(mode)
                        },
                        onDirectionToggled = {
                            showSortMenu = false
                            onSortDirectionToggled()
                        },
                    )
                }
            }

            // 搜索框
            if (selection.isSearching) {
                item(key = "search_box", contentType = "header") {
                    SongSearchField(
                        query = selection.searchQuery,
                        onQueryChange = selection::onSearchQueryChange,
                    )
                }
            }

            if (localSongs.isEmpty()) {
                item(key = "empty_hint", contentType = "footer") {
                    EmptyMusicHint()
                }
            } else if (displaySongs.isEmpty()) {
                item(key = "search_empty", contentType = "footer") {
                    SearchEmptyHint(searchQuery = selection.searchQuery)
                }
            } else {
                items(
                    items = displaySongs,
                    key = { "song_${it.id}" },
                    contentType = { "song_item" }
                ) { song ->
                    val isSelected = selection.isSelected(song.id)
                    SongItem(
                        song = song,
                        isCurrentPlaying = isPlaying && currentSong?.id == song.id,
                        showDuration = true,
                        isSelectMode = selection.isSelectMode,
                        isSelected = isSelected,
                        modifier = Modifier.locateHighlightFlash(song.id, locateHighlight),
                        onSongClick = {
                            if (selection.isSelectMode) {
                                selection.toggleSelected(song.id)
                            } else {
                                onSongClick(song)
                            }
                        },
                        menuActions = listOf(
                            SongItemAction(
                                label = "歌曲信息",
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Default.Info,
                                        contentDescription = "歌曲信息",
                                        modifier = Modifier.size(18.dp),
                                    )
                                },
                                onClick = { songForInfo = song },
                            ),
                            SongItemAction(
                                label = "添加到歌单",
                                leadingIcon = {
                                    Icon(
                                        painter = painterResource(R.drawable.list_alt_add_24),
                                        contentDescription = "添加到歌单",
                                        modifier = Modifier.size(18.dp),
                                    )
                                },
                                onClick = { songForSinglePlaylist = song },
                            ),
                            SongItemAction(
                                label = "删除",
                                destructive = true,
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Default.Delete,
                                        contentDescription = "删除",
                                        modifier = Modifier.size(18.dp),
                                        tint = MaterialTheme.colorScheme.error,
                                    )
                                },
                                onClick = { songForDelete = song },
                            ),
                        ),
                    )
                }
            }
        }

        // ── 底部悬浮按钮（回到顶部 + 快速定位） ──
        Column(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(
                    end = 16.dp,
                    bottom = if (selection.isSelectMode && effectiveSelectedCount > 0) 88.dp else 16.dp
                ),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // 回到顶部 FAB
            AnimatedVisibility(
                visible = localSongs.isNotEmpty(),
                enter = slideInVertically(initialOffsetY = { it }),
                exit = slideOutVertically(targetOffsetY = { it }),
            ) {
                SmallFloatingActionButton(
                    onClick = {
                        coroutineScope.launch {
                            listState.animateScrollToItem(0)
                        }
                    },
                    // 与「定位到当前播放」按钮同规格：40dp + primaryContainer + 20dp 图标
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.primary
                ) {
                    Icon(
                        imageVector = Icons.Default.KeyboardArrowUp,
                        contentDescription = "回到顶部",
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            // 快速定位 FAB
            AnimatedVisibility(
                visible = canLocate,
                enter = slideInVertically(initialOffsetY = { it }),
                exit = slideOutVertically(targetOffsetY = { it }),
            ) {
                SmallFloatingActionButton(
                    onClick = {
                        locateHighlight.trigger(currentSong?.id)
                        coroutineScope.launch {
                            listState.animateScrollToItem(currentSongIndexInList)
                        }
                    },
                    // 与多版本管理页的定位按钮统一：40dp + primaryContainer 底 + 20dp 图标
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.primary
                ) {
                    Icon(
                        imageVector = Icons.Default.MyLocation,
                        contentDescription = "定位到当前播放",
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }

        // ── 底部多选操作栏 ──
        AnimatedVisibility(
            visible = selection.isSelectMode && effectiveSelectedCount > 0,
            enter = slideInVertically(initialOffsetY = { it }),
            exit = slideOutVertically(targetOffsetY = { it }),
            modifier = Modifier.align(Alignment.BottomCenter)
        ) {
            SurfaceBar(
                selectedCount = effectiveSelectedCount,
                selectedDurationMs = effectiveSelectedSongs.sumOf { it.durationMs },
                onAddToPlaylist = { showAddToPlaylistDialog = true },
                onClear = selection::exitSelectMode
            )
        }
    }
}
