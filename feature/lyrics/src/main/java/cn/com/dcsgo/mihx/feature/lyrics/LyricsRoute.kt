package cn.com.dcsgo.mihx.feature.lyrics

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import cn.com.dcsgo.mihx.core.model.Lyrics
import cn.com.dcsgo.mihx.core.model.Song
import kotlinx.coroutines.flow.StateFlow

@Stable
data class LyricsRouteState(
    val currentSong: Song?,
    /**
     * 播放位置（毫秒）**窄流**。
     *
     * 评审 2026-11-20 · M-11：原先这里放的是 `currentPositionMs: Long`（每 200ms
     * 一个新值），调用方用 `collectAsStateWithLifecycle().value` 读取组合时快照，
     * 让歌词分支在每次 position 发射时整体重组，无法将重组范围收缩到歌词高亮叶子节点。
     * 现在传窄流，由**叶子节点**（LyricsView）自己订阅，重组范围收缩到歌词内容。
     */
    val currentPositionMs: StateFlow<Long>,
    val isPlaying: Boolean,
    val fontScale: Float = 1f,
)

@Stable
data class LyricsRouteActions(
    val onBackClick: () -> Unit,
    val onSeekTo: (Long) -> Unit,
    val onFontScaleChange: (Float) -> Unit = {},
)

/**
 * 歌词加载状态：区分"加载中"与"确实没有歌词"。
 *
 * 评审 2026-12-21 · R-76：原先加载中与无歌词都是 [Lyrics.EMPTY]，
 * 页面无法区分"还在读歌词文件"和"这首歌没有歌词"。
 */
private sealed interface LyricsLoadState {
    /** 正在加载歌词 */
    object Loading : LyricsLoadState

    /** 加载结束；歌词为空表示这首歌确实没有歌词 */
    data class Ready(val lyrics: Lyrics) : LyricsLoadState
}

@Composable
fun LyricsRoute(
    state: LyricsRouteState,
    actions: LyricsRouteActions,
    loadLyrics: suspend (Song) -> Lyrics,
) {
    val song = state.currentSong

    // 加载 key 必须同时包含音频 URI 与内嵌歌词 URI：只含音频 URI 时，同一首歌
    // 换了内嵌歌词文件不会重新加载（评审 2026-12-21 · R-76）。
    val loadKey: String? = remember(song) {
        song?.let { "${it.uri}|${it.lrcUri}" }
    }

    var loadState by remember(loadKey) { mutableStateOf<LyricsLoadState>(LyricsLoadState.Loading) }

    LaunchedEffect(loadKey) {
        loadState = LyricsLoadState.Loading
        val loaded = song?.let { loadLyrics(it) } ?: Lyrics.EMPTY
        loadState = LyricsLoadState.Ready(loaded)
    }

    val lyrics = (loadState as? LyricsLoadState.Ready)?.lyrics ?: Lyrics.EMPTY
    val isLoading = loadState is LyricsLoadState.Loading

    LyricsScreen(
        currentSong = state.currentSong,
        lyrics = lyrics,
        currentPositionMs = state.currentPositionMs,
        isPlaying = state.isPlaying,
        fontScale = state.fontScale,
        onFontScaleChange = actions.onFontScaleChange,
        onBackClick = actions.onBackClick,
        onSeekTo = actions.onSeekTo,
        isLoading = isLoading,
        songKey = loadKey,
    )
}
