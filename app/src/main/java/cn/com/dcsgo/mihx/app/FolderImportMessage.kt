package cn.com.dcsgo.mihx.app

import cn.com.dcsgo.mihx.domain.importing.FolderImportResult

/** Failure 由 PlayerUiState.errorMessage 统一提示，这里返回 null 避免重复。 */
internal fun folderImportToastMessage(result: FolderImportResult): String? = when (result) {
    is FolderImportResult.Success -> if (result.addedCount > 0) {
        "✓ 已添加 ${result.addedCount} 首歌曲"
    } else {
        "未添加新歌曲"
    }
    FolderImportResult.AllDuplicates -> "所选文件夹中的歌曲均已在曲库中"
    FolderImportResult.EmptyDirectory -> "未在该文件夹中找到音乐文件"
    FolderImportResult.PermissionDenied -> "无法访问所选文件夹，请重新授权"
    is FolderImportResult.Failure -> null
}
