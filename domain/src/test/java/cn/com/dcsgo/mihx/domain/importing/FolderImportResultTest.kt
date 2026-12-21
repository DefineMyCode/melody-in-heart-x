package cn.com.dcsgo.mihx.domain.importing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FolderImportResultTest {
    @Test
    fun `scan distinguishes success duplicates empty and failure`() {
        assertEquals(FolderImportResult.Success(2), FolderImportResult.fromScan(3, 2, 1))
        assertEquals(FolderImportResult.AllDuplicates, FolderImportResult.fromScan(3, 0, 3))
        assertEquals(FolderImportResult.EmptyDirectory, FolderImportResult.fromScan(0, 0, 0))
        assertTrue(FolderImportResult.fromScan(3, 0, 0) is FolderImportResult.Failure)
    }

    @Test
    fun `partial duplicate and partial read failure is not all duplicates`() {
        assertTrue(FolderImportResult.fromScan(3, 0, 1) is FolderImportResult.Failure)
    }

    @Test
    fun `non success outcomes expose zero added count`() {
        assertEquals(0, FolderImportResult.AllDuplicates.addedCount)
        assertEquals(0, FolderImportResult.EmptyDirectory.addedCount)
        assertEquals(0, FolderImportResult.PermissionDenied.addedCount)
    }
}
