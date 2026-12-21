package cn.com.dcsgo.mihx.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddCircleOutline
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cn.com.dcsgo.mihx.core.model.Playlist
import cn.com.dcsgo.mihx.core.model.Song
import cn.com.dcsgo.mihx.core.ui.R

// ─────────────────────────────────────────────────────────────────
// 添加到歌单对话框(批量/单曲) — 从 feature/playlist 上移到 :core:ui,
// 供曲库/本地音乐/情绪分析详情页等全项目统一复用.
// ─────────────────────────────────────────────────────────────────

// 批量添加到歌单 Dialog
// ─────────────────────────────────────────────────────────────────

@Composable
fun BatchAddToPlaylistDialog(
    songs: List<Song>,
    playlists: List<Playlist>,
    onDismiss: () -> Unit,
    onSelectPlaylist: (Playlist) -> Unit,
    onCreatePlaylist: (String) -> Playlist? = { _ -> null },
) {
    var showCreateInput by remember { mutableStateOf(false) }
    var newPlaylistName by remember { mutableStateOf("") }

    // 评审 2026-10-27 · M-12：成员判定改用 **Set**。
    // 原先 `songs.count { it.id in playlist.songIds }` 是 O(歌数 × 歌单歌曲数) ——
    // `playlist.songIds` 是 List，`in` 是线性扫描。批量加 300 首到 2000 首的歌单
    // = 每个歌单行 60 万次比较，屏幕上 10 个歌单就是 600 万次/帧；
    // 而且未 memoize，每次重组（打字、滚动）都重算 → 弹窗掉帧。
    val songIds = remember(songs) { songs.mapTo(mutableSetOf()) { it.id } }

    LaunchedEffect(playlists.isEmpty()) {
        if (playlists.isNotEmpty()) showCreateInput = false
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("添加到歌单") },
        text = {
            Column {
                Text(
                    text = "将 ${songs.size} 首歌曲添加到：",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(bottom = 12.dp)
                )
                HorizontalDivider()
                Spacer(modifier = Modifier.height(8.dp))
                if (playlists.isEmpty() && !showCreateInput) {
                    Text(
                        text = "还没有歌单，创建一个吧~",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 12.dp)
                    )
                } else if (playlists.isNotEmpty() && !showCreateInput) {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(300.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        items(playlists, key = { "batch_dlg_${it.id}" }) { playlist ->
                            // M-12：歌单歌曲 id 也转 Set，成员判定 O(1)
                            val playlistIds = remember(playlist.songIds) { playlist.songIds.toSet() }
                            val alreadyInCount = songIds.count { it in playlistIds }
                            val allAlreadyIn = alreadyInCount == songs.size

                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .then(
                                        if (allAlreadyIn) Modifier
                                        else Modifier
                                            .clickable(enabled = !allAlreadyIn) { onSelectPlaylist(playlist) }
                                    )
                                    .padding(vertical = 12.dp, horizontal = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = playlist.name,
                                        style = MaterialTheme.typography.bodyLarge,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = buildString {
                                            append("${playlist.songCount} 首歌曲")
                                            if (alreadyInCount > 0 && !allAlreadyIn) {
                                                append(" · ${songs.size - alreadyInCount} 首待添加")
                                            }
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                if (allAlreadyIn) {
                                    Text(
                                        text = "全部已存在",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                } else if (alreadyInCount > 0) {
                                    Text(
                                        text = "部分已存在",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Medium,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                } else {
                                    Icon(
                                        painter = painterResource(R.drawable.list_alt_add_24),
                                        contentDescription = "添加",
                                        modifier = Modifier.size(20.dp),
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                }
                            }
                        }
                    }
                }

                PlaylistCreateInlineSection(
                    showCreateInput = showCreateInput,
                    newPlaylistName = newPlaylistName,
                    existingNames = playlists.map { it.name },
                    onShowCreateChange = { showCreateInput = it },
                    onNameChange = { newPlaylistName = it },
                    onCreate = { name ->
                        val newPlaylist = onCreatePlaylist(name)
                        if (newPlaylist != null) {
                            onSelectPlaylist(newPlaylist)
                            true
                        } else {
                            false
                        }
                    },
                    onCancel = {
                        showCreateInput = false
                        newPlaylistName = ""
                    }
                )
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("关闭") }
        }
    )
}

// 单首歌曲添加到歌单 Dialog
// ─────────────────────────────────────────────────────────────────

@Composable
fun SingleSongAddToPlaylistDialog(
    song: Song,
    playlists: List<Playlist>,
    onDismiss: () -> Unit,
    onSelectPlaylist: (Playlist) -> Unit,
    onCreatePlaylist: (String) -> Playlist? = { _ -> null },
) {
    var showCreateInput by remember { mutableStateOf(false) }
    var newPlaylistName by remember { mutableStateOf("") }

    LaunchedEffect(playlists.isEmpty()) {
        if (playlists.isNotEmpty()) showCreateInput = false
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("添加到歌单") },
        text = {
            Column {
                Text(
                    text = "将「${song.title}」添加到：",
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(bottom = 12.dp)
                )
                HorizontalDivider()
                Spacer(modifier = Modifier.height(8.dp))
                if (playlists.isEmpty() && !showCreateInput) {
                    Text(
                        text = "还没有歌单，创建一个吧~",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 12.dp)
                    )
                } else if (playlists.isNotEmpty() && !showCreateInput) {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(300.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        items(playlists, key = { "single_dlg_${it.id}" }) { playlist ->
                            // M-12：歌单歌曲 id 转 Set，成员判定 O(1) 而非 O(歌单歌曲数)
                            val playlistIds = remember(playlist.songIds) { playlist.songIds.toSet() }
                            val alreadyIn = song.id in playlistIds
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .then(
                                        if (alreadyIn) Modifier
                                        else Modifier
                                            .clickable(enabled = !alreadyIn) { onSelectPlaylist(playlist) }
                                    )
                                    .padding(vertical = 12.dp, horizontal = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = playlist.name,
                                        style = MaterialTheme.typography.bodyLarge,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "${playlist.songCount} 首歌曲",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                if (alreadyIn) {
                                    Icon(
                                        imageVector = Icons.Default.CheckCircle,
                                        contentDescription = "已存在",
                                        modifier = Modifier.size(20.dp),
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                } else {
                                    Icon(
                                        painter = painterResource(R.drawable.list_alt_add_24),
                                        contentDescription = "添加",
                                        modifier = Modifier.size(20.dp),
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                }
                            }
                        }
                    }
                }

                PlaylistCreateInlineSection(
                    showCreateInput = showCreateInput,
                    newPlaylistName = newPlaylistName,
                    existingNames = playlists.map { it.name },
                    onShowCreateChange = { showCreateInput = it },
                    onNameChange = { newPlaylistName = it },
                    onCreate = { name ->
                        val newPlaylist = onCreatePlaylist(name)
                        if (newPlaylist != null) {
                            onSelectPlaylist(newPlaylist)
                            true
                        } else {
                            false
                        }
                    },
                    onCancel = {
                        showCreateInput = false
                        newPlaylistName = ""
                    }
                )
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("关闭") }
        }
    )
}

// 共享的内联新建歌单区域
// ─────────────────────────────────────────────────────────────────

@Composable
internal fun PlaylistCreateInlineSection(
    showCreateInput: Boolean,
    newPlaylistName: String,
    existingNames: Collection<String>,
    onShowCreateChange: (Boolean) -> Unit,
    onNameChange: (String) -> Unit,
    onCreate: (String) -> Boolean,
    onCancel: () -> Unit,
) {
    val duplicateName = isDuplicatePlaylistName(newPlaylistName, existingNames)
    if (showCreateInput) {
        Spacer(modifier = Modifier.height(4.dp))
        OutlinedTextField(
            value = newPlaylistName,
            onValueChange = onNameChange,
            placeholder = { Text("歌单名称", style = MaterialTheme.typography.bodyMedium) },
            singleLine = true,
            isError = duplicateName,
            supportingText = {
                if (duplicateName) Text("已存在同名歌单，请换一个名称")
            },
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        )
        Spacer(modifier = Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextButton(onClick = onCancel) {
                Text("取消")
            }
            FilledTonalButton(
                onClick = {
                    if (onCreate(newPlaylistName.trim())) {
                        onNameChange("")
                        onShowCreateChange(false)
                    }
                },
                enabled = newPlaylistName.trim().isNotBlank() && !duplicateName
            ) {
                Text("创建并添加")
            }
        }
    } else {
        Spacer(modifier = Modifier.height(8.dp))
        TextButton(
            onClick = { onShowCreateChange(true) },
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(
                imageVector = Icons.Default.AddCircleOutline,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = MaterialTheme.colorScheme.primary
            )
            Spacer(modifier = Modifier.width(4.dp))
            Text(
                "新建歌单",
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Medium
            )
        }
    }
}
