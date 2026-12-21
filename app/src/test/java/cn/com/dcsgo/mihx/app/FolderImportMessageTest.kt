package cn.com.dcsgo.mihx.app

import cn.com.dcsgo.mihx.domain.importing.FolderImportResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class FolderImportMessageTest {
    @Test
    fun `each zero added outcome has a distinct message`() {
        assertEquals("所选文件夹中的歌曲均已在曲库中", folderImportToastMessage(FolderImportResult.AllDuplicates))
        assertEquals("未在该文件夹中找到音乐文件", folderImportToastMessage(FolderImportResult.EmptyDirectory))
        assertEquals("无法访问所选文件夹，请重新授权", folderImportToastMessage(FolderImportResult.PermissionDenied))
    }

    @Test
    fun `success reports its actual count`() {
        assertEquals("✓ 已添加 3 首歌曲", folderImportToastMessage(FolderImportResult.Success(3)))
    }

    @Test
    fun `failure does not duplicate the state error toast`() {
        assertNull(folderImportToastMessage(FolderImportResult.Failure("disk full")))
    }

    @Test
    fun `app root consumes only the structured single message path`() {
        val source = listOf(
            "src/main/java/cn/com/dcsgo/mihx/app/AppRoot.kt",
            "app/src/main/java/cn/com/dcsgo/mihx/app/AppRoot.kt",
        ).map(::File).first { it.exists() }.readText()

        assertTrue(source.contains("playerViewModel.importFolderDetailed(uri)"))
        assertTrue(source.contains("folderImportToastMessage(result)?.let(toastHost::showToast)"))
        assertFalse(source.contains("playerViewModel.importFolder(uri)"))
    }
}
