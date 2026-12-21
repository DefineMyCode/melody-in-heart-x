package cn.com.dcsgo.mihx.feature.user

/** 随机池统计版本：统计表或曲库规模变化后，已打开的编辑弹窗也必须重算。 */
internal data class MoodPoolStatsVersion(
    val tagCounts: Map<String, Int>,
    val librarySize: Int,
)
