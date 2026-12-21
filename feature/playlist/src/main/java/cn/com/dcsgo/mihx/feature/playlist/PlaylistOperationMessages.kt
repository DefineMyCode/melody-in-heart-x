package cn.com.dcsgo.mihx.feature.playlist

internal fun songAddedToPlaylistMessage(added: Boolean, playlistName: String): String =
    if (added) "已添加到「$playlistName」" else "未能添加到「$playlistName」"
