package cn.com.dcsgo.mihx.domain.playback

import cn.com.dcsgo.mihx.core.model.Song

data class ControllerQueuePlan(
    val songs: List<Song>,
    val startIndex: Int,
    /** 每个 controller 媒体项在完整业务队列中的原始索引；空列表表示调用方未提供映射。 */
    val sourceQueueIndices: List<Int> = emptyList(),
) {
    val remainingAfterStart: Int
        get() = songs.size - startIndex - 1
}
