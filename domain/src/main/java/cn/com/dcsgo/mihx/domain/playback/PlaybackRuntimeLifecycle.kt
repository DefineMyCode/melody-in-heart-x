package cn.com.dcsgo.mihx.domain.playback

/**
 * MediaSessionService 与界面共享播放运行时的生命周期边界。
 *
 * 由应用级 RuntimeOwner 实现，避免 player 模块反向依赖 feature 模块。
 */
interface PlaybackRuntimeLifecycle {
    fun onServiceCreated()

    fun onServiceDestroyed()
}
