package cn.com.dcsgo.mihx.domain.importing

import android.net.Uri
import cn.com.dcsgo.mihx.core.model.Playlist
import cn.com.dcsgo.mihx.core.model.Song

interface FolderImporter {
    suspend fun importFolder(
        treeUri: Uri,
        onProgress: (processed: Int, total: Int) -> Unit,
    ): ImportResult
}

sealed interface FolderImportResult {
    val addedCount: Int get() = 0

    data class Success(override val addedCount: Int) : FolderImportResult
    data object AllDuplicates : FolderImportResult
    data object EmptyDirectory : FolderImportResult
    data object PermissionDenied : FolderImportResult
    data class Failure(val message: String) : FolderImportResult

    companion object {
        fun fromScan(audioFileCount: Int, addedCount: Int, duplicateCount: Int): FolderImportResult = when {
            audioFileCount == 0 -> EmptyDirectory
            addedCount > 0 -> Success(addedCount)
            duplicateCount == audioFileCount -> AllDuplicates
            else -> Failure("音频文件读取失败或格式不受支持")
        }
    }
}

data class ImportResult(
    val addedCount: Int,
    val songs: List<Song>,
    val playlists: List<Playlist>,
    val outcome: FolderImportResult = FolderImportResult.Success(addedCount),
)
