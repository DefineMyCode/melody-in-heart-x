package cn.com.dcsgo.mihx.app

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.navArgument
import cn.com.dcsgo.mihx.app.permissions.PermissionCoordinator
import cn.com.dcsgo.mihx.app.player.NowPlayingSurface
import cn.com.dcsgo.mihx.app.player.SongPlaybackStrategy
import cn.com.dcsgo.mihx.app.player.playWith
import cn.com.dcsgo.mihx.app.shell.AppShell
import cn.com.dcsgo.mihx.app.shell.AppTab
import cn.com.dcsgo.mihx.app.shell.SkinSwitcherRoute
import cn.com.dcsgo.mihx.app.shell.indexOfRoute
import cn.com.dcsgo.mihx.app.playlist.PlaylistResumeViewModel
import cn.com.dcsgo.mihx.core.model.Lyrics
import cn.com.dcsgo.mihx.core.model.LocalMusicStorageStats
import cn.com.dcsgo.mihx.core.model.Song
import cn.com.dcsgo.mihx.core.model.SongInfo
import cn.com.dcsgo.mihx.core.model.ThemeMode
import cn.com.dcsgo.mihx.core.model.ThemeVariant
import cn.com.dcsgo.mihx.core.model.ScreenOrientationMode
import cn.com.dcsgo.mihx.domain.repository.ListeningFootprint
import cn.com.dcsgo.mihx.domain.repository.PlaybackStatsSnapshot
import cn.com.dcsgo.mihx.feature.home.HomeRoute
import cn.com.dcsgo.mihx.feature.home.HomeRouteActions
import cn.com.dcsgo.mihx.feature.home.HomeRouteState
import cn.com.dcsgo.mihx.feature.home.PlayStatsRoute
import cn.com.dcsgo.mihx.feature.home.QuickSkipSongsRoute
import cn.com.dcsgo.mihx.feature.home.QuickSkipSongsRouteActions
import cn.com.dcsgo.mihx.feature.home.QuickSkipSongsRouteState
import cn.com.dcsgo.mihx.feature.lyrics.LyricsRoute
import cn.com.dcsgo.mihx.feature.lyrics.LyricsRouteActions
import cn.com.dcsgo.mihx.feature.lyrics.LyricsRouteState
import cn.com.dcsgo.mihx.feature.player.PlayerUiState
import cn.com.dcsgo.mihx.feature.player.PlayerViewModel
import cn.com.dcsgo.mihx.feature.playlist.AlbumDetailRoute
import cn.com.dcsgo.mihx.feature.playlist.AlbumDetailRouteActions
import cn.com.dcsgo.mihx.feature.playlist.AlbumDetailRouteState
import cn.com.dcsgo.mihx.feature.playlist.ArtistDetailRoute
import cn.com.dcsgo.mihx.feature.playlist.ArtistDetailRouteActions
import cn.com.dcsgo.mihx.feature.playlist.ArtistDetailRouteState
import cn.com.dcsgo.mihx.feature.playlist.DeleteSongConfirmDialog
import cn.com.dcsgo.mihx.feature.playlist.PlaylistRoute
import cn.com.dcsgo.mihx.feature.playlist.StorageStatsScreen
import cn.com.dcsgo.mihx.ui.components.SingleSongAddToPlaylistDialog
import cn.com.dcsgo.mihx.feature.settings.SettingsRoute
import cn.com.dcsgo.mihx.feature.settings.SettingsRouteActions
import cn.com.dcsgo.mihx.feature.settings.SettingsRouteState
import cn.com.dcsgo.mihx.feature.user.FileCheckRoute
import cn.com.dcsgo.mihx.feature.user.FileCheckRouteActions
import cn.com.dcsgo.mihx.feature.user.FileCheckRouteState
import cn.com.dcsgo.mihx.feature.user.ListeningFootprintRoute
import cn.com.dcsgo.mihx.feature.user.ListeningFootprintRouteActions
import cn.com.dcsgo.mihx.feature.user.ListeningFootprintRouteState
import cn.com.dcsgo.mihx.feature.user.DuplicateDetailScreen
import cn.com.dcsgo.mihx.feature.user.EmotionAnalysisActions
import cn.com.dcsgo.mihx.feature.user.EmotionAnalysisRoute
import cn.com.dcsgo.mihx.feature.user.EmotionAnalysisState
import cn.com.dcsgo.mihx.core.common.AppLog
import cn.com.dcsgo.mihx.core.model.EmotionSongUiRow
import cn.com.dcsgo.mihx.feature.user.PlaybackStatsRoute
import cn.com.dcsgo.mihx.feature.user.SongTopListRoute
import cn.com.dcsgo.mihx.feature.user.UserRoute
import cn.com.dcsgo.mihx.feature.user.MoodTimeSlotRoute
import cn.com.dcsgo.mihx.feature.user.MoodTimeSlotRouteActions
import cn.com.dcsgo.mihx.feature.user.MoodTimeSlotRouteState
import cn.com.dcsgo.mihx.feature.user.MoodSlotEditDialog
import cn.com.dcsgo.mihx.feature.user.VersionComparisonRoute
import cn.com.dcsgo.mihx.feature.user.VersionComparisonRouteActions
import cn.com.dcsgo.mihx.feature.user.VersionComparisonRouteState
import cn.com.dcsgo.mihx.feature.user.VersionManagementRoute
import cn.com.dcsgo.mihx.feature.user.VersionManagementRouteActions
import cn.com.dcsgo.mihx.feature.user.VersionManagementRouteState
import cn.com.dcsgo.mihx.navigation.AppRoutes
import cn.com.dcsgo.mihx.ui.components.SongInfoDialog
import cn.com.dcsgo.mihx.ui.components.LocalEmotionCorrectionController
import androidx.compose.runtime.rememberCoroutineScope
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.launch

/**
 * 路由 → 其所属底部 Tab 的序号（嵌套路由如设置/统计也映射到所属 Tab，同一 Tab 内序号相同则无转场）。
 *
 * P2 改造：原实现取 `AppDestinations.fromRoute(route).ordinal`（编译期枚举序号）；
 * 现在序号由**运行期 tab 列表**决定，因此 tab 数量可变（默认骨架仍是 3 项，序号与改造前一致）。
 */
private fun tabOrdinal(
    route: String?,
    tabs: List<AppTab>,
): Int = tabs.indexOfRoute(route)

/** 当前时刻的当日分钟数（0–1439），供情境化随心播放入口卡/配置页判定"生效中" */
private fun currentMinuteOfDay(): Int =
    java.util.Calendar.getInstance().let { calendar ->
        calendar.get(java.util.Calendar.HOUR_OF_DAY) * 60 + calendar.get(java.util.Calendar.MINUTE)
    }

