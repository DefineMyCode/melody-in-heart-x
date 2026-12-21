package cn.com.dcsgo.mihx.data.repository

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import cn.com.dcsgo.mihx.core.common.AppLog
import cn.com.dcsgo.mihx.core.model.Song
import java.io.FileNotFoundException
import java.io.IOException

private const val TAG = "SongFileOps"

internal enum class SongFileExistence {
    EXISTS,
    MISSING,
    CHECK_FAILED,
}

/**
 * m-3（评审 2026-10-15）：歌曲文件级操作（SAF/file URI 的存在性、删除、指纹），
 * 从 MusicRepository 抽出——这组函数只依赖 Context 与入参 Song，不触碰仓库状态。
 */
internal object SongFileOps {

    /** 区分明确缺失与检查失败；无上下文（纯内存测试）按文件存在处理。 */
    fun fileExists(ctx: Context?, uri: Uri): SongFileExistence {
        if (ctx == null) return SongFileExistence.EXISTS
        return try {
            val descriptor = ctx.contentResolver.openFileDescriptor(uri, "r")
            if (descriptor == null) {
                AppLog.debug(TAG, "fileExists: $uri -> null descriptor")
                SongFileExistence.CHECK_FAILED
            } else {
                descriptor.use { SongFileExistence.EXISTS }
            }
        } catch (e: FileNotFoundException) {
            AppLog.debug(TAG, "fileExists: $uri -> missing: ${e.message}")
            SongFileExistence.MISSING
        } catch (e: SecurityException) {
            AppLog.debug(TAG, "fileExists: $uri -> check failed: ${e.message}")
            SongFileExistence.CHECK_FAILED
        } catch (e: IOException) {
            AppLog.debug(TAG, "fileExists: $uri -> check failed: ${e.message}")
            SongFileExistence.CHECK_FAILED
        } catch (e: Exception) {
            AppLog.debug(TAG, "fileExists: $uri -> check failed: ${e.javaClass.simpleName}: ${e.message}")
            SongFileExistence.CHECK_FAILED
        }
    }

    /** Quick 校验候选：空旧指纹只初始化基线；已有指纹才按大小和修改时间判变化。 */
    fun shouldInspectForQuickValidation(ctx: Context?, song: Song): Boolean =
        if (song.fileFingerprint.isNullOrEmpty()) {
            true
        } else {
            hasFileFingerprintChanged(ctx, song)
        }

    /** 元数据未变化也不能阻止新指纹写回，否则老库每次 Quick 都会重复提取。 */
    fun shouldPersistMetadataRefresh(
        metadataChanged: Boolean,
        previousFingerprint: String?,
        currentFingerprint: String?,
    ): Boolean = metadataChanged ||
        (!currentFingerprint.isNullOrEmpty() && currentFingerprint != previousFingerprint)

    /** 快速校验指纹：文件大小 + 最后修改时间。任一变化即视为可能变化。 */
    fun hasFileFingerprintChanged(ctx: Context?, song: Song): Boolean {
        if (song.fileFingerprint.isNullOrEmpty()) return false
        val uri = song.uri ?: return false
        if (ctx == null) return false
        return try {
            ctx.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                val size = pfd.statSize
                val mtime = try {
                    ctx.contentResolver.query(
                        uri,
                        arrayOf(android.provider.DocumentsContract.Document.COLUMN_LAST_MODIFIED),
                        null, null, null,
                    )?.use { c ->
                        if (c.moveToFirst()) c.getLong(0) else 0L
                    } ?: 0L
                } catch (_: Exception) {
                    0L
                }
                // 空旧指纹表示“尚未建立基线”，不是“文件已变化”。基线初始化由
                // shouldInspectForQuickValidation 单独触发，并在元数据不变时也写回。
                val stored = song.fileFingerprint
                !stored.isNullOrEmpty() && stored != "$size/$mtime"
            } ?: true
        } catch (e: Exception) {
            AppLog.debug(TAG, "fingerprint: ${song.id} -> ${e.javaClass.simpleName}: ${e.message}")
            true
        }
    }

    /** 删除歌曲的后备文件。M-4：无本地文件/无上下文（纯内存测试）视为「文件已缺失」。 */
    fun deleteBackingFile(ctx: Context?, song: Song): BackingFileDeleteResult {
        val uri = song.uri ?: return BackingFileDeleteResult.AlreadyMissing
        if (ctx == null) return BackingFileDeleteResult.AlreadyMissing

        return try {
            val docFile = DocumentFile.fromSingleUri(ctx, uri)
                ?: return BackingFileDeleteResult.Failure("无法定位歌曲文件，未删除")
            if (!docFile.exists()) return BackingFileDeleteResult.AlreadyMissing
            if (!docFile.canWrite()) return BackingFileDeleteResult.Failure("没有权限删除该歌曲文件")

            if (docFile.delete()) {
                AppLog.info(TAG, "deleteBackingFile: deleted backing file")
                BackingFileDeleteResult.Deleted
            } else {
                BackingFileDeleteResult.Failure("系统拒绝删除该歌曲文件")
            }
        } catch (e: SecurityException) {
            AppLog.error(TAG, "deleteBackingFile: missing permission: ${e.message}", e)
            BackingFileDeleteResult.Failure("没有权限删除该歌曲文件")
        } catch (e: Exception) {
            AppLog.error(TAG, "deleteBackingFile: failed: ${e.message}", e)
            BackingFileDeleteResult.Failure("删除歌曲文件失败：${e.message ?: "未知错误"}")
        }
    }
}
