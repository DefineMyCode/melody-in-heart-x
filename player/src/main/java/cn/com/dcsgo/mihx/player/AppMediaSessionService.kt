package cn.com.dcsgo.mihx.player

import android.app.PendingIntent
import android.content.Intent
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import cn.com.dcsgo.mihx.core.common.AppLogger
import cn.com.dcsgo.mihx.domain.playback.PlaybackRuntimeLifecycle
import cn.com.dcsgo.mihx.domain.repository.PlaylistResumeRepository
import cn.com.dcsgo.mihx.player.di.ApplicationScope
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Media3 playback service.
 *
 * Owns the ExoPlayer instance and exposes it through a Media3 MediaSession. The service relies on
 * MediaSessionService's default notification lifecycle and lets Media3 handle standard transport
 * commands against the playlist provided by the UI controller.
 */
@AndroidEntryPoint
class AppMediaSessionService : MediaSessionService() {

    companion object {
        private const val TAG = "AppMediaSessionService"
    }

    private var mediaSession: MediaSession? = null
    private var exoPlayer: ExoPlayer? = null
    private var playerListener: Player.Listener? = null

    @Inject
    lateinit var logger: AppLogger

    @Inject
    lateinit var playbackStateStore: PlaybackStateStore

    @Inject
    lateinit var playlistResumeRepository: PlaylistResumeRepository

    @Inject
    lateinit var playbackRuntimeLifecycle: PlaybackRuntimeLifecycle

    /** 进程级作用域:服务实例销毁后落盘协程仍需跑完,不能挂在服务自身的生命周期上。 */
    @Inject
    @ApplicationScope
    lateinit var applicationScope: CoroutineScope

    override fun onCreate() {
        super.onCreate()
        logger.info(TAG, "Service onCreate")
        createExoPlayer()
        playbackRuntimeLifecycle.onServiceCreated()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? {
        return mediaSession
    }

    override fun onDestroy() {
        logger.info(TAG, "Service onDestroy")
        val finalSnapshotJob = saveCurrentPlaybackSnapshot(PlaybackSnapshotSaveMode.DESTROY)
        try {
            if (!awaitFinalSnapshotFlush(finalSnapshotJob)) {
                logger.warning(TAG, "Final playback snapshot flush timed out")
            }
            // Service 是播放期运行时的最终所有者；ViewModel 清理不会提前走到这里。
            playbackRuntimeLifecycle.onServiceDestroyed()
        } finally {
            playerListener?.let { exoPlayer?.removeListener(it) }
            playerListener = null
            mediaSession?.release()
            mediaSession = null
            exoPlayer?.release()
            exoPlayer = null
            super.onDestroy()
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        logger.info(TAG, "Service onTaskRemoved")
        saveCurrentPlaybackSnapshot(PlaybackSnapshotSaveMode.TASK_REMOVED)
        super.onTaskRemoved(rootIntent)
    }

    private fun createExoPlayer() {
        exoPlayer = PlayerFactory.create(this)

        createMediaSession()
        setupPlayerListener()

        logger.info(TAG, "ExoPlayer and Media3 MediaSession created")
    }

    private fun createMediaSession() {
        val player = exoPlayer ?: return
        val launchIntent = packageManager.getLaunchIntentForPackage(packageName)
            ?.apply { flags = Intent.FLAG_ACTIVITY_SINGLE_TOP }
        val sessionActivity = PendingIntent.getActivity(
            this,
            0,
            launchIntent ?: Intent(Intent.ACTION_MAIN).setPackage(packageName),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        mediaSession = MediaSession.Builder(this, player)
            .setSessionActivity(sessionActivity)
            .build()

        logger.info(TAG, "Media3 MediaSession created")
    }

    private fun setupPlayerListener() {
        playerListener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                logger.debug(TAG, "onIsPlayingChanged: $isPlaying")
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                logger.debug(TAG, "onMediaItemTransition reason=$reason mediaId=${mediaItem?.mediaId}")
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                logger.debug(TAG, "onPlaybackStateChanged: $playbackState")
            }

            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int,
            ) {
                // 排查"开头卡顿重复"：服务端真实位置对，同曲内 oldMs - newMs 即听感回跳量
                logger.info(
                    TAG,
                    "position_discontinuity server: oldIndex=${oldPosition.mediaItemIndex} oldMs=${oldPosition.positionMs}" +
                        " newIndex=${newPosition.mediaItemIndex} newMs=${newPosition.positionMs} reason=$reason",
                )
            }
        }
        exoPlayer?.addListener(playerListener!!)
    }

    /**
     * 记录退出时的播放快照。
     *
     * 快照(歌曲与进度)必须在调用线程同步读取——ExoPlayer 只能在其应用线程访问。任务移除只保存位置；
     * 服务销毁才收尾歌单来源，并由调用方对返回的最终 Job 做有界等待。
     */
    private fun saveCurrentPlaybackSnapshot(mode: PlaybackSnapshotSaveMode) = run {
        val player = exoPlayer ?: return@run null
        val songId = player.currentMediaItem?.mediaId?.toIntOrNull() ?: return@run null
        val positionMs = player.currentPosition
        logger.debug(TAG, "saveCurrentPlaybackSnapshot: song=$songId position=${positionMs}ms")

        applicationScope.launch {
            playbackStateStore.persistCurrentPlaybackSnapshot(
                songId = songId,
                positionMs = positionMs,
            )
            if (mode.finalizePlaylistSource && playlistResumeRepository.recordCurrentSource(songId)) {
                logger.debug(TAG, "recordPlaylistResume: song=$songId")
            }
        }
    }
}
