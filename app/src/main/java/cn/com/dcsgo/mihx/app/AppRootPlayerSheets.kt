package cn.com.dcsgo.mihx.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cn.com.dcsgo.mihx.app.player.NowPlayingSurface
import cn.com.dcsgo.mihx.app.player.PlayerQueueSheetHost
import cn.com.dcsgo.mihx.app.player.PlayerSheetHost
import cn.com.dcsgo.mihx.app.player.SongPlaybackStrategy
import cn.com.dcsgo.mihx.app.player.playWith
import cn.com.dcsgo.mihx.app.playlist.PlaylistResumeViewModel
import cn.com.dcsgo.mihx.app.shell.PlayerSheetContent
import cn.com.dcsgo.mihx.app.shell.previousPlayerSheetContent
import cn.com.dcsgo.mihx.app.theme.SettingsViewModel
import cn.com.dcsgo.mihx.core.model.Song
import cn.com.dcsgo.mihx.feature.lyrics.LyricsRoute
import cn.com.dcsgo.mihx.feature.lyrics.LyricsRouteActions
import cn.com.dcsgo.mihx.feature.lyrics.LyricsRouteState
import cn.com.dcsgo.mihx.feature.player.PlayerViewModel
import cn.com.dcsgo.mihx.feature.playlist.AlbumDetailRoute
import cn.com.dcsgo.mihx.feature.playlist.AlbumDetailRouteActions
import cn.com.dcsgo.mihx.feature.playlist.AlbumDetailRouteState
import cn.com.dcsgo.mihx.feature.playlist.ArtistDetailRoute
import cn.com.dcsgo.mihx.feature.playlist.ArtistDetailRouteActions
import cn.com.dcsgo.mihx.feature.playlist.ArtistDetailRouteState
import cn.com.dcsgo.mihx.ui.components.ToastHostState

/**
 * 全局播放抽屉（PlayerSheetHost）+ 播放队列 sheet（PlayerQueueSheetHost）的编排。
 *
 * 抽屉是**浮层**、不进导航栈；内部维护单层内容（播放页/歌词/歌手/专辑），
 * 返回键由抽屉自己消费（详见 AppRoot 原注释与 P3 文档）。抽成独立 Composable
 * 后 AppRoot 只负责装配，不再内联这段长编排。
 */
