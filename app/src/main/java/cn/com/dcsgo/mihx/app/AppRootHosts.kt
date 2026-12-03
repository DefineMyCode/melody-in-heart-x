package cn.com.dcsgo.mihx.app

import android.app.Activity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import cn.com.dcsgo.mihx.app.shell.AppShell
import cn.com.dcsgo.mihx.app.shell.SkinShellResolver
import cn.com.dcsgo.mihx.app.shell.SkinSwitcherStore
import cn.com.dcsgo.mihx.app.shell.withGridLayout
import cn.com.dcsgo.mihx.core.model.ThemeVariant
import cn.com.dcsgo.mihx.ui.components.AutoDismissToasts
import cn.com.dcsgo.mihx.ui.components.EmotionCorrectionController
import cn.com.dcsgo.mihx.ui.components.LocalEmotionCorrectionController
import cn.com.dcsgo.mihx.ui.components.ToastHost
import cn.com.dcsgo.mihx.ui.components.ToastHostState
import cn.com.dcsgo.mihx.ui.theme.LocalPlaybackPanelTokens
import cn.com.dcsgo.mihx.ui.theme.MusicplayerTheme
import cn.com.dcsgo.mihx.ui.theme.PlaybackPanelTokens

/** 皮肤外壳 + 播放面板覆盖的状态与回调持有者（见 [rememberSkinShellState]）。 */
internal class SkinShellState(
    val shell: AppShell,
    val currentSkinId: String,
    val panelCoverSize: Float?,
    val panelCoverCorner: Float?,
    val gridLayoutEnabled: Boolean,
    val onSkinSelected: (String) -> Unit,
    val onGridLayoutChange: (Boolean) -> Unit,
    val onPanelCoverSizeChange: (Float) -> Unit,
    val onPanelCoverCornerChange: (Float) -> Unit,
)

/** 样式切换持久化：当前选中 skinId + 播放面板封面尺寸/圆角的覆盖，按 skinId 分键存 SharedPreferences。 */
@Composable
internal fun rememberSkinShellState(context: android.content.Context): SkinShellState {
    val skinStore = remember(context) { SkinSwitcherStore(context.applicationContext) }
    var currentSkinId by remember {
        mutableStateOf(
            skinStore.activeId()
                ?.takeIf { id -> SkinShellResolver.knownSkins.any { it.id == id } }
                ?: SkinShellResolver.DEFAULT_SKIN_ID,
        )
    }
    var panelCoverSize by remember { mutableStateOf<Float?>(skinStore.panelCoverSize(currentSkinId)) }
    var panelCoverCorner by remember { mutableStateOf<Float?>(skinStore.panelCoverCorner(currentSkinId)) }
    var gridLayoutEnabled by remember { mutableStateOf(skinStore.gridLayoutEnabled()) }
    val shell: AppShell = remember(currentSkinId, gridLayoutEnabled) {
        SkinShellResolver.resolveById(currentSkinId).withGridLayout(gridLayoutEnabled)
    }
    return SkinShellState(
        shell = shell,
        currentSkinId = currentSkinId,
        panelCoverSize = panelCoverSize,
        panelCoverCorner = panelCoverCorner,
        gridLayoutEnabled = gridLayoutEnabled,
        onSkinSelected = { id ->
            currentSkinId = id
            skinStore.setActiveId(id)
            panelCoverSize = skinStore.panelCoverSize(id)
            panelCoverCorner = skinStore.panelCoverCorner(id)
        },
        onGridLayoutChange = { enabled ->
            gridLayoutEnabled = enabled
            skinStore.setGridLayoutEnabled(enabled)
        },
        onPanelCoverSizeChange = { v ->
            panelCoverSize = v
            skinStore.setPanelCoverSize(currentSkinId, v)
        },
        onPanelCoverCornerChange = { v ->
            panelCoverCorner = v
            skinStore.setPanelCoverCorner(currentSkinId, v)
        },
    )
}

/** 主题与两个 CompositionLocal 提供器（播放面板令牌 / 情绪校准入口）的集中包装。 */
@Composable
internal fun AppRootThemeHost(
    isDarkTheme: Boolean,
    themeVariant: ThemeVariant,
    panelOverride: PlaybackPanelTokens,
    emotionCorrectionController: EmotionCorrectionController,
    content: @Composable () -> Unit,
) {
    MusicplayerTheme(darkTheme = isDarkTheme, variant = themeVariant) {
        SyncSystemBarsAppearance(isDarkTheme)
        CompositionLocalProvider(LocalPlaybackPanelTokens provides panelOverride) {
            CompositionLocalProvider(LocalEmotionCorrectionController provides emotionCorrectionController) {
                content()
            }
        }
    }
}

/** 全局覆盖层：Toast 宿主 + 自动消失 + 启动遮罩。 */
@Composable
internal fun AppRootOverlays(
    toastHost: ToastHostState,
    isLoading: Boolean,
) {
    ToastHost(toastHost = toastHost)
    AutoDismissToasts(toastHost = toastHost, durationMs = 2000L)
    // 启动加载阶段：覆盖一层启动画面，避免加载中露出未就绪的界面
    if (isLoading) {
        LoadingSplash()
    }
}

@Composable
private fun SyncSystemBarsAppearance(darkTheme: Boolean) {
    val view = LocalView.current
    val context = LocalContext.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (context as? Activity)?.window ?: return@SideEffect
            WindowCompat.getInsetsController(window, view).isAppearanceLightStatusBars = !darkTheme
        }
    }
}

@Composable
private fun LoadingSplash() {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = "启动中...",
            color = Color.White.copy(alpha = 0.6f),
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}
