package cn.com.dcsgo.mihx.feature.user

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class MoodAndVersionComparisonStateTest {
    @Test
    fun `pool stats version changes with statistics and library size`() {
        val version = MoodPoolStatsVersion(mapOf("平静" to 2), 10)

        assertNotEquals(version, version.copy(tagCounts = mapOf("平静" to 3)))
        assertNotEquals(version, version.copy(librarySize = 11))
    }

    @Test
    fun `dialog recomputes remembered pool with stats version`() {
        val source = listOf(
            "src/main/java/cn/com/dcsgo/mihx/feature/user/MoodSlotEditDialog.kt",
            "feature/user/src/main/java/cn/com/dcsgo/mihx/feature/user/MoodSlotEditDialog.kt",
        ).map(::File).first { it.exists() }.readText()

        assertTrue(source.contains("remember(tags, excludedTags, poolStatsVersion)"))
    }

    @Test
    fun `seek is allowed only when current song belongs to comparison group`() {
        val versions = setOf(11, 22)

        assertTrue(canSeekInVersionComparison(11, versions))
        assertTrue(canSeekInVersionComparison(22, versions))
        assertFalse(canSeekInVersionComparison(33, versions))
        assertFalse(canSeekInVersionComparison(null, versions))
        assertFalse(canSeekInVersionComparison(11, emptySet()))
    }

    @Test
    fun `slider receives the membership based enabled flag`() {
        val directory = listOf(
            "src/main/java/cn/com/dcsgo/mihx/feature/user",
            "feature/user/src/main/java/cn/com/dcsgo/mihx/feature/user",
        ).map(::File).first { it.exists() }
        val actionBar = directory.resolve("VersionComparisonActionBar.kt").readText()
        val screen = directory.resolve("VersionComparisonScreen.kt").readText()

        assertTrue(actionBar.contains("enabled = seekEnabled"))
        assertTrue(screen.contains("seekEnabled = canSeekInVersionComparison"))
    }
}
