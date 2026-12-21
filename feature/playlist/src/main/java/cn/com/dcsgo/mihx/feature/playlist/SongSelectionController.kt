package cn.com.dcsgo.mihx.feature.playlist

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import cn.com.dcsgo.mihx.core.model.Song

/**
 * 歌曲列表的多选 / 搜索状态持有器
 *
 * 只负责状态，不持有歌曲列表：所有派生计算都接收当前列表作为参数，
 * 这样在列表变化（重排、移除、切换 tab）后不会读到脏数据。
 *
 * ## 多选作用域约定（R-46）
 *
 * 多选状态跨搜索保留：[selectedIds] 是原始选中集合，可能包含已被搜索过滤掉的歌曲；
 * 但**对外展示的计数与批量操作一律以「当前可见（过滤后）列表」为准**：
 * 计数取 [effectiveSelectedCount]，操作对象取 [effectiveSelectedSongs]。
 * 于是「已选 N 首」中的 N 与批量操作实际命中的歌曲始终是同一批，
 * 不会出现计数显示全部选中、实际却只作用于过滤后子集的情况。
 *
 * 供本地音乐页、歌单详情页、歌手详情页、专辑详情页共用。
 */
@Stable
class SongSelectionController {

    /** 是否处于页内搜索状态 */
    var isSearching by mutableStateOf(false)
        private set

    /** 当前搜索关键词 */
    var searchQuery by mutableStateOf("")
        private set

    /** 是否处于多选模式 */
    var isSelectMode by mutableStateOf(false)
        private set

    /**
     * 已选中的歌曲 id（原始选中集合）
     *
     * 可能包含已被搜索过滤掉的歌曲：这些 id 不计入计数，也不会被批量操作命中。
     * 需要「当前可见范围内的选中」请用 [effectiveSelectedIds] / [effectiveSelectedSongs]；
     * 只有清空选择这类与列表无关的场景才直接使用本属性。
     */
    var selectedIds by mutableStateOf(setOf<Int>())
        private set

    /** 切换搜索状态；关闭搜索时清空关键词 */
    fun toggleSearch() {
        if (isSearching) {
            isSearching = false
            searchQuery = ""
        } else {
            isSearching = true
        }
    }

    fun onSearchQueryChange(query: String) {
        searchQuery = query
    }

    fun enterSelectMode() {
        isSelectMode = true
    }

    /** 退出多选模式并清空选中 */
    fun exitSelectMode() {
        isSelectMode = false
        selectedIds = emptySet()
    }

    /** 切换多选模式；退出时清空选中 */
    fun toggleSelectMode() {
        if (isSelectMode) {
            exitSelectMode()
        } else {
            enterSelectMode()
        }
    }

    /** 选中 / 取消选中单首歌曲 */
    fun toggleSelected(songId: Int) {
        selectedIds = if (songId in selectedIds) {
            selectedIds - songId
        } else {
            selectedIds + songId
        }
    }

    /**
     * 全选 / 取消全选（已全部选中则清空）
     *
     * [displaySongs] 传当前可见（过滤后）列表：全选的结果就是该列表本身，
     * 不会把被过滤掉的歌曲一起选中（R-46）。
     */
    fun setAllSelected(displaySongs: List<Song>) {
        selectedIds = if (isAllSelected(displaySongs)) {
            emptySet()
        } else {
            displaySongs.map { it.id }.toSet()
        }
    }

    fun clearSelection() {
        selectedIds = emptySet()
    }

    // ── 派生计算：均为纯函数，接收页面当前列表 ──

    /** 按关键词过滤（歌曲名 / 歌手，忽略大小写）；空关键词返回原列表 */
    fun filterSongs(songs: List<Song>): List<Song> {
        if (searchQuery.isBlank()) return songs
        return songs.filter {
            it.title.contains(searchQuery, ignoreCase = true) ||
                it.artist.contains(searchQuery, ignoreCase = true)
        }
    }

    fun isSelected(songId: Int): Boolean = songId in selectedIds

    /** 是否全部显示条目均已选中 */
    fun isAllSelected(displaySongs: List<Song>): Boolean =
        displaySongs.isNotEmpty() && displaySongs.all { it.id in selectedIds }

    /**
     * 有效选中 id：当前可见（过滤后）列表中被选中的 id
     *
     * 多选计数与批量操作的唯一数据源：被搜索过滤掉的选中歌曲既不计入计数，
     * 也不会被批量操作命中（R-46）。
     */
    fun effectiveSelectedIds(visibleSongs: List<Song>): Set<Int> {
        if (selectedIds.isEmpty() || visibleSongs.isEmpty()) return emptySet()
        val visibleIds = visibleSongs.map { it.id }.toSet()
        return selectedIds.filter { it in visibleIds }.toSet()
    }

    /**
     * 有效选中歌曲：当前可见（过滤后）列表中被选中的歌曲，顺序与可见列表一致
     *
     * 批量操作（添加到歌单 / 加入播放队列 / 移除等）应当且只应当作用于这里返回的歌曲。
     */
    fun effectiveSelectedSongs(visibleSongs: List<Song>): List<Song> =
        visibleSongs.filter { it.id in selectedIds }

    /**
     * 有效选中数量：与 [effectiveSelectedSongs] 的条目数一致，用于「已选 N 首」计数
     */
    fun effectiveSelectedCount(visibleSongs: List<Song>): Int =
        if (selectedIds.isEmpty()) 0 else visibleSongs.count { it.id in selectedIds }

    /** 已选中且仍在当前显示列表中的歌曲（等价于 [effectiveSelectedSongs]，保留给旧调用方） */
    fun selectedSongs(displaySongs: List<Song>): List<Song> = effectiveSelectedSongs(displaySongs)

    /**
     * 恢复被保存的状态（配置变更后由 [Saver] 调用）。
     *
     * 评审 2026-12-21 · R-75：多选与搜索属于**用户选择**，旋转屏幕不应丢失。
     */
    internal fun restoreState(
        isSearching: Boolean,
        searchQuery: String,
        isSelectMode: Boolean,
        selectedIds: Set<Int>,
    ) {
        this.isSearching = isSearching
        this.searchQuery = searchQuery
        this.isSelectMode = isSelectMode
        this.selectedIds = selectedIds
    }

    companion object {
        /**
         * [rememberSaveable] 的存取器：跨配置变更保留多选与搜索状态（R-75）。
         *
         * 只保存**用户选择**（搜索开关/关键词/多选开关/已选 id），
         * 不保存任何派生数据——派生值一律由当前列表实时算出。
         */
        val Saver: Saver<SongSelectionController, Any> = listSaver(
            save = {
                listOf(it.isSearching, it.searchQuery, it.isSelectMode, it.selectedIds.toList())
            },
            restore = { saved ->
                SongSelectionController().apply {
                    restoreState(
                        isSearching = saved[0] as Boolean,
                        searchQuery = saved[1] as String,
                        isSelectMode = saved[2] as Boolean,
                        selectedIds = (saved[3] as List<*>).filterIsInstance<Int>().toSet(),
                    )
                }
            },
        )
    }
}

/**
 * 在 composable 中实例化。
 *
 * 评审 2026-12-21 · R-75：用 [rememberSaveable] 而不是 [remember]——
 * 多选与搜索是**用户选择**，旋转屏幕后必须还在，普通 remember 会丢。
 */
@Composable
fun rememberSongSelectionController(): SongSelectionController =
    rememberSaveable(saver = SongSelectionController.Saver) { SongSelectionController() }
