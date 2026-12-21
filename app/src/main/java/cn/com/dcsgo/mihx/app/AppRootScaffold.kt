package cn.com.dcsgo.mihx.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.compose.currentBackStackEntryAsState
import cn.com.dcsgo.mihx.app.emotion.EmotionViewModel
import cn.com.dcsgo.mihx.app.mood.MoodTimeSlotViewModel
import cn.com.dcsgo.mihx.app.permissions.PermissionCoordinator
import cn.com.dcsgo.mihx.app.playlist.PlaylistResumeViewModel

import cn.com.dcsgo.mihx.app.shell.PlayerEntry
import cn.com.dcsgo.mihx.app.theme.SettingsViewModel
import cn.com.dcsgo.mihx.core.model.Song
import cn.com.dcsgo.mihx.feature.player.PlayerViewModel
import cn.com.dcsgo.mihx.navigation.AppRoutes
import cn.com.dcsgo.mihx.ui.components.ToastHostState

/**
 * AppRoot 的外壳接线：AppScaffold（底部导航/迷你播放条）+ AppNavHost（各 feature 路由）。
 *
 * 从 AppRoot 抽离，AppRoot 只保留状态编排与三处宿主（主题、播放抽屉、覆盖层）的装配。
 * 只做接线组合，行为与原内联实现一致。
 */
@Composable
internal fun AppRootScaffold(
    navController: NavHostController,
    skin: SkinShellState,
    playerViewModel: PlayerViewModel,
    mediaMetadataViewModel: AppMediaMetadataViewModel,
    settingsViewModel: SettingsViewModel,
    playlistResumeViewModel: PlaylistResumeViewModel,
    emotionViewModel: EmotionViewModel,
    moodTimeSlotViewModel: MoodTimeSlotViewModel,
    permissionCoordinator: PermissionCoordinator,
    toastHost: ToastHostState,
    sharedLibrarySongs: List<Song>,
    miniPlayerHiddenBySheet: Boolean,
    onShowQueue: () -> Unit,
    onOpenPlayerSheet: () -> Unit,
    deleteSongWithToast: (Int) -> Unit,
) {
    val uiState by playerViewModel.uiState.collectAsStateWithLifecycle()
    val activeRoute = navController.currentBackStackEntryAsState().value?.destination?.route
    val themeMode by settingsViewModel.themeMode.collectAsStateWithLifecycle()
    val themeVariant by settingsViewModel.themeVariant.collectAsStateWithLifecycle()
    val screenOrientationMode by settingsViewModel.screenOrientationMode.collectAsStateWithLifecycle()
    val lyricFontScale by settingsViewModel.lyricFontScale.collectAsStateWithLifecycle()

    AppScaffold(
        shell = skin.shell,
        activeRoute = activeRoute,
        currentSong = uiState.currentSong,
        isPlaying = uiState.isPlaying,
        positionMs = playerViewModel.positionMs,
        durationMs = uiState.durationMs,
        // P3：抽屉打开时隐藏迷你条——否则同一首歌出现两处控制，且底层条目被遮挡
        miniPlayerHiddenBySheet = miniPlayerHiddenBySheet,
        onTabSelected = { tab ->
            navController.navigate(tab.route) {
                popUpTo(navController.graph.findStartDestination().id) {
                    saveState = true
                }
                launchSingleTop = true
                restoreState = true
            }
        },
        onPlayPauseClick = playerViewModel::togglePlayPause,
        onPreviousClick = playerViewModel::playPrevious,
        onNextClick = playerViewModel::playNext,
        // 双页样式、队列为空:入口条触发随心播放(逻辑与播放页 FAB 同源,照抄 NowPlayingSurface)。
        onLuckyPlayClick = {
            // R-31：先结算旧来源再起播——顺序反了会把新歌记成旧歌单的续播位置
            playlistResumeViewModel.switchSource(null, uiState.currentSong?.id)
            playerViewModel.playRandomQueue { started, moodSlotName ->
                if (started) {
                    // 情境化随心播放归因(§4.5):让"这首歌为什么被选中"可解释
                    moodSlotName?.let { slotName ->
                        toastHost.showToast("已按「$slotName」为你随机播放")
                    }
                } else {
                    toastHost.showToast("还没有可播放的音乐，请先导入歌曲吧~")
                }
            }
        },
        onNavigateToHome = {
            // P3：抽屉型骨架没有"播放页 Tab"，迷你条点击的语义变成"拉起抽屉"；
            // 默认骨架（TAB）保持原语义不变（导航到播放页）。
            if (skin.shell.playerEntry == PlayerEntry.SHEET) {
                onOpenPlayerSheet()
            } else {
                navController.navigate(AppRoutes.HOME) {
                    popUpTo(navController.graph.findStartDestination().id) {
                        saveState = true
                    }
                    launchSingleTop = true
                    restoreState = true
                }
            }
        },
        // 全屏歌词页不响应横滑，避免误切底部 Tab
        swipeEnabled = activeRoute != AppRoutes.LYRICS,
    ) {
        AppNavHost(
            navController = navController,
            shell = skin.shell,
            uiState = uiState,
            playerViewModel = playerViewModel,
            permissionCoordinator = permissionCoordinator,
            onShowQueue = onShowQueue,
            // 全库分组（抽屉内的歌手/专辑详情也要用，故在 AppRoot 算一次）
            sharedLibrarySongs = sharedLibrarySongs,
            themeMode = themeMode,
            onThemeModeChange = settingsViewModel::setThemeMode,
            themeVariant = themeVariant,
            onThemeVariantChange = settingsViewModel::setThemeVariant,
            screenOrientationMode = screenOrientationMode,
            onScreenOrientationModeChange = settingsViewModel::setScreenOrientationMode,
            lyricFontScale = lyricFontScale,
            onLyricFontScaleChange = settingsViewModel::setLyricFontScale,
            loadLyrics = mediaMetadataViewModel::lyricsFor,
            loadSongInfo = mediaMetadataViewModel::songInfo,
            showToast = toastHost::showToast,
            deleteSongWithToast = deleteSongWithToast,
            playlistResumeViewModel = playlistResumeViewModel,
            emotionViewModel = emotionViewModel,
            moodTimeSlotViewModel = moodTimeSlotViewModel,
            // 样式切换:从 AppRoot 把"当前选中 id / 切样式回调 / 播放面板覆盖回调"
            // 透传到样式切换页(SKIN_SWITCHER 路由)。
            currentSkinId = skin.currentSkinId,
            onSkinSelected = skin.onSkinSelected,
            panelCoverSizeOverride = skin.panelCoverSize,
            panelCoverCornerOverride = skin.panelCoverCorner,
            onPanelCoverSizeChange = skin.onPanelCoverSizeChange,
            onPanelCoverCornerChange = skin.onPanelCoverCornerChange,
            gridLayoutEnabled = skin.gridLayoutEnabled,
            onGridLayoutChange = skin.onGridLayoutChange,
        )
    }
}
