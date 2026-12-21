package cn.com.dcsgo.mihx.domain.repository

import android.net.Uri
import cn.com.dcsgo.mihx.domain.importing.FolderImportResult

interface MusicImportRepository {
    suspend fun importFolder(
        treeUri: Uri,
        onProgress: (processed: Int, total: Int) -> Unit,
    ): FolderImportResult
}
