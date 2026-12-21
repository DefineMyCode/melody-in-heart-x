package cn.com.dcsgo.mihx.feature.player

import android.net.Uri
import cn.com.dcsgo.mihx.domain.importing.FolderImportResult
import cn.com.dcsgo.mihx.domain.importing.FolderImporter
import cn.com.dcsgo.mihx.domain.importing.ImportResult
import kotlinx.coroutines.CancellationException

class PlayerImportFacade(
    private val updateState: ((PlayerUiState) -> PlayerUiState) -> Unit,
    private val importer: FolderImporter,
    private val launch: (suspend () -> Unit) -> Unit = {},
    // 沿用 PlayerLifecycleFacade 的日志注入模式：JVM 单测不触碰 android.util.Log
    private val logError: (String, Throwable) -> Unit = { _, _ -> },
) {
    /**
     * 保留给 PlayerRuntime 的数量回调；结构化结果同时写入 PlayerUiState。
     *
     * **失败不再压成 0**：失败只经 [PlayerUiState.errorMessage] 一条通道上报，
     * 数量回调不触发。否则上层会同时收到「导入失败」和「新增 0 首」两条提示（R-53）。
     */
    fun importFolderAsync(treeUri: Uri, onResult: (Int) -> Unit) {
        importFolderDetailedAsync(treeUri) { result ->
            if (result !is FolderImportResult.Failure) onResult(result.addedCount)
        }
    }

    /** 结构化入口：区分新增 / 全重复 / 空目录 / 权限拒绝 / 失败。 */
    fun importFolderDetailedAsync(treeUri: Uri, onResult: (FolderImportResult) -> Unit) {
        importFolderDetailedAsyncWith(onResult) { importFolderDetailed(treeUri) }
    }

    /**
     * Uri 无关的结构化异步入口。
     *
     * JVM 单测无法构造 [Uri]（android.jar 桩的构造器包级私有），因此把「怎么导入」
     * 与「用哪个 Uri」解耦：生产路径传入真实导入动作，单测注入自己的动作，
     * 覆盖同一套异常复位与结构化结果逻辑。
     */
    internal fun importFolderDetailedAsyncWith(
        onResult: (FolderImportResult) -> Unit,
        importAction: suspend () -> FolderImportResult,
    ) {
        launch {
            try {
                onResult(importAction())
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                // C-1：异常必须复位导入态，并只经 errorMessage 上报一次错误。
                logError("importFolder failed: ${t.message}", t)
                val failure = FolderImportResult.Failure(failureMessage(t))
                updateState {
                    it.copy(
                        isImporting = false,
                        importProgress = 0,
                        importTotal = 0,
                        lastImportResult = failure,
                        errorMessage = failure.message,
                    )
                }
                onResult(failure)
            }
        }
    }

    /**
     * Uri 无关的数量回调入口（与 [importFolderDetailedAsyncWith] 同一套错误语义）。
     *
     * 失败时**不**回调数量：失败只经 errorMessage 上报，避免上层把失败读成「新增 0 首」。
     */
    internal fun importFolderAsyncWith(
        onResult: (Int) -> Unit,
        importAction: suspend () -> FolderImportResult,
    ) {
        importFolderDetailedAsyncWith({ result ->
            if (result !is FolderImportResult.Failure) onResult(result.addedCount)
        }, importAction)
    }

    suspend fun importFolder(treeUri: Uri): Int = importFolderDetailed(treeUri).addedCount

    suspend fun importFolderDetailed(treeUri: Uri): FolderImportResult = importFolderDetailedWith { onProgress ->
        importer.importFolder(treeUri, onProgress)
    }

    internal suspend fun importFolderWith(
        importAction: suspend (onProgress: (processed: Int, total: Int) -> Unit) -> ImportResult,
    ): Int = importFolderDetailedWith(importAction).addedCount

    internal suspend fun importFolderDetailedWith(
        importAction: suspend (onProgress: (processed: Int, total: Int) -> Unit) -> ImportResult,
    ): FolderImportResult {
        updateState {
            it.copy(
                isImporting = true,
                importProgress = 0,
                importTotal = 0,
                lastImportResult = null,
            )
        }

        try {
            val result = importAction { processed, total ->
                updateState {
                    it.copy(
                        importProgress = processed,
                        importTotal = total,
                    )
                }
            }
            val outcome = result.outcome
            updateState {
                it.copy(
                    isImporting = false,
                    importProgress = 0,
                    importTotal = 0,
                    songs = result.songs,
                    playlists = result.playlists,
                    lastImportResult = outcome,
                    errorMessage = (outcome as? FolderImportResult.Failure)?.message ?: it.errorMessage,
                )
            }
            return outcome
        } catch (ce: CancellationException) {
            updateState {
                it.copy(isImporting = false, importProgress = 0, importTotal = 0)
            }
            throw ce
        } catch (t: Throwable) {
            updateState {
                it.copy(
                    isImporting = false,
                    importProgress = 0,
                    importTotal = 0,
                    lastImportResult = FolderImportResult.Failure(failureMessage(t)),
                )
            }
            throw t
        }
    }

    private fun failureMessage(t: Throwable): String = "导入失败：${t.message ?: "未知错误"}，请重试"
}