@Composable
fun AppNavHost(
    navController: NavHostController,
    /** 运行期外壳（P2）：启动页与转场序号都由它决定，替代改造前写死的 AppRoutes.HOME。 */
    shell: AppShell,
    uiState: PlayerUiState,
    playerViewModel: PlayerViewModel,
    permissionCoordinator: PermissionCoordinator,
    onShowQueue: () -> Unit,
    /** 全库分组后的歌曲列表（AppRoot 算一次，这里复用——抽屉内的详情页也要用）。 */
    sharedLibrarySongs: List<Song>,
    themeMode: ThemeMode,
    onThemeModeChange: (ThemeMode) -> Unit,
    themeVariant: ThemeVariant,
    onThemeVariantChange: (ThemeVariant) -> Unit,
    screenOrientationMode: ScreenOrientationMode,
    onScreenOrientationModeChange: (ScreenOrientationMode) -> Unit,
    lyricFontScale: Float,
    onLyricFontScaleChange: (Float) -> Unit,
    loadLyrics: suspend (Song) -> Lyrics,
    loadSongInfo: suspend (Song) -> SongInfo?,
    showToast: (String) -> Unit,
    deleteSongWithToast: (Int) -> Unit,
    playlistResumeViewModel: PlaylistResumeViewModel,
    emotionViewModel: cn.com.dcsgo.mihx.app.emotion.EmotionViewModel,
    moodTimeSlotViewModel: cn.com.dcsgo.mihx.app.mood.MoodTimeSlotViewModel,
    /** 样式切换:AppRoot 透传过来的状态/回调,用于 SKIN_SWITCHER 路由页。 */
    currentSkinId: String = cn.com.dcsgo.mihx.app.shell.SkinShellResolver.DEFAULT_SKIN_ID,
    onSkinSelected: (String) -> Unit = {},
    /** 当前选中样式在「样式切换」里的播放面板覆盖(null 表示未覆盖,落到全局默认)。 */
    panelCoverSizeOverride: Float? = null,
    panelCoverCornerOverride: Float? = null,
    onPanelCoverSizeChange: (Float) -> Unit = {},
    onPanelCoverCornerChange: (Float) -> Unit = {},
    /** 歌手/专辑网格布局开关（全局，不分样式）。 */
    gridLayoutEnabled: Boolean = false,
    onGridLayoutChange: (Boolean) -> Unit = {},
) {
    // 失败歌曲手动标记等 suspend 回调的协程作用域
    val navCoroutineScope = rememberCoroutineScope()

    // 全库分组结果由 AppRoot 传入（曲库/歌单详情/歌手/专辑/榜单/版本管理 + 抽屉内详情共用）。
    // 原先在 NavHost 层 remember(uiState.songs) 做 O(n) 分组；抽屉内也要渲染歌手/专辑详情，
    // 故提升到 AppRoot 只算一次，按 songs 列表实例失效。

    // B 方案:启动页在本窗口生命周期内固定,不跟随 shell.startRoute 变化。
    // 背景:NavGraph.equals 是结构判等(相同 routes + 相同 startDestinationId),NavController.setGraph
    // 判等相等时走 else 分支——原地替换 destination(新 content 生效)且**不清返回栈**;判等不等才清栈。
    // 切样式时若 startDestination 跟着换(playlist↔home)→ 判等失败 → 清栈 → 被踢回起始页。
    // 固定后切样式仍相等 → 栈保留、新样式内容照常生效;下次冷启动 rememberSaveable 重算即落到新样式启动页。
    // 用 rememberSaveable 而非 remember:配置变更(旋转)后与已保存的返回栈保持同一 start,不清栈。
    val initialStartRoute = rememberSaveable { shell.startRoute }

    NavHost(
        navController = navController,
        startDestination = initialStartRoute,
        enterTransition = {
            val from = tabOrdinal(initialState.destination.route, shell.tabs)
            val to = tabOrdinal(targetState.destination.route, shell.tabs)
            when {
                // 目标 Tab 序号更大（左滑/前进）：新页从右滑入 + 淡入
                to > from ->
                    slideInHorizontally(tween(300, easing = FastOutSlowInEasing)) { it } +
                        fadeIn(tween(300, easing = LinearOutSlowInEasing))
                // 目标 Tab 序号更小（右滑/后退）：新页从左滑入 + 淡入
                to < from ->
                    slideInHorizontally(tween(300, easing = FastOutSlowInEasing)) { -it } +
                        fadeIn(tween(300, easing = LinearOutSlowInEasing))
                else -> EnterTransition.None
            }
        },
        exitTransition = {
            val from = tabOrdinal(initialState.destination.route, shell.tabs)
            val to = tabOrdinal(targetState.destination.route, shell.tabs)
            when {
                to > from ->
                    slideOutHorizontally(tween(300, easing = FastOutSlowInEasing)) { -it } +
                        fadeOut(tween(300, easing = LinearOutSlowInEasing))
                to < from ->
                    slideOutHorizontally(tween(300, easing = FastOutSlowInEasing)) { it } +
                        fadeOut(tween(300, easing = LinearOutSlowInEasing))
                else -> ExitTransition.None
            }
        },
        popEnterTransition = { EnterTransition.None },
        popExitTransition = { ExitTransition.None },
    ) {
        composable(AppRoutes.HOME) {
            // P3：播放页内容已抽成 NowPlayingSurface，Tab 与全局抽屉两种形态共用同一份实现。
            // L4 播放页形态（黑胶/水墨/网易云）验收后判定不符合预期，已整体下线（见 git 历史），
            // 播放页固定走 classic 形态。
            NowPlayingSurface(
                playerViewModel = playerViewModel,
                uiState = uiState,
                onShowQueue = onShowQueue,
                loadSongInfo = loadSongInfo,
                showToast = showToast,
                deleteSongWithToast = deleteSongWithToast,
                playlistResumeViewModel = playlistResumeViewModel,
                onNavigateToLyrics = { navController.navigate(AppRoutes.LYRICS) },
                onNavigateToArtist = { artistName ->
                    navController.navigate(AppRoutes.artistDetail(artistName))
                },
                onNavigateToAlbum = { albumName ->
                    navController.navigate(AppRoutes.albumDetail(albumName))
                },
            )
        }


        composable(AppRoutes.LYRICS) {
            // 播放位置窄流：在 LyricsView 叶子内部订阅，随位置推进只重组歌词内容
            LyricsRoute(
                state = LyricsRouteState(
                    currentSong = uiState.currentSong,
                    currentPositionMs = playerViewModel.positionMs,
                    isPlaying = uiState.isPlaying,
                    fontScale = lyricFontScale,
                ),
                actions = LyricsRouteActions(
                    onBackClick = navController::navigateUp,
                    onSeekTo = playerViewModel::seekTo,
                    onFontScaleChange = onLyricFontScaleChange,
                ),
                loadLyrics = loadLyrics,
            )
        }

        composable(AppRoutes.PLAYLIST) {
            val actions = playlistRouteActions(
                navController,
                playerViewModel,
                permissionCoordinator,
                deleteSongWithToast,
                playlistResumeViewModel,
            )
            // 情绪标签列只在进入曲库/歌单页时才开始收集，避免冷启动无情绪页面也做全库读取
            LaunchedEffect(Unit) { emotionViewModel.observe() }
            val emotionRowsUi by emotionViewModel.rows.collectAsStateWithLifecycle()
            val songSortMode by playerViewModel.songSortMode.collectAsStateWithLifecycle()
            val songSortAscending by playerViewModel.songSortAscending.collectAsStateWithLifecycle()
            PlaylistRoute(
                state = playlistRouteState(
                    uiState,
                    playerViewModel,
                    selectedPlaylist = null,
                    emotionRows = emotionRowsUi.map {
                        EmotionSongUiRow(
                            song = it.song,
                            tags = it.tags,
                            corrected = it.corrected,
                            confidence = it.confidence,
                        )
                    },
                    precomputedLibrarySongs = sharedLibrarySongs,
                    sortMode = songSortMode,
                    sortAscending = songSortAscending,
                    songListTemplate = shell.librarySongListTemplate,
                ),
                // 列表页点歌(全曲库范围):非歌单来源,先结算旧歌单
                actions = actions.copy(
                    onSongClick = { song, contextSongs ->
                        // R-31：先结算旧来源再起播——顺序反了会把新歌记成旧歌单的续播位置
                        playlistResumeViewModel.switchSource(null, uiState.currentSong?.id)
                        actions.onSongClick(song, contextSongs)
                    },
                ),
                loadSongInfo = loadSongInfo,
                showToast = showToast,
            )
        }

        composable(
            route = AppRoutes.PLAYLIST_DETAIL,
            arguments = listOf(navArgument(AppRoutes.PLAYLIST_ID) { type = NavType.IntType }),
        ) { backStackEntry ->
            val playlistId = backStackEntry.arguments?.getInt(AppRoutes.PLAYLIST_ID)
            val selectedPlaylist = uiState.playlists.firstOrNull { playlist -> playlist.id == playlistId }
            val resumeFlow = remember(playlistId) {
                playlistResumeViewModel.observeResume(playlistId ?: -1)
            }
            val resume by resumeFlow.collectAsStateWithLifecycle(initialValue = null)
            // 解析 + 过滤:记录的歌不在歌单里/文件不可播(uri==null)则不显示
            val resumeSong = selectedPlaylist?.let { playlist ->
                resolveResumeSong(resume, uiState.songs, playlist.songIds.toSet())
            }
            val actions = playlistRouteActions(
                navController,
                playerViewModel,
                permissionCoordinator,
                deleteSongWithToast,
                playlistResumeViewModel,
            )
            // 情绪标签列只在进入歌单详情页时才开始收集
            LaunchedEffect(Unit) { emotionViewModel.observe() }
            val emotionRowsUi by emotionViewModel.rows.collectAsStateWithLifecycle()
            PlaylistRoute(
                state = playlistRouteState(
                    uiState,
                    playerViewModel,
                    selectedPlaylist,
                    resumeSong,
                    emotionRows = emotionRowsUi.map {
                        EmotionSongUiRow(
                            song = it.song,
                            tags = it.tags,
                            corrected = it.corrected,
                            confidence = it.confidence,
                        )
                    },
                    precomputedLibrarySongs = sharedLibrarySongs,
                    songListTemplate = shell.librarySongListTemplate,
                ),
                actions = actions.copy(
                    // 歌单内点歌:仅更新来源标记,不立即写记录;记录在退出应用/切换播放源时结算
                    onSongClick = { song, contextSongs ->
                        val inPlaylist = selectedPlaylist?.songIds?.contains(song.id) == true
                        // R-31：先结算旧来源再起播——顺序反了会把新歌记成旧歌单的续播位置
                        playlistResumeViewModel.switchSource(
                            if (inPlaylist) selectedPlaylist.id else null,
                            uiState.currentSong?.id,
                        )
                        actions.onSongClick(song, contextSongs)
                    },
                    onResumePlaylist = { resumeSongInner, songs ->
                        // R-31：先结算旧来源再起播——顺序反了会把新歌记成旧歌单的续播位置
                        playlistResumeViewModel.switchSource(selectedPlaylist?.id, uiState.currentSong?.id)
                        playerViewModel.playWith(resumeSongInner, SongPlaybackStrategy.scope(songs))
                        // 继续播放后横幅消失(用户决策)
                        selectedPlaylist?.let { playlistResumeViewModel.clear(it.id) }
                    },
                    onDismissResume = { selectedPlaylist?.let { playlistResumeViewModel.clear(it.id) } },
                    onPlayAllInPlaylist = { playlistSongs ->
                        // R-31：先结算旧来源再起播——顺序反了会把新歌记成旧歌单的续播位置
                        playlistResumeViewModel.switchSource(selectedPlaylist?.id, uiState.currentSong?.id)
                        actions.onPlayAllInPlaylist(playlistSongs)
                    },
                    onPlayAllFromEndInPlaylist = { playlistSongs ->
                        // R-31：先结算旧来源再起播——顺序反了会把新歌记成旧歌单的续播位置
                        playlistResumeViewModel.switchSource(selectedPlaylist?.id, uiState.currentSong?.id)
                        actions.onPlayAllFromEndInPlaylist(playlistSongs)
                    },
                ),
                loadSongInfo = loadSongInfo,
                showToast = showToast,
            )
        }

        composable(
            route = AppRoutes.ARTIST_DETAIL,
            arguments = listOf(navArgument(AppRoutes.ARTIST_NAME) { type = NavType.StringType }),
        ) { backStackEntry ->
            val artistName = backStackEntry.arguments?.getString(AppRoutes.ARTIST_NAME).orEmpty()
            // M-7（评审 2026-09-03）：全库分组只在曲库变化时重算，避免每次重组都 O(n) 分组
            val allSongs = sharedLibrarySongs
            ArtistDetailRoute(
                state = ArtistDetailRouteState(
                    artistName = artistName,
                    songs = allSongs,
                    playlists = uiState.playlists,
                    currentSong = uiState.currentSong,
                    isPlaying = uiState.isPlaying,
                ),
                actions = ArtistDetailRouteActions(
                    // 返回 = 弹掉这一页。若这一页是从播放抽屉跳出来的，
                    // AppRoot 监听到它离栈会自动把抽屉拉回来（见 AppRoot 的栈监听）。
                    onBack = navController::navigateUp,
                    onSongClick = { song, contextSongs ->
                        // R-31：先结算旧来源再起播——顺序反了会把新歌记成旧歌单的续播位置
                        playlistResumeViewModel.switchSource(null, uiState.currentSong?.id)
                        playerViewModel.playWith(song, SongPlaybackStrategy.scope(contextSongs))
                    },
                    onAlbumClick = { albumName ->
                        navController.navigate(AppRoutes.albumDetail(albumName))
                    },
                    onAddSongToPlaylist = { song, playlist ->
                        playerViewModel.addSongToPlaylist(playlist.id, song.id)
                    },
                    onAddSongsToPlaylist = { songs, playlist ->
                        playerViewModel.addSongsToPlaylist(playlist.id, songs.map { it.id })
                    },
                    onCreatePlaylistWithResult = playerViewModel::createPlaylist,
                ),
                loadSongInfo = loadSongInfo,
                showToast = showToast,
            )
        }

        composable(
            route = AppRoutes.ALBUM_DETAIL,
            arguments = listOf(navArgument(AppRoutes.ALBUM_NAME) { type = NavType.StringType }),
        ) { backStackEntry ->
            val albumName = backStackEntry.arguments?.getString(AppRoutes.ALBUM_NAME).orEmpty()
            // M-7（评审 2026-09-03）：同 ARTIST_DETAIL，分组结果 remember 化
            val allSongs = sharedLibrarySongs
            AlbumDetailRoute(
                state = AlbumDetailRouteState(
                    albumName = albumName,
                    songs = allSongs,
                    playlists = uiState.playlists,
                    currentSong = uiState.currentSong,
                    isPlaying = uiState.isPlaying,
                ),
                actions = AlbumDetailRouteActions(
                    // 同歌手页：返回 = 弹掉这一页，"回抽屉"由 AppRoot 的栈监听接管
                    onBack = navController::navigateUp,
                    onSongClick = { song, contextSongs ->
                        // R-31：先结算旧来源再起播——顺序反了会把新歌记成旧歌单的续播位置
                        playlistResumeViewModel.switchSource(null, uiState.currentSong?.id)
                        playerViewModel.playWith(song, SongPlaybackStrategy.scope(contextSongs))
                    },
                    onAlbumClick = { albumName ->
                        navController.navigate(AppRoutes.albumDetail(albumName))
                    },
                    onAddSongToPlaylist = { song, playlist ->
                        playerViewModel.addSongToPlaylist(playlist.id, song.id)
                    },
                    onAddSongsToPlaylist = { songs, playlist ->
                        playerViewModel.addSongsToPlaylist(playlist.id, songs.map { it.id })
                    },
                    onCreatePlaylistWithResult = playerViewModel::createPlaylist,
                ),
                loadSongInfo = loadSongInfo,
                showToast = showToast,
            )
        }

        composable(AppRoutes.USER) {
            val validationResult by playerViewModel.validationResult.collectAsStateWithLifecycle()
            val isValidating by playerViewModel.isValidating.collectAsStateWithLifecycle()
            val emotionStatus by emotionViewModel.status.collectAsStateWithLifecycle()
            // 进入我的页才启动情绪状态流收集并刷新（observe 幂等；冷启动不触发全库读取）
            LaunchedEffect(Unit) { emotionViewModel.observe(); emotionViewModel.refresh() }
            val snapshot by produceState(PlaybackStatsSnapshot.EMPTY) {
                // C-2（评审 2026-09-03）：底层是 Room runBlocking 桥，DB 异常统一兜底空快照。
                // 先渲染缓存(切页零等待)，再刷新一次——只查一次 DB（旧实现 load 命中缓存后再 refresh
                // 会多查一遍；无缓存时 load 自身已 refresh，同样重复）。
                playerViewModel.peekCachedStatsSnapshot()?.let { value = it }
                runCatching { playerViewModel.refreshPlaybackStatsSnapshot() }
                    .onSuccess { value = it }
                    .onFailure {
                        AppLog.error("AppNavHost", "refreshPlaybackStatsSnapshot failed: ${it.message}", it)
                    }
            }
            val moodConfigs by moodTimeSlotViewModel.configs.collectAsStateWithLifecycle()
            val enhanceMode by moodTimeSlotViewModel.randomEnhanceMode.collectAsStateWithLifecycle()
            // 入口卡"生效中"态的当前时刻：分钟级刷新即可（不必每秒）
            var moodNowMinute by remember { mutableStateOf(currentMinuteOfDay()) }
            val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
            LaunchedEffect(Unit) {
                lifecycleOwner.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
                    while (true) {
                        moodNowMinute = currentMinuteOfDay()
                        kotlinx.coroutines.delay(30_000L)
                    }
                }
            }
            UserRoute(
                state = userRouteState(
                    snapshot = snapshot,
                    validationResult = validationResult,
                    isValidating = isValidating,
                    emotionStatus = emotionStatus,
                    moodSlotConfigs = moodConfigs,
                    randomEnhanceMode = enhanceMode,
                    nowMinuteOfDay = moodNowMinute,
                    // P4 L2 分区化：我的页分区顺序来自骨架描述（可裁剪/重排）。
                    // 已由 SkinShellResolver 解析成零件名列表并归一化；
                    // 缺省或非法时回落到改造前顺序，行为零变化。
                    sectionOrder = shell.myPageSectionOrder,
                ),
                actions = userRouteActions(
                    navController = navController,
                    onEmotionScanNow = {
                        emotionViewModel.startManualScan()
                        showToast("已开始扫描，可离开本页，后台继续")
                    },
                    onOpenMoodTimeSlot = { navController.navigate(AppRoutes.MOOD_TIME_SLOT) },
                    onOpenSkinSwitcher = { navController.navigate(AppRoutes.SKIN_SWITCHER) },
                ),
            )
        }

        // 样式切换独立页：列出内置骨架并允许调整当前样式的播放面板封面边长/圆角。
        composable(AppRoutes.SKIN_SWITCHER) {
            SkinSwitcherRoute(
                skinOptions = cn.com.dcsgo.mihx.app.shell.SkinShellResolver.knownSkins.map {
                    it.id to it.name
                },
                currentSkinId = currentSkinId,
                panelCoverSizeOverride = panelCoverSizeOverride,
                panelCoverCornerOverride = panelCoverCornerOverride,
                onSkinSelected = onSkinSelected,
                onPanelCoverSizeChange = onPanelCoverSizeChange,
                onPanelCoverCornerChange = onPanelCoverCornerChange,
                gridLayoutEnabled = gridLayoutEnabled,
                onGridLayoutChange = onGridLayoutChange,
                // 2026-10-24：主题 / 主题色 / 屏幕方向从设置页搬来（外观相关放一起）
                themeMode = themeMode,
                onThemeModeChange = { mode ->
                    onThemeModeChange(mode)
                    showToast(
                        when (mode) {
                            ThemeMode.SYSTEM -> "已切换为跟随系统主题"
                            ThemeMode.LIGHT -> "已切换为浅色主题"
                            ThemeMode.DARK -> "已切换为深色主题"
                        },
                    )
                },
                themeVariant = themeVariant,
                onThemeVariantChange = { variant ->
                    onThemeVariantChange(variant)
                    showToast(
                        when (variant) {
                            ThemeVariant.MONO -> "已切换为墨色主题"
                            ThemeVariant.VERMILION -> "已切换为朱砂 · 心有乐章主题"
                            ThemeVariant.INDIGO -> "已切换为靛蓝静夜主题"
                            ThemeVariant.SAGE -> "已切换为苔藓森野主题"
                            ThemeVariant.AMBER -> "已切换为琥珀暖忆主题"
                            ThemeVariant.SKY -> "已切换为天空澄明主题"
                            ThemeVariant.FRESH -> "已切换为新叶青翠主题"
                            ThemeVariant.SUNRISE -> "已切换为晨光霞粉主题"
                        },
                    )
                },
                screenOrientationMode = screenOrientationMode,
                onScreenOrientationModeChange = { mode ->
                    onScreenOrientationModeChange(mode)
                    showToast("屏幕方向：${mode.label}")
                },
                onBack = { navController.navigateUp() },
            )
        }

        composable(AppRoutes.MOOD_TIME_SLOT) {
            val moodConfigs by moodTimeSlotViewModel.configs.collectAsStateWithLifecycle()
            val enhanceMode by moodTimeSlotViewModel.randomEnhanceMode.collectAsStateWithLifecycle()
            val moodWordPrefs by moodTimeSlotViewModel.wordPreferences.collectAsStateWithLifecycle()

            val moodTagCounts by moodTimeSlotViewModel.tagCounts.collectAsStateWithLifecycle()
            val moodLibrarySize by moodTimeSlotViewModel.librarySize.collectAsStateWithLifecycle()
            LaunchedEffect(Unit) { moodTimeSlotViewModel.loadStats() }
            var editingSlotId by rememberSaveable { mutableStateOf<Long?>(null) }
            var showAddDialog by rememberSaveable { mutableStateOf(false) }
            var moodNowMinute by remember { mutableStateOf(currentMinuteOfDay()) }
            val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
            LaunchedEffect(Unit) {
                lifecycleOwner.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
                    while (true) {
                        moodNowMinute = currentMinuteOfDay()
                        kotlinx.coroutines.delay(30_000L)
                    }
                }
            }
            MoodTimeSlotRoute(
                state = MoodTimeSlotRouteState(
                    configs = moodConfigs,
                    mode = enhanceMode,
                    tagCounts = moodTagCounts.associate { it.tag to it.songCount },
                    // 池子大小按与播放时一致的判定算（词条占比够高才算命中）,
                    // 界面显示的数字必须等于实际会播到的歌数
                    poolCountOf = { tags, excludedTags ->
                        moodTimeSlotViewModel.matchCount(tags, excludedTags)
                    },
                    librarySize = moodLibrarySize,
                    nowMinuteOfDay = moodNowMinute,
                    wordPreferences = moodWordPrefs,
                    dialogVisible = editingSlotId != null || showAddDialog,
                ),
                actions = MoodTimeSlotRouteActions(
                    onBack = navController::navigateUp,
                    onSelectMode = { mode ->
                        moodTimeSlotViewModel.setMode(mode)
                        showToast(
                            when (mode) {
                                cn.com.dcsgo.mihx.core.model.RandomEnhanceMode.TIME_SLOT -> "已切换为时段模式"
                                cn.com.dcsgo.mihx.core.model.RandomEnhanceMode.EXPLORE -> "已切换为探索模式"
                                cn.com.dcsgo.mihx.core.model.RandomEnhanceMode.OFF -> "已关闭随心播放增强"
                            }
                        )
                    },
                    onEditSlot = { editingSlotId = it.id },
                    onDeleteSlot = { id ->
                        moodTimeSlotViewModel.delete(id)
                        showToast("已删除时段配置")
                    },
                    onAddSlot = { showAddDialog = true },
                    onClearWordPreferences = {
                        moodTimeSlotViewModel.clearWordPreferences()
                        showToast("已清空词条统计，重新探索开始~")
                    },

                ),

            )
            val editing = editingSlotId?.let { id -> moodConfigs.firstOrNull { it.id == id } }
            if (editing != null || showAddDialog) {
                MoodSlotEditDialog(
                    editing = editing,
                    existingConfigs = moodConfigs,
                    tagCounts = moodTagCounts.associate { it.tag to it.songCount },
                    // 池子按包含命中 / 排除 / 最终三层统计，界面数字必须等于实际会播到的歌数
                    poolStatsOf = { tags, excludedTags ->
                        moodTimeSlotViewModel.poolStats(tags, excludedTags)
                    },
                    librarySize = moodLibrarySize,
                    availableTags = moodTagCounts.map { it.tag },

                    onDismiss = {
                        editingSlotId = null
                        showAddDialog = false
                    },
                    onSave = { config ->
                        moodTimeSlotViewModel.save(config) { success, message ->
                            if (success) {
                                editingSlotId = null
                                showAddDialog = false
                                showToast("已保存时段配置")
                            } else {
                                showToast(message ?: "保存失败")
                            }
                        }
                    },
                )
            }
        }

        composable(AppRoutes.STORAGE_STATS) {
            // 与「本地音乐」列表同口径：只统计有本地 URI 的歌曲
            val localSongs = remember(uiState.songs) { uiState.songs.filter { it.uri != null } }
            val fileSizes by produceState<Map<Int, Long>?>(
                initialValue = null,
                key1 = localSongs,
            ) {
                value = runCatching { playerViewModel.measureLocalSongFileSizes(localSongs) }
                    .onFailure {
                        AppLog.error(
                            "AppNavHost",
                            "measureLocalSongFileSizes failed: ${it.message}",
                            it,
                        )
                    }
                    .getOrDefault(emptyMap())
            }
            val stats = remember(localSongs, fileSizes) {
                fileSizes?.let { LocalMusicStorageStats.from(localSongs, it) }
            }
            StorageStatsScreen(
                stats = stats,
                isLoading = fileSizes == null && localSongs.isNotEmpty(),
                onBack = navController::navigateUp,
            )
        }

        composable(AppRoutes.FILE_CHECK) {
            val validationResult by playerViewModel.validationResult.collectAsStateWithLifecycle()
            val isValidating by playerViewModel.isValidating.collectAsStateWithLifecycle()
            val duplicateGroups by playerViewModel.duplicateGroups.collectAsStateWithLifecycle()
            val isScanningDuplicates by playerViewModel.isScanningDuplicates.collectAsStateWithLifecycle()
            val hasScannedDuplicates by playerViewModel.hasScannedDuplicates.collectAsStateWithLifecycle()
            // R-50：失败信息与时间戳——旧结果要带产生时间，失败要有可见文案与重试。
            val validationError by playerViewModel.validationError.collectAsStateWithLifecycle()
            val validationStartedAt by playerViewModel.validationStartedAt.collectAsStateWithLifecycle()
            val validationResultAt by playerViewModel.validationResultAt.collectAsStateWithLifecycle()
            val duplicateScanError by playerViewModel.duplicateScanError.collectAsStateWithLifecycle()
            val duplicateScanStartedAt by playerViewModel.duplicateScanStartedAt.collectAsStateWithLifecycle()
            val duplicateScanResultAt by playerViewModel.duplicateScanResultAt.collectAsStateWithLifecycle()
            FileCheckRoute(
                state = FileCheckRouteState(
                    validationResult = validationResult,
                    isValidating = isValidating,
                    validationError = validationError,
                    validationStartedAt = validationStartedAt,
                    validationResultAt = validationResultAt,
                    duplicateGroups = duplicateGroups,
                    isScanningDuplicates = isScanningDuplicates,
                    hasScannedDuplicates = hasScannedDuplicates,
                    duplicateScanError = duplicateScanError,
                    duplicateScanStartedAt = duplicateScanStartedAt,
                    duplicateScanResultAt = duplicateScanResultAt,
                ),
                actions = FileCheckRouteActions(
                    onBack = navController::navigateUp,
                    onRunValidation = { mode -> playerViewModel.validateLocalFiles(mode) },
                    onAcknowledge = {
                        playerViewModel.acknowledgeValidationResult()
                        navController.navigateUp()
                    },
                    onScanDuplicates = { playerViewModel.scanDuplicateSongs() },
                    onDeduplicateAll = { playerViewModel.deduplicateAll() },
                    onOpenDetail = {
                        navController.navigate(AppRoutes.DUPLICATE_DETAIL)
                    },
                ),
            )
        }

        composable(AppRoutes.DUPLICATE_DETAIL) {
            val duplicateGroups by playerViewModel.duplicateGroups.collectAsStateWithLifecycle()
            DuplicateDetailScreen(
                duplicateGroups = duplicateGroups,
                onBack = navController::navigateUp,
            )
        }

        composable(AppRoutes.PLAYBACK_STATS) {
            val snapshot by produceState(PlaybackStatsSnapshot.EMPTY) {
                // 打开播放统计页也顺手做一次听歌足迹到期结算补齐（不依赖打开听歌足迹页）
                runCatching { playerViewModel.ensureFootprintSettled() }
                playerViewModel.peekCachedStatsSnapshot()?.let { value = it }
                runCatching { playerViewModel.refreshPlaybackStatsSnapshot() }
                    .onSuccess { value = it }
                    .onFailure {
                        AppLog.error("AppNavHost", "refreshPlaybackStatsSnapshot failed: ${it.message}", it)
                    }
            }
            val librarySongs = sharedLibrarySongs
            PlaybackStatsRoute(
                state = playbackStatsRouteState(uiState, playerViewModel, snapshot, librarySongs),
                actions = playbackStatsRouteActions(navController, playerViewModel, playlistResumeViewModel),
            )
        }

        composable(AppRoutes.LISTENING_FOOTPRINT) {
            // R-49/R-51：加载中 / 有数据 / 失败三态分开，失败可重试；跨午夜重新查询。
            var reloadKey by remember { mutableIntStateOf(0) }
            var footprintError by remember { mutableStateOf<String?>(null) }
            var today by remember { mutableStateOf(java.time.LocalDate.now()) }
            val footprint by produceState<ListeningFootprint?>(initialValue = null, key1 = reloadKey) {
                runCatching { playerViewModel.loadListeningFootprint() }
                    .onSuccess {
                        value = it
                        footprintError = null
                    }
                    .onFailure {
                        footprintError = "读取听歌数据失败：${it.message ?: it::class.java.simpleName}"
                        AppLog.error("AppNavHost", "loadListeningFootprint failed: ${it.message}", it)
                    }
            }
            ListeningFootprintRoute(
                state = ListeningFootprintRouteState(
                    footprint = footprint,
                    isLoading = footprint == null && footprintError == null,
                    currentYear = today.year,
                    dailyListeningGoalMinutes = uiState.dailyListeningGoalMinutes,
                    errorMessage = footprintError,
                ),
                actions = ListeningFootprintRouteActions(
                    onBack = navController::navigateUp,
                    onRetry = { reloadKey++ },
                    onDateChanged = { newDate ->
                        today = newDate
                        reloadKey++
                    },
                ),
            )
        }

        composable(
            route = AppRoutes.SONG_TOP_LIST_FULL,
            arguments = listOf(
                navArgument(AppRoutes.SONG_TOP_PERIOD) {
                    type = NavType.StringType
                    defaultValue = "week"
                },
            ),
        ) { backStackEntry ->
            val period = backStackEntry.arguments?.getString(AppRoutes.SONG_TOP_PERIOD) ?: "week"
            val snapshot by produceState(PlaybackStatsSnapshot.EMPTY) {
                runCatching { playerViewModel.loadPlaybackStatsSnapshot() }
                    .onSuccess { value = it }
                    .onFailure {
                        AppLog.error("AppNavHost", "loadPlaybackStatsSnapshot failed: ${it.message}", it)
                    }
            }
            val librarySongs = sharedLibrarySongs
            SongTopListRoute(
                state = songTopListRouteState(uiState, playerViewModel, snapshot, period, librarySongs),
                actions = songTopListRouteActions(navController, playerViewModel, playlistResumeViewModel),
            )
        }

        composable(AppRoutes.VERSION_MANAGEMENT) {
            // 全库分组只在曲库变化时重算，避免每次重组都 O(n) 过滤+分组
            val allSongs = sharedLibrarySongs
            VersionManagementRoute(
                state = VersionManagementRouteState(
                    songs = allSongs,
                    currentSong = uiState.currentSong,
                    isPlaying = uiState.isPlaying,
                ),
                actions = VersionManagementRouteActions(
                    onBack = navController::navigateUp,
                    // 点击版本：将该歌曲所有版本按列表顺序入队，从点击的版本开始顺序播放（替换并清空原队列）
                    onPlayVersion = { song, orderedVersions ->
                        // R-31：先结算旧来源再起播——顺序反了会把新歌记成旧歌单的续播位置
                        playlistResumeViewModel.switchSource(null, uiState.currentSong?.id)
                        // R-59：队列上下文用页面**当前展示顺序**，上一首/下一首与可见列表一致
                        playerViewModel.playWith(song, SongPlaybackStrategy.scope(orderedVersions))
                    },
                    onAddToQueue = playerViewModel::addToPlayQueue,
                    onDeleteSong = { song -> deleteSongWithToast(song.id) },
                    onDetachVersion = playerViewModel::detachSongFromGroup,
                    onReassignVersion = playerViewModel::reassignSongToGroup,
                    onCompare = { group ->
                        navController.navigate(AppRoutes.versionComparison(group.groupKey))
                    },
                    onCopied = { text -> showToast("已复制: $text") },
                ),
                showToast = showToast,
                loadSongInfo = loadSongInfo,
            )
        }

        composable(
            route = AppRoutes.VERSION_COMPARISON,
            arguments = listOf(navArgument(AppRoutes.VERSION_GROUP_ID) { type = NavType.StringType }),
        ) { backStackEntry ->
            val groupId = backStackEntry.arguments?.getString(AppRoutes.VERSION_GROUP_ID).orEmpty()
            val allSongs = sharedLibrarySongs
            val groupSongs = remember(groupId, allSongs) {
                allSongs.filter { it.groupKey == groupId }
            }
            // 版本组导航：与多版本管理页同序（groupKeyLabel 升序，组内 ≥2 首）
            val versionGroupKeys = remember(allSongs) {
                allSongs
                    .filter { it.uri != null }
                    .groupBy { it.groupKey }
                    .filterValues { it.size >= 2 }
                    .values
                    .sortedBy { it.first().groupKeyLabel }
                    .map { it.first().groupKey }
            }
            val currentGroupIndex = versionGroupKeys.indexOf(groupId)
            val previousGroupKey =
                if (currentGroupIndex > 0) versionGroupKeys[currentGroupIndex - 1] else null
            val nextGroupKey =
                if (currentGroupIndex >= 0) versionGroupKeys.getOrNull(currentGroupIndex + 1) else null
            // 播放位置窄流：只在对比页订阅，供底部进度条拖拽
            val positionMs by playerViewModel.positionMs.collectAsStateWithLifecycle()
            VersionComparisonRoute(
                state = VersionComparisonRouteState(
                    songs = groupSongs,
                    allSongs = allSongs,
                    currentSong = uiState.currentSong,
                    isPlaying = uiState.isPlaying,
                    currentPositionMs = positionMs,
                    durationMs = uiState.durationMs,
                    previousGroupKey = previousGroupKey,
                    nextGroupKey = nextGroupKey,
                ),
                actions = VersionComparisonRouteActions(
                    onBack = navController::navigateUp,
                    // 播放某版本：该分组所有版本作为上下文队列，从点击的版本开始顺序播放
                    onPlayVersion = { song, orderedVersions ->
                        // R-31：先结算旧来源再起播——顺序反了会把新歌记成旧歌单的续播位置
                        playlistResumeViewModel.switchSource(null, uiState.currentSong?.id)
                        // R-59：队列上下文用页面**当前展示顺序**
                        playerViewModel.playWith(song, SongPlaybackStrategy.scope(orderedVersions))
                    },
                    onSeekTo = playerViewModel::seekTo,
                    onDeleteSong = { song -> deleteSongWithToast(song.id) },
                    onDetachVersion = { song -> playerViewModel.detachSongFromGroup(song) },
                    onReassignVersion = { song, targetSong ->
                        playerViewModel.reassignSongToGroup(song, targetSong)
                    },
                    onNavigateGroup = { targetGroupKey ->
                        // 用相邻组替换当前页，返回时仍回到进入对比页之前的界面
                        navController.navigate(AppRoutes.versionComparison(targetGroupKey)) {
                            popUpTo(AppRoutes.VERSION_COMPARISON) { inclusive = true }
                            launchSingleTop = true
                        }
                    },
                ),
                showToast = showToast,
                loadSongInfo = loadSongInfo,
            )
        }

        composable(AppRoutes.RAW_PLAY_STATS) {
            val rankedCounts by produceState(emptyList<Pair<Int, Int>>(), true) {
                runCatching { playerViewModel.loadRankedCounts(useRawCounts = true) }
                    .onSuccess { value = it }
                    .onFailure {
                        AppLog.error("AppNavHost", "loadRankedCounts(raw) failed: ${it.message}", it)
                    }
            }
            val librarySongs = sharedLibrarySongs
            PlayStatsRoute(
                state = playStatsRouteState(
                    title = "播放次数统计",
                    uiState = uiState,
                    playerViewModel = playerViewModel,
                    rankedCounts = rankedCounts,
                    precomputedLibrarySongs = librarySongs,
                ),
                actions = playStatsRouteActions(navController, playerViewModel, playlistResumeViewModel),
            )
        }

        composable(AppRoutes.EFFECTIVE_PLAY_STATS) {
            val rankedCounts by produceState(emptyList<Pair<Int, Int>>(), false) {
                runCatching { playerViewModel.loadRankedCounts(useRawCounts = false) }
                    .onSuccess { value = it }
                    .onFailure {
                        AppLog.error("AppNavHost", "loadRankedCounts(effective) failed: ${it.message}", it)
                    }
            }
            val librarySongs = sharedLibrarySongs
            PlayStatsRoute(
                state = playStatsRouteState(
                    title = "有效播放统计",
                    uiState = uiState,
                    playerViewModel = playerViewModel,
                    rankedCounts = rankedCounts,
                    precomputedLibrarySongs = librarySongs,
                ),
                actions = playStatsRouteActions(navController, playerViewModel, playlistResumeViewModel),
            )
        }

        composable(AppRoutes.QUICK_SKIP_SONGS) {
            // M-5（评审 2026-10-15）：列表改为消费 StateFlow（启动/增删/曲库变更时后台刷新），
            // 原实现在此组合期 runBlocking 查库两次，每次重组都阻塞主线程。
            val quickSkipSongs by playerViewModel.quickSkipSongs.collectAsStateWithLifecycle()
            QuickSkipSongsRoute(
                state = QuickSkipSongsRouteState(
                    songs = quickSkipSongs,
                    currentSong = uiState.currentSong,
                ),
                actions = QuickSkipSongsRouteActions(
                    onBack = navController::navigateUp,
                    // 点击秒切歌曲：整个秒切列表作为队列，从被点歌曲开始顺序播放
                    onSongClick = { song ->
                        // R-31：先结算旧来源再起播——顺序反了会把新歌记成旧歌单的续播位置
                        playlistResumeViewModel.switchSource(null, uiState.currentSong?.id)
                        playerViewModel.playWith(song, SongPlaybackStrategy.scope(quickSkipSongs))
                    },
                    onDeleteSong = { song -> deleteSongWithToast(song.id) },
                    onSyncToPlaylist = {
                        playerViewModel.syncQuickSkipSongsToPlaylist()
                        showToast("已同步到秒切歌曲歌单")
                    },
                ),
            )
        }

        composable(AppRoutes.EMOTION_ANALYSIS) {
            val emotionStatus by emotionViewModel.status.collectAsStateWithLifecycle()
            // 校准控制器必须在 composable 上下文读取（CompositionLocal）
            val emotionCorrectionController = LocalEmotionCorrectionController.current
            // 进入情绪详情页才启动状态流收集并刷新（observe 幂等）
            LaunchedEffect(Unit) {
                emotionViewModel.observe()
                emotionViewModel.refresh()
            }
            // 失败歌曲行：songId → 标题/标记状态映射（2026-09-04 失败标记 UI）。
            // calibratedTags 走 suspend 查询（逐首，失败数个位数），produceState 驱动；
            // key = failures 指纹（数量+最近失败时间）+ calibrationVersion——
            // 手动标记不改变失败记录本身（attempts/failedAt 不变），若只看失败指纹
            // 标记后 UI 不会刷新（2026-09-04 回归），故标记成功时递增版本号强制重查。
            var calibrationVersion by remember { mutableStateOf(0) }
            val failuresFingerprint = emotionStatus.failures.entries
                .joinToString("|") { "${it.key}:${it.value.attempts}:${it.value.failedAt}" }
            val failedRows by produceState<List<cn.com.dcsgo.mihx.feature.user.FailedEmotionSong>>(
                initialValue = emptyList(),
                key1 = failuresFingerprint,
                key2 = uiState.songs,
                key3 = calibrationVersion,
            ) {
                value = emotionStatus.failures.mapNotNull { (songId, failure) ->
                    val song = uiState.songs.firstOrNull { it.id == songId }
                        ?: return@mapNotNull null
                    val tags = runCatching { emotionViewModel.calibratedTagsOf(songId) }
                        .getOrDefault(emptyList())
                    cn.com.dcsgo.mihx.feature.user.FailedEmotionSong(
                        songId = songId,
                        title = song.title,
                        reason = failure.reason,
                        attempts = failure.attempts,
                        calibratedTags = tags,
                    )
                }
            }
            // 失败歌曲行 + songId → Song 映射（批量加歌单需要 Song 对象）
            val failedSongMap = emotionStatus.failures.keys
                .mapNotNull { id -> uiState.songs.firstOrNull { it.id == id }?.let { id to it } }
                .toMap()
            EmotionAnalysisRoute(
                state = EmotionAnalysisState(
                    analyzedCount = emotionStatus.analyzedCount,
                    totalCount = emotionStatus.totalCount,
                    scanning = emotionStatus.scanning,
                    paused = emotionStatus.paused,
                    currentSongTitle = emotionStatus.currentSongTitle,
                    lastSongMs = emotionStatus.lastSongMs,
                    avgSongMs = emotionStatus.avgSongMs,
                    correctedCount = emotionStatus.correctedCount,
                    failures = failedRows,
                    failedSongMap = failedSongMap,
                    playlists = uiState.playlists,
                ),
                actions = EmotionAnalysisActions(
                    onBack = navController::navigateUp,
                    onTogglePause = {
                        if (emotionStatus.scanning) {
                            emotionViewModel.pauseScan()
                            showToast("将在当前歌曲分析完后暂停")
                        } else {
                            emotionViewModel.resumeScan()
                            showToast("已继续分析")
                        }
                    },
                    onRetryFailed = {
                        emotionViewModel.retryFailedSongs()
                        showToast("已重新排队分析失败歌曲")
                    },
                    onCalibrateSong = { songId, words ->
                        // 全站"不像？标记"控制器（AppRoot CompositionLocal 提供），
                        // 2026-09-04 起失败歌曲(无分析行)标记会创建 user-only 记录
                        navCoroutineScope.launch {
                            val ok = emotionCorrectionController?.save(songId, words) ?: false
                            if (ok) {
                                // 标记不改变失败记录指纹，必须递增版本号触发 failedRows 重查，
                                // 否则列表 UI 不更新、返回页面才可见（2026-09-04 回归）
                                calibrationVersion++
                                emotionViewModel.refresh()
                                showToast("已记录你的标记")
                            } else {
                                showToast("标记失败，请重试")
                            }
                        }
                    },
                    onAddSongsToPlaylist = { songs, playlist ->
                        val added = playerViewModel.addSongsToPlaylist(playlist.id, songs.map { it.id })
                        showToast(
                            if (added > 0) "已将 $added 首歌曲添加到「${playlist.name}」"
                            else "这些歌曲已在「${playlist.name}」中",
                        )
                    },
                    onCreatePlaylistWithResult = playerViewModel::createPlaylist,
                ),
            )
        }

        composable(AppRoutes.SETTINGS) {
            SettingsRoute(
                state = SettingsRouteState(
                    globalUniformRandomEnabled = uiState.globalUniformRandomEnabled,
                    dailyListeningGoalMinutes = uiState.dailyListeningGoalMinutes,
                    // R-70：通知权限状态真正驱动设置页按钮（此前只持久化、无消费者）
                    playbackNotificationEnabled = uiState.playbackNotificationEnabled,
                ),
                actions = SettingsRouteActions(
                    onBack = navController::navigateUp,
                    onGlobalUniformRandomEnabledChange = { enabled ->
                        playerViewModel.setGlobalUniformRandomEnabled(enabled)
                        showToast(if (enabled) "已开启全局均匀随机" else "已关闭全局均匀随机")
                    },
                    onDailyListeningGoalMinutesChange = { minutes ->
                        playerViewModel.setDailyListeningGoalMinutes(minutes)
                        showToast(
                            if (minutes == 0) "已取消每日听歌时长目标"
                            else "已设置每日听歌时长目标：${minutes}分钟",
                        )
                    },
                    onRequestBluetoothPermission = {
                        permissionCoordinator.requestBluetoothConnectPermission {
                            playerViewModel.initializeBluetoothPlayback()
                            showToast("已开启蓝牙播放监听")
                        }
                    },
                    onRequestNotificationPermission = {
                        permissionCoordinator.requestNotificationPermission {
                            playerViewModel.setPlaybackNotificationEnabled(true)
                            // R-70：文案如实说明这是「通知权限」，不是通知开关
                            showToast("已授予通知权限")
                        }
                    },
                ),
            )
        }
    }
}
