package cn.com.dcsgo.mihx.feature.lyrics

import androidx.compose.runtime.Composable
import cn.com.dcsgo.mihx.core.model.Lyrics
import cn.com.dcsgo.mihx.core.model.Song
import cn.com.dcsgo.mihx.ui.lyrics.LyricsView
import kotlinx.coroutines.flow.StateFlow

@Composable
fun LyricsScreen(
    currentSong: Song?,
    lyrics: Lyrics,
    currentPositionMs: StateFlow<Long>,
    isPlaying: Boolean,
    fontScale: Float = 1f,
    onFontScaleChange: (Float) -> Unit = {},
    onBackClick: () -> Unit,
    onSeekTo: (Long) -> Unit,
    /** 歌词是否仍在加载：加载中与「确实没有歌词」必须区分开（R-76）。 */
    isLoading: Boolean = false,
    /** 歌曲标识：变化时重置歌词列表状态（滚动位置等），避免上一首的状态泄漏（R-76）。 */
    songKey: String? = null,
) {
    LyricsView(
        songTitle = currentSong?.title.orEmpty(),
        songArtist = currentSong?.artist.orEmpty(),
        lyrics = lyrics,
        positionMs = currentPositionMs,
        isPlaying = isPlaying,
        onBackClick = onBackClick,
        onSeekTo = onSeekTo,
        fontScale = fontScale,
        onFontScaleChange = onFontScaleChange,
        isLoading = isLoading,
        songKey = songKey,
    )
}
