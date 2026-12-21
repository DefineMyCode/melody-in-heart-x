package cn.com.dcsgo.mihx.feature.playlist

import cn.com.dcsgo.mihx.core.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 多选作用域（R-46）：计数与批量操作必须同源 —— 一律以「当前可见（过滤后）列表」为准。
 *
 * 覆盖：有效计数 / 有效选中歌曲 / 有效选中 id / 全选只作用于过滤后列表 / 跨搜索保留选择。
 */
class SongSelectionEffectiveSelectionTest {

    private fun song(id: Int, title: String, artist: String = "Artist"): Song =
        Song(id = id, title = title, artist = artist)

    private fun controllerWithSelected(vararg ids: Int): SongSelectionController {
        val controller = SongSelectionController()
        controller.enterSelectMode()
        ids.forEach { controller.toggleSelected(it) }
        return controller
    }

    @Test
    fun `effective count only counts songs inside the filtered list`() {
        val controller = controllerWithSelected(1, 2, 3)

        // 搜索后可见列表只剩 1 首
        val visible = listOf(song(2, "B"))

        assertEquals(1, controller.effectiveSelectedCount(visible))
    }

    @Test
    fun `effective selected songs are exactly the visible selected ones`() {
        val controller = controllerWithSelected(1, 2, 3)

        val visible = listOf(song(2, "B"))

        assertEquals(listOf(song(2, "B")), controller.effectiveSelectedSongs(visible))
        assertEquals(setOf(2), controller.effectiveSelectedIds(visible))
    }

    @Test
    fun `effective count matches the number of effective selected songs`() {
        val controller = controllerWithSelected(1, 2, 3)
        val visible = listOf(song(1, "A"), song(2, "B"), song(4, "D"))

        // 计数与批量操作对象永远同源
        assertEquals(
            controller.effectiveSelectedSongs(visible).size,
            controller.effectiveSelectedCount(visible)
        )
        assertEquals(2, controller.effectiveSelectedCount(visible))
    }

    @Test
    fun `effective selection is empty when every selected song is filtered out`() {
        val controller = controllerWithSelected(1, 2, 3)

        val visible = listOf(song(4, "D"))

        assertEquals(0, controller.effectiveSelectedCount(visible))
        assertTrue(controller.effectiveSelectedSongs(visible).isEmpty())
        assertTrue(controller.effectiveSelectedIds(visible).isEmpty())
    }

    @Test
    fun `setAllSelected selects exactly the filtered list`() {
        val controller = controllerWithSelected(1) // 1 不在过滤后列表中

        val visible = listOf(song(2, "B"), song(3, "C"))
        controller.setAllSelected(visible)

        assertEquals(setOf(2, 3), controller.selectedIds)
        assertEquals(2, controller.effectiveSelectedCount(visible))
        assertEquals(visible, controller.effectiveSelectedSongs(visible))
    }

    @Test
    fun `selection survives search but count follows the visible scope`() {
        val controller = controllerWithSelected(1, 2, 3)
        val all = listOf(song(1, "A"), song(2, "B"), song(3, "C"))

        controller.onSearchQueryChange("B")
        val visible = controller.filterSongs(all)

        assertEquals(1, controller.effectiveSelectedCount(visible))
        assertEquals(listOf(song(2, "B")), controller.effectiveSelectedSongs(visible))
        // 原始选中集合跨搜索保留，但只有可见的那首计入计数与批量操作
        assertEquals(setOf(1, 2, 3), controller.selectedIds)
    }

    @Test
    fun `selectedSongs stays an alias of effectiveSelectedSongs`() {
        val controller = controllerWithSelected(1, 2, 3)
        val visible = listOf(song(2, "B"))

        assertEquals(controller.effectiveSelectedSongs(visible), controller.selectedSongs(visible))
    }
}
