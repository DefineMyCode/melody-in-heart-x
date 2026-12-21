package cn.com.dcsgo.mihx

import android.content.Intent
import androidx.activity.result.contract.ActivityResultContracts

/**
 * 自定义 OpenDocumentTree contract
 *
 * 在标准的 OpenDocumentTree 基础上增加 [Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION]，
 * 让返回的 folder tree URI 权限在 app 重启后依然有效。
 *
 * ## 读写权限的契约（R-74）
 *
 * Intent 上的 READ|WRITE 只是**申请**：Provider 实际授予什么由它决定，
 * 只读 Provider（例如某些云盘/文档应用）只会授予 READ。
 * 因此：
 *
 * - **READ 是最低要求** —— 导入（扫描 + 读取音频）只需要 READ；
 * - **WRITE 是可选的** —— 取持久化权限时先试 READ|WRITE，失败则降级为只读导入，
 *   而不是把整次导入判成「权限拒绝」（见 `MusicRepository.addFolderDetailed`）；
 * - **删除单曲时另行检查 `canWrite()`** —— 只读目录里仍可导入，删除时会明确提示
 *   「没有权限删除该歌曲文件」（见 `SongFileOps.deleteBackingFile`）。
 *
 * 使用方式：
 * ```kotlin
 * val folderPickerLauncher = rememberLauncherForActivityResult(
 *     PersistableOpenDocumentTree
 * ) { uri -> ... }
 * ```
 */
object PersistableOpenDocumentTree : ActivityResultContracts.OpenDocumentTree() {
    override fun createIntent(ctx: android.content.Context, input: android.net.Uri?) =
        super.createIntent(ctx, input).apply {
            addFlags(
                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        }
}
