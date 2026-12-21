package cn.com.dcsgo.mihx.feature.player

import cn.com.dcsgo.mihx.core.model.Playlist
import cn.com.dcsgo.mihx.core.model.Song
import cn.com.dcsgo.mihx.domain.importing.FolderImportResult
import cn.com.dcsgo.mihx.domain.importing.FolderImporter
import cn.com.dcsgo.mihx.domain.importing.ImportResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [PlayerImportFacade] 的 JVM 单测。
 *
 * 注意：JVM 单测**无法构造 android.net.Uri**（android.jar 桩的构造器包级私有），
 * 因此这里走 [PlayerImportFacade.importFolderAsyncWith] / [PlayerImportFacade.importFolderDetailedAsyncWith]
 * 这些 Uri 无关的内部入口——它们与生产入口共用同一套异常复位与结果语义。
 */
class PlayerImportFacadeTest {

    private var state = PlayerUiState()
    private val importer = FakeFolderImporter()
    private val launchedTasks = mutableListOf<suspend () -> Unit>()
    private val facade = PlayerImportFacade(
        updateState = { transform -> state = transform(state) },
        importer = importer,
        launch = { task -> launchedTasks += task },
    )

    @Test
    fun importFolderUpdatesProgressAndFinalLibrarySnapshot() {
        importer.result = ImportResult(
            addedCount = 2,
            songs = songs(1, 2),
            playlists = listOf(playlist(1, "Imported")),
        )

        val count = importWithFake()

        assertEquals(2, count)
        assertFalse(state.isImporting)
        assertEquals(0, state.importProgress)
        assertEquals(0, state.importTotal)
        assertEquals(listOf(1, 2), state.songs.map { it.id })
        assertEquals(listOf("Imported"), state.playlists.map { it.name })
        assertEquals(listOf(1 to 3, 3 to 3), importer.progressEvents)
    }

    @Test
    fun importFolderMarksImportingBeforeImporterRuns() {
        importer.onStart = {
            assertTrue(state.isImporting)
            assertEquals(0, state.importProgress)
            assertEquals(0, state.importTotal)
        }

        importWithFake()
    }

    @Test
    fun importFolderAsyncLaunchesImportAndReportsResult() {
        importer.result = ImportResult(
            addedCount = 4,
            songs = songs(1, 2, 3, 4),
            playlists = emptyList(),
        )
        val results = mutableListOf<Int>()

        facade.importFolderAsyncWith(
            onResult = { results += it },
            importAction = {
                facade.importFolderDetailedWith { onProgress ->
                    importer.importFolderWithoutUri(onProgress)
                }
            },
        )
        kotlinx.coroutines.runBlocking {
            launchedTasks.single().invoke()
        }

        assertEquals(listOf(4), results)
        assertEquals(listOf(1, 2, 3, 4), state.songs.map { it.id })
    }

    @Test
    fun `importFolderAsyncWith failure resets importing state and reports no count`() {
        // C-1 回归（评审 2026-09-03）：导入抛异常时 isImporting 必须复位。
        // R-53：失败**不再压成 0**——数量回调不触发，失败只经 errorMessage 一条通道上报，
        // 否则上层会同时显示「导入失败」和「未找到音乐」两条提示。
        val results = mutableListOf<Int>()

        facade.importFolderAsyncWith(
            onResult = { results += it },
            importAction = {
                facade.importFolderDetailedWith {
                    throw IllegalStateException("disk full")
                }
            },
        )
        kotlinx.coroutines.runBlocking {
            launchedTasks.single().invoke()
        }

        assertTrue(results.isEmpty())
        assertFalse(state.isImporting)
        assertEquals(0, state.importProgress)
        assertEquals(0, state.importTotal)
        assertTrue(state.errorMessage.orEmpty().contains("导入失败"))
        assertTrue(state.lastImportResult is FolderImportResult.Failure)
    }

