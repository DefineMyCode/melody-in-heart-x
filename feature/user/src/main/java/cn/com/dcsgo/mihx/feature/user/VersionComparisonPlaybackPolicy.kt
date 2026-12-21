package cn.com.dcsgo.mihx.feature.user

internal fun canSeekInVersionComparison(currentSongId: Int?, versionIds: Collection<Int>): Boolean =
    currentSongId != null && currentSongId in versionIds
