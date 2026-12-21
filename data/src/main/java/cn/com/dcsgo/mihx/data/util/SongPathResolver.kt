package cn.com.dcsgo.mihx.data.util

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import cn.com.dcsgo.mihx.core.common.AppLog
import java.io.File

private const val TAG = "SongPathResolver"
private const val EXTERNAL_STORAGE_DOCUMENTS_AUTHORITY = "com.android.externalstorage.documents"

/**
 * 将歌曲 URI 解析为磁盘上的真实物理路径（如 /storage/emulated/0/音乐/xxx.flac）。
 *
 * 同一声歌文件若通过不同的 SAF tree（父目录 vs 子目录）导入，其 uri 字符串
 * 前缀不同（content://...tree/<A>/... vs tree/<B>/...），但解析出的真实路径相同。
 * 文件校验去重 与 导入去重（防同一文件从多棵 tree 重复入库）都依赖该路径做归一。
 *
 * 支持：file://、MediaStore content://media、系统外部存储 SAF document/tree URI。
 * 解析失败返回 null（调用方应退回到"仅按 uri 去重"，不因归一失败而误删）。
 */
object SongPathResolver {

    /** 解析真实路径；解析不出回退 null。绝不抛异常。 */
    fun resolveRealPath(context: Context, uri: Uri?): String? {
        if (uri == null) return null
        return try {
            when {
                uri.scheme == "file" -> normalize(uri.path)
                uri.authority == "media" -> resolveViaMediaStore(context, uri)
                else -> resolveViaDocumentsContract(context, uri)
            }
        } catch (e: Exception) {
            AppLog.warning(TAG, "resolve failed for $uri: ${e.message}")
            null
        }
    }

    private fun resolveViaMediaStore(ctx: Context, uri: Uri): String? {
        val path = try {
            ctx.contentResolver.query(
                uri,
                arrayOf(android.provider.MediaStore.Audio.Media.DATA),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    cursor.getString(
                        cursor.getColumnIndexOrThrow(android.provider.MediaStore.Audio.Media.DATA),
                    )
                } else {
                    null
                }
            }
        } catch (_: Exception) {
            null
        }
        val validPath = path?.takeIf { it.isNotBlank() } ?: return null
        return normalize(validPath)
    }

    private fun resolveViaDocumentsContract(ctx: Context, uri: Uri): String? {
        if (uri.authority != EXTERNAL_STORAGE_DOCUMENTS_AUTHORITY) return null
        val docId = try {
            DocumentsContract.getDocumentId(uri)
        } catch (_: Exception) {
            documentIdFromUri(uri)
        } ?: return null
        return mapDocIdToPath(ctx, docId)
    }

    /** 从编码路径段取 document/tree ID；Uri.decode 不把 '+' 当空格，且只解码一次。 */
    internal fun documentIdFromUri(uri: Uri): String? {
        if (uri.scheme != "content" || uri.authority != EXTERNAL_STORAGE_DOCUMENTS_AUTHORITY) {
            return null
        }
        val segments = uri.encodedPath?.split('/')?.filter { it.isNotEmpty() }.orEmpty()
        val marker = segments.indexOfLast { it == "document" || it == "tree" }
        if (marker < 0 || marker + 1 >= segments.size) return null
        return Uri.decode(segments[marker + 1]).takeIf { it.isNotBlank() }
    }

    private fun mapDocIdToPath(ctx: Context, docId: String): String? {
        val parts = docId.split(":", limit = 2)
        if (parts.size != 2) return null
        val type = parts[0]
        val relative = parts[1].trimEnd('/')
        if (relative.isEmpty()) return null
        val root = when (type) {
            "primary" -> Environment.getExternalStorageDirectory()
            else -> storageRootFor(type)
        } ?: return null
        return canonicalPathUnderRoot(root, relative)?.takeIf { File(it).exists() }
    }

    private fun storageRootFor(type: String): File? {
        if (type.isEmpty() || !type.all { it.isLetterOrDigit() || it == '-' || it == '_' }) {
            return null
        }
        for (candidate in listOf("/storage/$type", "/mnt/media_rw/$type", "/mnt/$type")) {
            val root = File(candidate)
            if (root.isDirectory) return root
        }
        return null
    }

    /** canonical 后限制在授权存储根内，拒绝 '..' 与符号链接逃逸。 */
    internal fun canonicalPathUnderRoot(root: File, relative: String): String? = try {
        val canonicalRoot = root.canonicalFile
        val candidate = File(canonicalRoot, relative).canonicalFile
        val rootPath = canonicalRoot.path
        val candidatePath = candidate.path
        val insideRoot = candidatePath == rootPath ||
            candidatePath.startsWith(rootPath + File.separator)
        if (insideRoot) normalize(candidatePath) else null
    } catch (_: Exception) {
        null
    }

    /** 归一：去掉尾部斜杠，统一用 / 。 */
    private fun normalize(path: String?): String? =
        path?.replace('\\', '/')?.trimEnd('/')?.takeIf { it.isNotEmpty() }
}