    @Test
    fun `legacy count callback also publishes structured outcome`() {
        importer.result = ImportResult(
            addedCount = 0,
            songs = emptyList(),
            playlists = emptyList(),
            outcome = FolderImportResult.AllDuplicates,
        )
        val counts = mutableListOf<Int>()

        facade.importFolderAsyncWith(
            onResult = { counts += it },
            importAction = {
                facade.importFolderDetailedWith { onProgress ->
                    importer.importFolderWithoutUri(onProgress)
                }
            },
        )
        kotlinx.coroutines.runBlocking {
            launchedTasks.single().invoke()
        }

        assertEquals(listOf(0), counts)
        assertEquals(FolderImportResult.AllDuplicates, state.lastImportResult)
    }

    @Test
    fun `detailed async failure reports failure instead of empty directory`() {
        importer.onStart = { throw IllegalStateException("disk full") }
        val results = mutableListOf<FolderImportResult>()

        facade.importFolderDetailedAsyncWith(
            onResult = { results += it },
            importAction = {
                facade.importFolderDetailedWith { onProgress ->
                    importer.importFolderWithoutUri(onProgress)
                }
            },
        )
        kotlinx.coroutines.runBlocking {
            launchedTasks.single().invoke()
        }

        assertTrue(results.single() is FolderImportResult.Failure)
        assertTrue(state.errorMessage.orEmpty().contains("disk full"))
    }

    @Test
    fun `detailed async success reports structured outcome exactly once`() {
        importer.result = ImportResult(
            addedCount = 2,
            songs = songs(1, 2),
            playlists = emptyList(),
            outcome = FolderImportResult.Success(2),
        )
        val results = mutableListOf<FolderImportResult>()

        facade.importFolderDetailedAsyncWith(
            onResult = { results += it },
            importAction = {
                facade.importFolderDetailedWith { onProgress ->
                    importer.importFolderWithoutUri(onProgress)
                }
            },
        )
        kotlinx.coroutines.runBlocking {
            launchedTasks.single().invoke()
        }

        assertEquals(1, results.size)
        assertEquals(FolderImportResult.Success(2), results.single())
        assertFalse(state.isImporting)
    }

    @Test
    fun `importFolderWith failure resets importing state and rethrows`() {
        // C-1 双保险回归：suspend 直接调用路径的异常同样要复位导入态，并原样上抛。
        val thrown = runCatching {
            kotlinx.coroutines.runBlocking {
                facade.importFolderWith {
                    throw IllegalStateException("saf revoked")
                }
            }
        }.exceptionOrNull()

        assertTrue(thrown is IllegalStateException)
        assertFalse(state.isImporting)
        assertEquals(0, state.importProgress)
        assertEquals(0, state.importTotal)
    }

    private class FakeFolderImporter : FolderImporter {
        var result = ImportResult(
            addedCount = 0,
            songs = emptyList(),
            playlists = emptyList(),
        )
        val progressEvents = mutableListOf<Pair<Int, Int>>()
        var onStart: (() -> Unit)? = null

        override suspend fun importFolder(
            treeUri: android.net.Uri,
            onProgress: (processed: Int, total: Int) -> Unit,
        ): ImportResult = importFolderWithoutUri(onProgress)

        suspend fun importFolderWithoutUri(
            onProgress: (processed: Int, total: Int) -> Unit,
        ): ImportResult {
            onStart?.invoke()
            onProgress(1, 3)
            progressEvents += 1 to 3
            onProgress(3, 3)
            progressEvents += 3 to 3
            return result
        }
    }

    private fun songs(vararg ids: Int): List<Song> = ids.map { id ->
        Song(
            id = id,
            title = "Song $id",
            artist = "Artist",
        )
    }

    private fun playlist(id: Int, name: String): Playlist {
        return Playlist(
            id = id,
            name = name,
            songCount = 0,
        )
    }

    private fun importWithFake(): Int {
        return kotlinx.coroutines.runBlocking {
            facade.importFolderWith { onProgress ->
                importer.importFolderWithoutUri(onProgress)
            }
        }
    }
}