@Composable
internal fun AppRootPlayerSheets(
    playerViewModel: PlayerViewModel,
    mediaMetadataViewModel: AppMediaMetadataViewModel,
    playlistResumeViewModel: PlaylistResumeViewModel,
    settingsViewModel: SettingsViewModel,
    toastHost: ToastHostState,
    sharedLibrarySongs: List<Song>,
    lyricFontScale: Float,
    showPlayerSheet: Boolean,
    onShowPlayerSheetChange: (Boolean) -> Unit,
    sheetContent: PlayerSheetContent,
    onSheetContentChange: (PlayerSheetContent) -> Unit,
    showQueueSheet: Boolean,
    onShowQueueSheetChange: (Boolean) -> Unit,
    deleteSongWithToast: (Int) -> Unit,
) {
    val uiState by playerViewModel.uiState.collectAsStateWithLifecycle()

    PlayerSheetHost(
        isShown = showPlayerSheet,
        // sheet 内挂焦点协调的 ToastHost:只让聚焦窗口画,不双 toast 也不被遮(2026-10-01)。
        toastHost = toastHost,
        // 返回：先退一层内容（详情 → 播放页），退到底才关抽屉。
        onDismiss = {
            val previous = previousPlayerSheetContent(sheetContent)
            if (previous != null) {
                onSheetContentChange(previous)
            } else {
                onShowPlayerSheetChange(false)
            }
        },
        // 系统返回键：抽屉内还有上一层（详情/歌词）时，退回上一层而不是关抽屉。
        hasInnerContent = previousPlayerSheetContent(sheetContent) != null,
        onBackToPreviousContent = {
            onSheetContentChange(previousPlayerSheetContent(sheetContent) ?: PlayerSheetContent.Player)
        },
    ) {
        when (val page = sheetContent) {
            is PlayerSheetContent.Player -> NowPlayingSurface(
                playerViewModel = playerViewModel,
                uiState = uiState,
                onShowQueue = { onShowQueueSheetChange(true) },
                loadSongInfo = mediaMetadataViewModel::songInfo,
                showToast = toastHost::showToast,
                deleteSongWithToast = deleteSongWithToast,
                playlistResumeViewModel = playlistResumeViewModel,
                topContentPaddingDp = 16.dp,
                onNavigateToLyrics = { onSheetContentChange(PlayerSheetContent.Lyrics) },
                onNavigateToArtist = { artistName ->
                    onSheetContentChange(PlayerSheetContent.Artist(artistName))
                },
                onNavigateToAlbum = { albumName ->
                    onSheetContentChange(PlayerSheetContent.Album(albumName))
                },
            )

            is PlayerSheetContent.Lyrics -> LyricsRoute(
                state = LyricsRouteState(
                    currentSong = uiState.currentSong,
                    currentPositionMs = playerViewModel.positionMs,
                    isPlaying = uiState.isPlaying,
                    fontScale = lyricFontScale,
                ),
                actions = LyricsRouteActions(
                    onBackClick = { onSheetContentChange(PlayerSheetContent.Player) },
                    onSeekTo = playerViewModel::seekTo,
                    onFontScaleChange = settingsViewModel::setLyricFontScale,
                ),
                loadLyrics = mediaMetadataViewModel::lyricsFor,
            )

            // `key(名字)`：详情页内部分段选择器是 rememberSaveable，抽屉里详情共用一个组合槽，
            // 不加 key 的话从专辑 A 切到 B 会沿用 A 的分段。加 key 后换页即换槽，保存态自然重置。
            is PlayerSheetContent.Artist -> key(page.name) {
                ArtistDetailRoute(
                    state = ArtistDetailRouteState(
                        artistName = page.name,
                        songs = sharedLibrarySongs,
                        playlists = uiState.playlists,
                        currentSong = uiState.currentSong,
                        isPlaying = uiState.isPlaying,
                    ),
                    actions = ArtistDetailRouteActions(
                        onBack = { onSheetContentChange(PlayerSheetContent.Player) },
                        onSongClick = { song, contextSongs ->
                            // R-31：先结算旧来源再起播——顺序反了会把新歌记成旧歌单的续播位置
                            playlistResumeViewModel.switchSource(null, uiState.currentSong?.id)
                            playerViewModel.playWith(song, SongPlaybackStrategy.scope(contextSongs))
                        },
                        onAlbumClick = { albumName ->
                            onSheetContentChange(PlayerSheetContent.Album(albumName))
                        },
                        onAddSongToPlaylist = { song, playlist ->
                            playerViewModel.addSongToPlaylist(playlist.id, song.id)
                        },
                        onAddSongsToPlaylist = { songs, playlist ->
                            songs.count { song ->
                                playerViewModel.addSongToPlaylist(playlist.id, song.id)
                            }
                        },
                        onCreatePlaylistWithResult = playerViewModel::createPlaylist,
                    ),
                    loadSongInfo = mediaMetadataViewModel::songInfo,
                    showToast = toastHost::showToast,
                )
            }

            is PlayerSheetContent.Album -> key(page.name) {
                AlbumDetailRoute(
                    state = AlbumDetailRouteState(
                        albumName = page.name,
                        songs = sharedLibrarySongs,
                        playlists = uiState.playlists,
                        currentSong = uiState.currentSong,
                        isPlaying = uiState.isPlaying,
                    ),
                    actions = AlbumDetailRouteActions(
                        onBack = { onSheetContentChange(PlayerSheetContent.Player) },
                        onSongClick = { song, contextSongs ->
                            // R-31：先结算旧来源再起播——顺序反了会把新歌记成旧歌单的续播位置
                            playlistResumeViewModel.switchSource(null, uiState.currentSong?.id)
                            playerViewModel.playWith(song, SongPlaybackStrategy.scope(contextSongs))
                        },
                        onAlbumClick = { albumName ->
                            onSheetContentChange(PlayerSheetContent.Album(albumName))
                        },
                        onAddSongToPlaylist = { song, playlist ->
                            playerViewModel.addSongToPlaylist(playlist.id, song.id)
                        },
                        onAddSongsToPlaylist = { songs, playlist ->
                            songs.count { song ->
                                playerViewModel.addSongToPlaylist(playlist.id, song.id)
                            }
                        },
                        onCreatePlaylistWithResult = playerViewModel::createPlaylist,
                    ),
                    loadSongInfo = mediaMetadataViewModel::songInfo,
                    showToast = toastHost::showToast,
                )
            }
        }
    }

    PlayerQueueSheetHost(
        playQueue = uiState.playQueue,
        isShown = showQueueSheet,
        // 同抽屉:队列 sheet 内也挂焦点协调的 ToastHost。
        toastHost = toastHost,
        currentSongId = uiState.currentSong?.id,
        onSongClick = { index ->
            playerViewModel.playQueueItem(index)
            onShowQueueSheetChange(false)
        },
        onRemoveSong = { index ->
            playerViewModel.removeFromPlayQueueAt(index)
            toastHost.showToast("已从播放队列移除")
        },
        onClearQueue = {
            playerViewModel.clearPlayQueue()
            toastHost.showToast("播放队列已清空")
        },
        onDismiss = { onShowQueueSheetChange(false) },
    )
}
