package cn.com.dcsgo.mihx.feature.player

import cn.com.dcsgo.mihx.core.common.CoroutineDispatchers
import cn.com.dcsgo.mihx.domain.playback.PlaybackRuntimeLifecycle
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Inject
import javax.inject.Singleton

/** 应用单例：ViewModel 与 MediaSessionService 共享同一个播放运行时。 */
@Singleton
class PlayerRuntimeOwner @Inject constructor(
    runtimeFactory: PlayerRuntimeFactory,
    dispatchers: CoroutineDispatchers,
) : PlaybackRuntimeLifecycle {
    private val ownership = PlaybackRuntimeOwner(
        dispatcher = dispatchers.main,
        createRuntime = runtimeFactory::create,
        startRuntime = { runtime, requestServiceStart ->
            runtime.start(requestServiceStart)
        },
        releaseRuntime = PlayerRuntime::onCleared,
    )

    internal fun acquireForViewModel(): PlayerRuntime = ownership.acquireClient()

    internal fun onViewModelCleared(runtime: PlayerRuntime) {
        ownership.releaseClient(runtime)
    }

    override fun onServiceCreated() {
        ownership.attachService()
    }

    override fun onServiceDestroyed() {
        ownership.detachService()
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class PlayerRuntimeOwnerModule {
    @Binds
    abstract fun bindPlaybackRuntimeLifecycle(owner: PlayerRuntimeOwner): PlaybackRuntimeLifecycle
}
