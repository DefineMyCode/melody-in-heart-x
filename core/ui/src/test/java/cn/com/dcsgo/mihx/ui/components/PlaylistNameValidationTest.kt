package cn.com.dcsgo.mihx.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class PlaylistNameValidationTest {
    @Test
    fun `trimmed names and case variants are duplicates`() {
        val existing = listOf("Road Trip", "安静")

        assertTrue(isDuplicatePlaylistName(" Road Trip ", existing))
        assertTrue(isDuplicatePlaylistName("road trip", existing))
        assertTrue(isDuplicatePlaylistName("安静", existing))
    }

    @Test
    fun `both inline dialogs reject duplicate names before creation`() {
        val source = listOf(
            "src/main/java/cn/com/dcsgo/mihx/ui/components/AddToPlaylistDialogs.kt",
            "core/ui/src/main/java/cn/com/dcsgo/mihx/ui/components/AddToPlaylistDialogs.kt",
        ).map(::File).first { it.exists() }.readText()

        assertEquals(2, Regex("existingNames = playlists\\.map").findAll(source).count())
        assertTrue(source.contains("isError = duplicateName"))
        assertTrue(source.contains("enabled = newPlaylistName.trim().isNotBlank() && !duplicateName"))
    }

    @Test
    fun `different and blank names are not duplicates`() {
        assertFalse(isDuplicatePlaylistName("Road Trip 2", listOf("Road Trip")))
        assertFalse(isDuplicatePlaylistName("   ", listOf("Road Trip")))
    }
}
