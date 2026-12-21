package cn.com.dcsgo.mihx.data.repository

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.DocumentsContract
import androidx.annotation.VisibleForTesting
import androidx.documentfile.provider.DocumentFile
import cn.com.dcsgo.mihx.core.common.AppLog
import cn.com.dcsgo.mihx.core.common.PerformanceTrace
import cn.com.dcsgo.mihx.core.model.AlbumEntry
import cn.com.dcsgo.mihx.core.model.ArtistEntry
import cn.com.dcsgo.mihx.core.model.LibraryCatalog
import cn.com.dcsgo.mihx.core.model.Playlist
import cn.com.dcsgo.mihx.core.model.Song
import cn.com.dcsgo.mihx.data.local.dao.MelodyDao
import cn.com.dcsgo.mihx.data.local.migration.LegacyJsonMigration
import cn.com.dcsgo.mihx.data.util.AlbumArtExtractor
import cn.com.dcsgo.mihx.data.util.AlbumArtProvider
import cn.com.dcsgo.mihx.data.util.AudioFileUtils
import cn.com.dcsgo.mihx.data.util.AudioMetadataExtractor
import cn.com.dcsgo.mihx.data.util.SongPathResolver
import cn.com.dcsgo.mihx.domain.importing.FolderImportResult
import cn.com.dcsgo.mihx.domain.model.DeleteSongResult
import cn.com.dcsgo.mihx.domain.model.DuplicateSongGroup
import cn.com.dcsgo.mihx.domain.model.FileCheckMode
import cn.com.dcsgo.mihx.domain.model.LocalFileValidationResult
import cn.com.dcsgo.mihx.domain.repository.EmotionFailureRepository
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write

private const val TAG = "MusicRepository"

internal sealed class BackingFileDeleteResult {
    data object Deleted : BackingFileDeleteResult()
    data object AlreadyMissing : BackingFileDeleteResult()
    data class Failure(val reason: String) : BackingFileDeleteResult()
}

private data class SongsPersistRequest(
    val snapshot: List<Song>,
    val importedAt: Long,
    val onPersisted: (() -> Unit)?,
)

private data class PlaylistsPersistRequest(
    val snapshot: List<Playlist>,
    val updatedAt: Long,
)

class MusicRepository(
    private val context: Context? = null,
    private val legacyJsonMigration: LegacyJsonMigration? = null,
    private val melodyDao: MelodyDao? = null,
    private val emotionFailureRepository: EmotionFailureRepository? = null,
) {

    private val songs = mutableListOf<Song>()
    private val playlists = mutableListOf<Playlist>()
    private var nextId = 1
    private var nextPlaylistId = 1

    /**
     * m7（评审 2026-09-03）：全库恢复短路标志——loadSongs 只在首次调用时做
     * 全量 Room 恢复 + 目录同步，后续调用直接返回内存快照。
     */
    @Volatile
    private var libraryLoaded = false

    /** 串行化首次全量恢复（loadSongs），避免启动期并发调用互相短路返回空曲库（2026-10-06）。 */
    private val loadMutex = Mutex()

    private val roomDataSource = melodyDao?.let(::RoomMusicLibraryDataSource)

    // 读写锁：保护 songs / playlists / nextId / nextPlaylistId 的并发访问。
    // 导入（IO 线程写）与 Compose recompose（主线程读）并发时防止 ConcurrentModificationException。
    private val lock = ReentrantReadWriteLock()

    // 后台持久化作用域：单线程 IO 串行落盘（limitedParallelism(1) 保证多次全表快照按提交顺序写入，
    // 后一次快照总是前一次的超集，最终状态正确），不阻塞调用线程（主线程 UI 动作不再等待磁盘写）。
    private val persistDispatcher = Dispatchers.IO.limitedParallelism(1)
    private val persistExceptionHandler = CoroutineExceptionHandler { _, e ->
        AppLog.error(TAG, "persistScope: unhandled persistence failure: ${e.message}", e)
    }
    private val persistScope = CoroutineScope(SupervisorJob() + persistDispatcher + persistExceptionHandler)

    private val songsPersister = roomDataSource?.let { room ->
        LatestSnapshotPersister<SongsPersistRequest>(
            scope = persistScope,
            onError = { request, error ->
                AppLog.error(
                    TAG,
                    "persistSongs: failed to persist ${request.snapshot.size} songs: ${error.message}",
                    error,
                )
            },
        ) { request ->
            room.persistSongs(request.snapshot, importedAt = request.importedAt)
            request.onPersisted?.invoke()
        }
    }
    private val playlistsPersister = roomDataSource?.let { room ->
        LatestSnapshotPersister<PlaylistsPersistRequest>(
            scope = persistScope,
            onError = { request, error ->
                AppLog.error(
                    TAG,
                    "persistPlaylists: failed to persist ${request.snapshot.size} playlists: ${error.message}",
                    error,
                )
            },
        ) { request ->
            room.persistPlaylists(request.snapshot, updatedAt = request.updatedAt)
        }
    }

    /** 测试用：等待所有已提交的持久化写完成后再断言 DAO 状态 */
    @VisibleForTesting
    suspend fun flushPersists() {
        persistScope.coroutineContext[Job]?.children?.forEach { it.join() }
    }

    /**
     * M-4（评审 2026-09-03）：歌曲变更通知改为 SharedFlow 单向广播。
     * 单例 repository 的可变回调字段是经典内存泄漏源（监听者销毁时未置 null 即被长期持有），
     * 且各触发点线程不一致（IO/调用线程）。SharedFlow 由订阅方管理收集生命周期，无反向强引用；
     * extraBufferCapacity=1 保证无订阅者时 tryEmit 也不挂起。
     * 旧回调式 [setSongsChangedListener] 保留为兼容桥（PlayerLibraryFacade 现用路径）。
     */
    @Volatile
    private var onSongsChanged: (() -> Unit)? = null
    private val songsChangedFlow = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /** 流式订阅歌曲变更：由订阅方控制收集生命周期（推荐入口） */
    val songsChanged: SharedFlow<Unit> = songsChangedFlow.asSharedFlow()

    /** 兼容旧回调式订阅：listener 传 null 注销。调用方须在销毁路径显式清理。 */
    fun setSongsChangedListener(listener: (() -> Unit)?) {
        onSongsChanged = listener
    }

    private fun notifySongsChanged() {
        val listener = onSongsChanged
        songsChangedFlow.tryEmit(Unit)
        listener?.invoke()
    }

    // ─────────────────────────────────────────────────────────────
    // 启动恢复：Room 为唯一持久化来源；旧版 JSON 只在迁移时只读消费
    // ─────────────────────────────────────────────────────────────

    /** 启动时恢复歌单和歌曲（先跑一次旧 JSON 只读迁移，再从 Room 读取）。
     *  仅供 [loadSongs] 内部调用（受 loadMutex 串行保护）；外部一律走 [loadSongs]，避免绕过互斥锁。 */
    private suspend fun loadPersistedSongs() {
        val success = withContext(Dispatchers.IO) {
            try {
                legacyJsonMigration?.migrateIfNeeded()
                melodyDao?.let { restoreFromRoom(it) }
                true
            } catch (e: Exception) {
                AppLog.error(TAG, "loadPersistedSongs: failed: ${e.message}", e)
                false
            }
        }
        // 只有恢复成功才置位；失败保持 false，下一次 loadSongs 会重试，
        // 避免一次性异常后 libraryLoaded 永久 true、曲库永远为空且不再重试。
        if (success) libraryLoaded = true
    }

    /**
     * 恢复并返回全库歌曲。
     * m7（评审 2026-09-03）：启动后首次调用做全量 Room 恢复 + 目录同步；
     * 之后再调用（如情绪扫描 Worker）只返回当前快照，避免每次都清空重灌全表。
     *
     * 并发安全（2026-10-06）：启动时 PlayerViewModel 与 EmotionViewModel 同时触发 loadSongs，
     * 用互斥锁串行化「首次全量恢复」，后到者等前一个完成后直接返回已恢复的曲库，
     * 不再出现「库还没恢复完就返回空列表」导致播放队列/进度无法恢复的竞态。
     */
    suspend fun loadSongs(): List<Song> = loadMutex.withLock {
        if (!libraryLoaded) {
            loadPersistedSongs()
        }
        getSongs()
    }

    /** 测试用：重置「已加载」标志，使下一次 [loadSongs] 重新走全量恢复 */
    @VisibleForTesting
    fun resetLibraryLoadedFlag() {
        libraryLoaded = false
    }

    /** 轻量计数(不触发全库恢复), 供进度类 UI 使用. */
    suspend fun countSongs(): Int = withContext(Dispatchers.IO) {
        melodyDao?.songCount() ?: 0
    }

    private suspend fun restoreFromRoom(dao: MelodyDao) {
        val restoredLibrary = RoomMusicLibraryDataSource(dao).restore()

        // 高水位 nextId 是纯 DB 查询（maxKnownSongId 为 suspend），必须在写锁外执行（2026-10-20）：
        // kotlin.concurrent.write 是 inline 扩展，锁内挂起点会被内联进 suspend 函数体。JVM
        // ReentrantReadWriteLock 的锁归属绑定线程——协程在锁内挂起后若在线程池换线程恢复，finally 里的
        // unlock() 由「非持锁线程」执行会抛 IllegalMonitorStateException（对应日志
        // "loadPersistedSongs: failed: null"），且写锁被原线程永久持有不释放，后续所有 lock.read /
        // lock.write 永久阻塞——启动卡死在「启动中...」页。此处先锁外查高水位，锁内只做纯内存变更。
        val maxKnownSongId = dao.maxKnownSongId()
        val maxInLibrary = restoredLibrary.songs.maxOfOrNull { it.id } ?: 0
        // 在清理任何旧关联之前先固化高水位；之后即使删掉最高 ID 及其全部关联，
        // 重启分配仍保持单调，不会继承 EmotionFailureStore 或其他历史状态。
        dao.advanceSongIdHighWater(maxOf(maxKnownSongId ?: 0, maxInLibrary))

        lock.write {
            songs.clear()
            songs.addAll(restoredLibrary.songs)
            playlists.clear()
            playlists.addAll(restoredLibrary.playlists)
            // M-4（评审 2026-10-15）：nextId 以「全库已知最大 songId」（含统计/播放事件/秒切/情绪等
            // 关联表的残留引用）为高水位，防止被删歌曲的 id 在重启后被新导入歌曲复用、继承其统计。
            // SongEntity.id 非自增，maxKnownSongId() 为 null（空库）时回退曲库内最大 id。
            nextId = maxOf(maxKnownSongId ?: maxInLibrary, maxInLibrary) + 1
            nextPlaylistId = (playlists.maxOfOrNull { it.id } ?: 0) + 1
        }
        cleanupOrphanEmotionFailures(restoredLibrary.songs.mapTo(mutableSetOf()) { it.id })
        AppLog.info(TAG, "restoreFromRoom: restored ${restoredLibrary.songs.size} songs, ${restoredLibrary.playlists.size} playlists")
        migrateLegacyAlbumArtUris()
    }

    /**
     * 存量封面 URI 形态迁移（2026-10-27）。
     *
     * 旧版本持久化的是 `file://` 私有缓存路径。平台的 `MediaSessionRecord` 只对
     * `content://` 的 artworkUri 做 URI 授权共享（`file://` 被直接跳过），于是跨进程
     * 消费方（SystemUI 媒体控制卡片 / 通知栏 / Android Auto）读不到 →
     * `MediaDataManager E Unable to load bitmap` + `FileNotFoundException`。
     *
     * 这里把存量 URI **零重解码**改写成 FileProvider 的 `content://`（同一个文件，
     * 只换 URI 形态）并落库。
     *
     * **必须发生在恢复播放之前**：恢复流程会用内存里的 Song 构造 MediaItem，
     * 若这里不改，本次会话发布给 MediaSession 的仍是旧 URI，SystemUI 会持续报错
     * 直到下一次启动。
     */
    private fun migrateLegacyAlbumArtUris() {
        val ctx = context ?: return
        var changed = 0
        lock.write {
            for (i in songs.indices) {
                val song = songs[i]
                val uri = song.albumArtUri ?: continue
                val legacyFile = AlbumArtProvider.legacyCacheFileOf(ctx, uri) ?: continue
                val migrated = if (legacyFile.exists()) {
                    // FileProvider 不可用时保留原 URI（App 内仍可显示封面）
                    AlbumArtProvider.toProviderUri(ctx, legacyFile) ?: uri
                } else {
                    // 缓存文件已被系统清理：摘掉悬空 URI，否则跨进程消费方一直读到 ENOENT
                    null
                }
                if (migrated != uri) {
                    songs[i] = song.copy(albumArtUri = migrated)
                    changed++
                }
            }
        }
        if (changed > 0) {
            AppLog.info(TAG, "migrateLegacyAlbumArtUris: migrated $changed artwork URIs to content://")
            persistSongs()
        }
    }

    /** 测试探针：下一个将分配的歌曲 id（验证 M-4 修复后不复用被删歌曲的 id） */
    internal fun peekNextSongId(): Int = lock.read { nextId }

    /**
     * 异步校验所有歌曲的封面缓存，缓存文件不存在的重新提取。
     * 调用方应在 UI 已显示数据后再调用此方法，避免阻塞启动。
     * @param onFinished 完成回调
     */
    suspend fun refreshAllAlbumArtAsync(onFinished: (() -> Unit)? = null) {
        withContext(Dispatchers.IO) {
            try {
                refreshAllAlbumArtInternal()
            } catch (e: Exception) {
                AppLog.error(TAG, "refreshAllAlbumArtAsync: failed: ${e.message}", e)
            }
        }
        onFinished?.invoke()
    }

    /** 快照当前歌曲列表并排入 Room 落盘队列（无 Room 时为空操作，仅出现在纯内存测试中）。
     *  @param onPersisted Room 全量写入（含歌手/专辑目录重建）完成后回调。
     *  用于修正「先即时通知 UI → 异步落盘」竞态：歌手/专辑目录读自 Room，落盘完成前
     *  UI 刷新会读到旧目录，须等落盘完成后再补一次通知。 */
    private fun persistSongs(onPersisted: (() -> Unit)? = null) {
        val persister = songsPersister ?: return
        val snapshot: List<Song>
        lock.read { snapshot = songs.toList() }
        persister.submit(
            SongsPersistRequest(
                snapshot = snapshot,
                importedAt = System.currentTimeMillis(),
                onPersisted = onPersisted,
            ),
        )
        AppLog.debug(TAG, "persistSongs: queued ${snapshot.size} songs to Room")
    }

    /** 快照当前歌单列表并排入 Room 落盘队列（无 Room 时为空操作，仅出现在纯内存测试中）。 */
    private fun persistPlaylists() {
        val persister = playlistsPersister ?: return
        val snapshot: List<Playlist>
        lock.read { snapshot = playlists.toList() }
        persister.submit(
            PlaylistsPersistRequest(
                snapshot = snapshot,
                updatedAt = System.currentTimeMillis(),
            ),
        )
        AppLog.debug(TAG, "persistPlaylists: queued ${snapshot.size} playlists to Room")
    }

    /** 失败后无需用户重做内存操作：重试各自保留的最新歌曲/歌单快照。 */
    fun retryPendingPersists() {
        songsPersister?.retry()
        playlistsPersister?.retry()
    }

    @VisibleForTesting
    internal fun songsPersistenceStatus(): AsyncPersistenceStatus =
        songsPersister?.status ?: AsyncPersistenceStatus(dirty = false, error = null)

    @VisibleForTesting
    internal fun playlistsPersistenceStatus(): AsyncPersistenceStatus =
        playlistsPersister?.status ?: AsyncPersistenceStatus(dirty = false, error = null)

    @VisibleForTesting
    internal fun pendingSongsSnapshot(): List<Song>? = songsPersister?.pendingSnapshot()?.snapshot

    fun getSongs(): List<Song> = lock.read { songs.toList() }

    fun observeSongsSnapshot(): List<Song> = getSongs()

    /**
     * 曲库里是否还有这首歌（**不产生任何分配**）。
     *
     * 评审 2026-10-27 · M-2：批扫 Worker 每分析完一首歌都要确认「是否已被用户
     * 删除」（防孤儿情绪行）。原先走 `observeSongsSnapshot()`——每次都**拷贝整份
     * 曲库**再做 O(n) 扫描。这里直接在线程安全的读锁内做一次无分配的线性判定。
     */
    suspend fun containsSong(songId: Int): Boolean = lock.read {
        songs.any { it.id == songId }
    }

    /**
     * 从持久化的 artists 表查询歌手目录（按歌手名排序）。
     * 无 Room 时回退到内存歌曲派生。
     */
    suspend fun loadLibraryArtists(): List<ArtistEntry> {
        val dao = melodyDao ?: return LibraryCatalog.deriveArtists(getSongs())
        val rows = dao.artistCatalog()
        return rows.map { row ->
            ArtistEntry(
                name = row.name,
                songCount = row.songCount,
                albumCount = row.albumCount,
                coverUri = row.coverUri?.let(Uri::parse),
            )
        }
    }

    /**
     * 从持久化的 albums 表查询专辑目录（按专辑名排序）。
     * 无 Room 时回退到内存歌曲派生。
     */
    suspend fun loadLibraryAlbums(): List<AlbumEntry> {
        val dao = melodyDao ?: return LibraryCatalog.deriveAlbums(getSongs())
        val rows = dao.albumCatalog()
        val albumArtistNames = dao.albumArtistNames()
            .groupBy { it.albumId }
            .mapValues { (_, names) -> names.map { it.artistName } }
        return rows.map { row ->
            AlbumEntry(
                name = row.name,
                artistNames = albumArtistNames[row.albumId].orEmpty(),
                songCount = row.songCount,
                coverUri = row.coverUri?.let(Uri::parse),
            )
        }
    }

    /**
     * 按歌曲标题分组（同名歌曲归为一组）。
     *
     * 返回列表中每组至少包含一首歌曲。
     * 分组用于歌单列表和本地音乐列表的 UI 展示，避免显示重复项。
     *
     * @return 按原始顺序排列的分组列表，每组第一个元素为组代表
     */
    fun getSongGroups(): List<List<Song>> = lock.read {
        songs.filter { it.uri != null }
            .groupBy { it.groupKey }
            .values
            .toList()
    }

    /**
     * 查找与指定歌曲同名（同 groupKey）的所有歌曲。
     *
     * @param song 目标歌曲
     * @return 同名的所有歌曲列表（包含自身）
     */
    fun getSongsWithSameName(song: Song): List<Song> = lock.read {
        songs.filter { it.groupKey == song.groupKey && it.uri != null }
    }

    /**
     * 校验所有歌曲的封面缓存，缓存文件不存在的重新提取。
     * 使用 Semaphore 控制并发，避免 IO 过载。
     */
    suspend fun refreshAllAlbumArt() {
        withContext(Dispatchers.IO) {
            refreshAllAlbumArtInternal()
        }
    }

    private fun refreshAllAlbumArtInternal() {
        val ctx = context ?: return
        if (lock.read { songs.isEmpty() }) return

        // M-2（评审 2026-09-03）：封面提取（MediaMetadataRetriever + 解码 + 落盘）单首可达
        // 几十~几百 ms，绝不能在写锁内执行——否则大曲库下所有 getSongs() 读锁被阻塞数秒。
        // 改为：读锁快照 → 锁外逐首提取 → 短写锁批量回写。
        val snapshot = lock.read { songs.toList() }
        AppLog.info(TAG, "refreshAllAlbumArt: checking ${snapshot.size} songs...")
        data class AlbumArtUpdate(val songId: Int, val newUri: android.net.Uri?)
        val updates = mutableListOf<AlbumArtUpdate>()

        // 串行逐个检查即可，启动时执行一次
        for (song in snapshot) {
            val newUri = AlbumArtExtractor.refreshAlbumArtIfNeeded(ctx, song)
            if (newUri != song.albumArtUri) {
                // 封面发生变化（之前为 null、缓存失效被重新提取，或旧引用失效被清除）
                updates += AlbumArtUpdate(song.id, newUri)
            }
        }

        if (updates.isNotEmpty()) {
            lock.write {
                // 评审 2026-10-27 · M-8：原实现在写锁内对每条 update 做一次 O(n) 的
                // indexOfFirst —— 1000 首 × 1000 首 = 100 万次比较，且全程持有写锁，
                // 读路径（getSongs，供 Compose 重组）会被整段阻塞。
                // 改为循环前一次性建 id→下标索引，循环内 O(1) 查表。
                val indexById = songs.withIndex().associate { (i, s) -> s.id to i }
                for (update in updates) {
                    val idx = indexById[update.songId]
                    if (idx != null) {
                        songs[idx] = songs[idx].copy(albumArtUri = update.newUri)
                    }
                }
                persistSongs()
            }
            AppLog.info(TAG, "refreshAllAlbumArt: updated ${updates.size} covers")
        }
        // 通知 UI 刷新
        notifySongsChanged()
    }

    fun getPlaylists(): List<Playlist> = lock.read { playlists.toList() }

    // ─────────────────────────────────────────────────────────────
    // 导入整个文件夹（来自 OpenDocumentTree picker）
    // 支持 1000+ 文件，封面提取并行执行，不阻塞主线程
    // ─────────────────────────────────────────────────────────────
    /**
     * 保留原数量契约；需要区分零新增原因时调用 [addFolderDetailed]。
     */
    suspend fun addFolder(
        treeUri: Uri,
        onProgress: ((processed: Int, total: Int) -> Unit)? = null
    ): Int = addFolderDetailed(treeUri, onProgress).addedCount

    /**
     * @param treeUri OpenDocumentTree 返回的 tree URI
     * @param onProgress 进度回调：(已处理数, 总数)
     * @return 可区分新增、全重复、空目录、权限与失败的结构化结果
     */
    suspend fun addFolderDetailed(
        treeUri: Uri,
        onProgress: ((processed: Int, total: Int) -> Unit)? = null
    ): FolderImportResult = withContext(Dispatchers.IO) {
        val importStartedAt = PerformanceTrace.nowMs()
        val ctx = context ?: return@withContext FolderImportResult.Failure("应用上下文不可用")

        // 持久化树形 URI 权限。
        //
        // 评审 2026-12-21 · R-74：**READ 是最低要求，WRITE 是可选的**。
        // 旧实现一次性请求 READ|WRITE，只读 Provider 上会抛 SecurityException，
        // 结果整次导入被判为「权限拒绝」——用户选了个可读的目录却什么都导不进来。
        // 现在：先按 READ|WRITE 取（可写 Provider 的正常路径），失败则降级为只读导入；
        // 删除单曲时另行检查 canWrite（见 SongFileOps.deleteBackingFile）。
        val readFlag = android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
        val writeFlag = android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        try {
            ctx.contentResolver.takePersistableUriPermission(treeUri, readFlag or writeFlag)
        } catch (e: SecurityException) {
            AppLog.warning(
                TAG,
                "addFolder: write permission unavailable, falling back to read-only: ${e.message}",
            )
            try {
                ctx.contentResolver.takePersistableUriPermission(treeUri, readFlag)
            } catch (e2: SecurityException) {
                AppLog.error(TAG, "addFolder: cannot persist read permission", e2)
                return@withContext FolderImportResult.PermissionDenied
            }
        }

        val rootDoc = DocumentFile.fromTreeUri(ctx, treeUri)
            ?: run {
                AppLog.error(TAG, "addFolder: cannot open selected tree")
                return@withContext FolderImportResult.Failure("无法打开所选文件夹")
            }

        val folderName = rootDoc.name ?: treeUri.lastPathSegment ?: "新文件夹"
        AppLog.info(TAG, "addFolder: scanning selected folder")

        // 递归扫描音频和 LRC 文件。
        // 优先用 java.io.File 直遍历真实路径（需 READ_MEDIA_AUDIO 且目录在主存储，
        // 省掉逐目录的 DocumentsProvider 往返，可快两个数量级）；不满足或结果为空时回退 SAF 枚举。
        val audioFiles = mutableListOf<ScannedAudioFile>()
        val lrcFilesByKey = mutableMapOf<String, Uri>()
        val scanStartedAt = PerformanceTrace.nowMs()
        val fastScanUsed = LibraryImportScanner.tryFastFileScan(ctx, treeUri, audioFiles, lrcFilesByKey)
        if (!fastScanUsed || audioFiles.isEmpty()) {
            audioFiles.clear()
            lrcFilesByKey.clear()
            LibraryImportScanner.collectLibraryFiles(rootDoc, audioFiles, lrcFilesByKey, depth = 0, relativeDir = "")
        }
        PerformanceTrace.log(
            operation = "music_import_scan",
            elapsedMs = PerformanceTrace.nowMs() - scanStartedAt,
            metadata = mapOf(
                "scanMode" to if (fastScanUsed && audioFiles.isNotEmpty()) "file" else "saf",
                "audioFileCount" to audioFiles.size,
                "lrcFileCount" to lrcFilesByKey.size,
            ),
        )
        AppLog.info(TAG, "addFolder: found ${audioFiles.size} audio files and ${lrcFilesByKey.size} lrc files")

        if (audioFiles.isEmpty()) return@withContext FolderImportResult.EmptyDirectory

        // 创建对应歌单（已在 IO 线程，无需额外同步，但锁内操作）
        val playlist = lock.write { createPlaylistInternal(folderName) }

        // 已存在 URI 集合 + 真实路径集合，用于快速去重（O(1) 查找）。
        // uri 不同但真实文件路径相同（同一物理文件经不同 SAF tree 重复导入）也能拦下。
        val existingSongSnapshot = lock.read { songs.toList() }
        val importUris = ConcurrentHashMap.newKeySet<Uri>().apply {
            addAll(existingSongSnapshot.mapNotNullTo(mutableSetOf()) { it.uri })
        }
        val existingRealPaths = ConcurrentHashMap.newKeySet<String>().apply {
            addAll(existingSongSnapshot.mapNotNullTo(mutableSetOf()) {
                SongPathResolver.resolveRealPath(ctx, it.uri)
            })
        }

        // 并行度：按可用核心自适应，clamp 到 [4, 16]（I/O 等待型负载，低配机防内存尖峰/高配机充分并行）
        val cores = Runtime.getRuntime().availableProcessors()
        val parallelism = cores.coerceIn(4, 16)
        AppLog.info(TAG, "addFolder: parallelism=$parallelism (cores=$cores)")
        val processedCount = AtomicInteger(0)
        val addedCount = AtomicInteger(0)
        val duplicateCount = AtomicInteger(0)

        // 清零封面缓存统计，便于导入结束后核对按内容哈希去重的效果
        AlbumArtExtractor.resetCacheStats()

        try {
            importInParallel(
                items = audioFiles,
                parallelism = parallelism,
                onFailure = { audioFile, error ->
                    AppLog.warning(TAG, "addFolder: skip ${audioFile.uri}: ${error.message}")
                    onProgress?.invoke(processedCount.incrementAndGet(), audioFiles.size)
                },
            ) { audioFile ->
                val fileUri = audioFile.uri

                // 去重检查：uri 相同 或 真实物理路径相同(经不同 tree 重复导入)都跳过
                if (!importUris.add(fileUri)) {
                    duplicateCount.incrementAndGet()
                    onProgress?.invoke(processedCount.incrementAndGet(), audioFiles.size)
                    return@importInParallel null
                }
                val realPath = SongPathResolver.resolveRealPath(ctx, fileUri)
                if (realPath != null && !existingRealPaths.add(realPath)) {
                    duplicateCount.incrementAndGet()
                    AppLog.info(
                        TAG,
                        "addFolder: skip duplicate real path (imported via another tree) -> $realPath"
                    )
                    onProgress?.invoke(processedCount.incrementAndGet(), audioFiles.size)
                    return@importInParallel null
                }

                val displayName = audioFile.displayName
                val fallbackTitle = AudioFileUtils.stripAudioExtension(displayName)

                // 单次 MMR 打开同时提取元数据 + 内嵌封面字节（省一次 setDataSource，导入大文件夹的主要优化）
                val extracted = AudioMetadataExtractor.extractMetadataWithEmbeddedArt(
                    ctx,
                    fileUri,
                    fallbackTitle,
                )

                val songId: Int
                val albumArtUri: Uri?

                // 封面解码/压缩/落盘也在 IO 线程完成，避免主线程阻塞
                lock.write { songId = nextId++ }
                albumArtUri = AlbumArtExtractor.getAlbumArtUri(
                    ctx,
                    fileUri,
                    preExtractedBytes = extracted.embeddedArtBytes,
                )

                val song = Song(
                    id = songId,
                    title = extracted.metadata.title,
                    artist = extracted.metadata.artist,
                    album = extracted.metadata.album,
                    sampleRate = extracted.metadata.sampleRate,
                    bitDepth = extracted.metadata.bitDepth,
                    bitRateKbps = extracted.metadata.bitRateKbps,
                    channelCount = extracted.metadata.channelCount,
                    audioCodec = extracted.metadata.audioCodec,
                    spatialAudio = extracted.metadata.spatialAudio,
                    durationMs = extracted.metadata.durationMs,
                    uri = fileUri,
                    albumArtUri = albumArtUri,
                    lrcUri = lrcFilesByKey[audioFile.matchKey],
                )

                lock.write {
                    songs.add(song)
                    addSongToPlaylistInternal(playlist.id, song.id, persist = false)
                    processedCount.incrementAndGet()
                    addedCount.incrementAndGet()
                }

                onProgress?.invoke(processedCount.get(), audioFiles.size)
                song
            }
        } finally {
            // 明确选择“提交成功部分”：普通单文件失败与外层取消都统一收尾。
            // 取消仍由 importInParallel 继续抛出，但已加入内存的成功项不会只留在内存。
            updatePlaylistSongCount(playlist.id)
            persistSongs()
            persistPlaylists()
            notifySongsChanged()
        }
        val finalAddedCount = addedCount.get()
        AppLog.info(
            TAG,
            "addFolder: album art stats: uniqueCached=${AlbumArtExtractor.cacheWriteCount} " +
                "cacheHits=${AlbumArtExtractor.cacheHitCount}"
        )
        AppLog.info(TAG, "addFolder: added $finalAddedCount songs (skipped ${audioFiles.size - finalAddedCount})")
        PerformanceTrace.log(
            operation = "music_import_folder",
            elapsedMs = PerformanceTrace.nowMs() - importStartedAt,
            metadata = mapOf(
                "audioFileCount" to audioFiles.size,
                "addedCount" to finalAddedCount,
                "skippedCount" to audioFiles.size - finalAddedCount,
            ),
        )
        FolderImportResult.fromScan(
            audioFileCount = audioFiles.size,
            addedCount = finalAddedCount,
            duplicateCount = duplicateCount.get(),
        )
    }

    suspend fun importFolder(
        treeUri: Uri,
        onProgress: (processed: Int, total: Int) -> Unit,
    ): Int = addFolder(treeUri, onProgress)

    suspend fun importFolderDetailed(
        treeUri: Uri,
        onProgress: (processed: Int, total: Int) -> Unit,
    ): FolderImportResult = addFolderDetailed(treeUri, onProgress)


    // ─────────────────────────────────────────────────────────────
    // 歌单管理
    // ─────────────────────────────────────────────────────────────

    fun createPlaylist(name: String): Playlist = lock.write {
        createPlaylistInternal(name)
    }

    /** 内部版本：不加锁，由调用方负责持有写锁 */
    private fun createPlaylistInternal(name: String): Playlist {
        // 防止重复创建同名歌单
        playlists.find { it.name == name }?.let { return it }
        val playlist = Playlist(id = nextPlaylistId++, name = name, songCount = 0)
        playlists.add(playlist)
        persistPlaylists()
        AppLog.info(TAG, "createPlaylist: id=${playlist.id}")
        return playlist
    }

    fun addSongToPlaylist(playlistId: Int, songId: Int): Boolean = lock.write {
        addSongToPlaylistInternal(playlistId, songId)
    }

    /**
     * 批量加入歌单：单次持写锁、批量改内存、只持久化一次，避免逐首全量快照导致大列表加入时卡顿/ANR。
     * @return 实际新增的歌曲数（已存在/无效跳过）
     */
    fun addSongsToPlaylist(playlistId: Int, songIds: List<Int>): Int = lock.write {
        var added = 0
        // 输入重复项与已存在成员仍按既有“跳过”契约处理，绝不写入重复 cross-ref。
        songIds.distinct().forEach { songId ->
            if (addSongToPlaylistInternal(playlistId, songId, persist = false)) added++
        }
        if (added > 0) persistPlaylists()
        added
    }

    /** 内部版本：不加锁，由调用方负责持有写锁 */
    private fun addSongToPlaylistInternal(playlistId: Int, songId: Int, persist: Boolean = true): Boolean {
        val index = playlists.indexOfFirst { it.id == playlistId }
        if (index < 0) return false
        if (songs.none { it.id == songId }) return false
        val playlist = playlists[index]
        if (playlist.songIds.contains(songId)) return false
        // songIds 为不可变 List，增改用 copy 生成新实例
        playlists[index] = playlist.copy(songIds = playlist.songIds + songId)
        updatePlaylistSongCount(playlistId)
        if (persist) persistPlaylists()
        return true
    }

    /** 将歌曲从指定歌单中移除 */
    fun removeSongFromPlaylist(playlistId: Int, songId: Int): Boolean = lock.write {
        val index = playlists.indexOfFirst { it.id == playlistId }
        if (index < 0) return@write false
        val playlist = playlists[index]
        val newSongIds = playlist.songIds - songId
        if (newSongIds.size == playlist.songIds.size) return@write false
        playlists[index] = playlist.copy(songIds = newSongIds)
        updatePlaylistSongCount(playlistId)
        persistPlaylists()
        AppLog.info(TAG, "removeSongFromPlaylist: song=$songId from playlist=$playlistId")
        true
    }

    /** 调整歌单内歌曲顺序（持久化 sortOrder）；输入必须是当前成员的完整排列。 */
    fun reorderPlaylist(playlistId: Int, orderedSongIds: List<Int>): Boolean = lock.write {
        val index = playlists.indexOfFirst { it.id == playlistId }
        if (index < 0) return@write false
        val current = playlists[index].songIds
        if (orderedSongIds.size != current.size) return@write false
        if (orderedSongIds.toSet().size != orderedSongIds.size) return@write false
        if (current.toSet().size != current.size) return@write false
        if (orderedSongIds.sorted() != current.sorted()) return@write false
        if (orderedSongIds.any { songId -> songs.none { it.id == songId } }) return@write false
        playlists[index] = playlists[index].copy(songIds = orderedSongIds)
        persistPlaylists()
        AppLog.info(TAG, "reorderPlaylist: id=$playlistId, count=${orderedSongIds.size}")
        true
    }

    /** 一次性整体替换歌单内容（单次写锁 + 单次落盘；m-9，评审 2026-10-15） */
    fun replacePlaylistSongs(playlistId: Int, songIds: List<Int>): Boolean = lock.write {
        val index = playlists.indexOfFirst { it.id == playlistId }
        if (index < 0) return@write false
        if (songIds.toSet().size != songIds.size) return@write false
        if (songIds.any { songId -> songs.none { it.id == songId } }) return@write false
        playlists[index] = playlists[index].copy(songIds = songIds)
        updatePlaylistSongCount(playlistId)
        persistPlaylists()
        AppLog.info(TAG, "replacePlaylistSongs: id=$playlistId, count=${songIds.size}")
        true
    }

    /** 删除歌单（仅删除歌单本身，不删除歌曲） */
    fun deletePlaylist(playlistId: Int): Boolean = lock.write {
        val removed = playlists.removeIf { it.id == playlistId }
        if (removed) {
            persistPlaylists()
            AppLog.info(TAG, "deletePlaylist: id=$playlistId")
        }
        removed
    }

    /** 重命名歌单 */
    fun renamePlaylist(playlistId: Int, newName: String): Boolean = lock.write {
        val index = playlists.indexOfFirst { it.id == playlistId }
        if (index < 0) return@write false
        // 防止与其他歌单同名
        if (playlists.any { it.id != playlistId && it.name == newName }) return@write false
        val old = playlists[index]
        playlists[index] = old.copy(name = newName)
        persistPlaylists()
        AppLog.info(TAG, "renamePlaylist: id=$playlistId")
        true
    }

    /** 判断歌曲是否在指定歌单中 */
    fun isSongInPlaylist(playlistId: Int, songId: Int): Boolean = lock.read {
        val playlist = playlists.find { it.id == playlistId } ?: return@read false
        playlist.songIds.contains(songId)
    }

    fun getSongsByPlaylistId(playlistId: Int): List<Song> = lock.read {
        val playlist = playlists.find { it.id == playlistId } ?: return@read emptyList()
        // m8（评审 2026-09-03）：先建索引再映射，避免 songIds × songs 的 O(n²) find
        val songsById = songs.associateBy { it.id }
        playlist.songIds.mapNotNull(songsById::get)
    }

    /**
     * M-11（评审 2026-09-03）：改为 private 并利用 ReentrantReadWriteLock 可重入特性补写锁。
     * 此前该方法是 public 且直接无锁写共享列表，靠"调用方已持锁"的注释维持不变量；
     * 补锁后锁内/锁外调用均安全（重入不死锁），外部不再有绕过锁的入口。
     */
    private fun updatePlaylistSongCount(playlistId: Int) = lock.write {
        val index = playlists.indexOfFirst { it.id == playlistId }
        if (index < 0) return@write
        val old = playlists[index]
        playlists[index] = old.copy(songCount = old.songIds.size)
    }

    // ─────────────────────────────────────────────────────────────
    // 歌曲管理
    // ─────────────────────────────────────────────────────────────

    /**
     * 删除歌曲：
     * 1. 先删除 SAF 指向的物理文件（M-3，评审 2026-09-03：DocumentFile 跨进程调用，
     *    挂起在 Dispatchers.IO 执行，不再阻塞调用线程）
     * 2. 文件删除成功后，再从歌曲列表和所有歌单中移除
     * 3. 持久化更新后的数据
     */
    suspend fun deleteSong(songId: Int): DeleteSongResult = withContext(Dispatchers.IO) {
        val song = lock.read {
            songs.firstOrNull { it.id == songId }
        } ?: return@withContext DeleteSongResult.Failure("歌曲不存在或已被删除")

        val fileDeleteResult = SongFileOps.deleteBackingFile(context, song)
        if (fileDeleteResult is BackingFileDeleteResult.Failure) {
            return@withContext DeleteSongResult.Failure(fileDeleteResult.reason)
        }

        val result = lock.write {
            val songIndex = songs.indexOfFirst { it.id == songId }
            if (songIndex < 0) return@write DeleteSongResult.Failure("歌曲不存在或已被删除")

            for (index in playlists.indices) {
                val playlist = playlists[index]
                if (playlist.songIds.contains(songId)) {
                    playlists[index] = playlist.copy(songIds = playlist.songIds - songId)
                    updatePlaylistSongCount(playlist.id)
                }
            }
            songs.removeAt(songIndex)

            persistSongs()
            persistPlaylists()
            AppLog.info(TAG, "deleteSong: deleted song id=$songId")
            DeleteSongResult.Success(
                song = song,
                message = when (fileDeleteResult) {
                    BackingFileDeleteResult.Deleted -> "已删除「${song.title}」"
                    BackingFileDeleteResult.AlreadyMissing -> "文件已不存在，已从列表移除「${song.title}」"
                    is BackingFileDeleteResult.Failure -> fileDeleteResult.reason
                }
            )
        }
        // M-4（评审 2026-10-15）：全量清理被删歌曲的关联数据（播放统计/播放事件/秒切/短播计数/情绪行），
        // 复用与文件校验一致的清理路径；旧实现只清情绪行，遗留孤儿统计会被重启后复用同 id 的新歌继承。
        cleanupMissingSongAssociations(setOf(songId))
        // 通知 UI 刷新（歌曲、歌单、曲库歌手/专辑目录）
        notifySongsChanged()
        result
    }

    /**
     * 校验本地歌曲文件有效性（后台执行，不阻塞 UI）。
     *
     * 扫描每首歌曲对应的本地文件是否可打开；对文件已缺失的歌曲：
     * 1. 从歌曲列表与所有歌单中移除（songIds 引用一并清除）
     * 2. 清理其在播放统计 / 秒切 / 播放事件等关联持久化数据中的记录
     * 3. 触发曲库刷新（歌曲、歌单、歌手/专辑目录）
     *
     * @return 处理汇总（含被清理歌曲 id 列表）
     */
    suspend fun validateAndCleanupLocalFiles(): LocalFileValidationResult =
        validateAndCleanupLocalFiles(FileCheckMode.QUICK)

    /**
     * 带元数据刷新的文件校验。
     *
     * 流程：
     * 1. 缺失检测：仅明确不存在的歌曲移除并清理关联数据；权限/I/O 等校验失败保留
     * 2. 元数据刷新：
     *    - [FileCheckMode.QUICK] 按「文件大小 + 最后修改时间」指纹预筛，仅重新提取变化者；
     *    - [FileCheckMode.DEEP] 对 URI 存活的全部歌曲重新提取。
     *    变化的歌就地更新 title/artist/album/sampleRate/durationMs/封面，保留 songId，
     *    播放统计 / 秒切 / 情绪 / 歌单关联全部延续。
     */
    suspend fun validateAndCleanupLocalFiles(mode: FileCheckMode): LocalFileValidationResult = withContext(Dispatchers.IO) {
        val snapshot = lock.read { songs.toList() }
        if (snapshot.isEmpty()) {
            return@withContext LocalFileValidationResult(
                totalSongs = 0,
                missingCount = 0,
                removedPlaylistRefs = 0,
                removedSongIds = emptyList(),
                metadataUpdatedCount = 0,
                mode = mode,
            )
        }

        val existenceBySongId = snapshot.mapNotNull { song ->
            val uri = song.uri ?: return@mapNotNull null
            song.id to SongFileOps.fileExists(context, uri)
        }.toMap()
        val missingIds = existenceBySongId
            .filterValues { it == SongFileExistence.MISSING }
            .keys
        val checkFailedCount = existenceBySongId.count { it.value == SongFileExistence.CHECK_FAILED }

        var removedPlaylistRefs = 0
        if (missingIds.isNotEmpty()) {
            lock.write {
                for (index in playlists.indices) {
                    val playlist = playlists[index]
                    val kept = playlist.songIds.filterNot { it in missingIds }
                    if (kept.size != playlist.songIds.size) {
                        playlists[index] = playlist.copy(songIds = kept)
                        removedPlaylistRefs += playlist.songIds.size - kept.size
                        updatePlaylistSongCount(playlist.id)
                    }
                }
                songs.removeAll { it.id in missingIds }
                persistSongs()
                persistPlaylists()
            }

            cleanupMissingSongAssociations(missingIds)
        }

        // 校验失败的歌曲整首跳过；只有确认可打开的文件才进入元数据刷新。
        val aliveSongs = snapshot.filter { existenceBySongId[it.id] == SongFileExistence.EXISTS }
        val candidates: List<Song> = when (mode) {
            FileCheckMode.DEEP -> aliveSongs
            FileCheckMode.QUICK -> aliveSongs.filter {
                SongFileOps.shouldInspectForQuickValidation(context, it)
            }
        }
        val updatedCount = if (candidates.isEmpty()) {
            0
        } else {
            refreshMetadata(candidates)
        }

        if (missingIds.isEmpty() && checkFailedCount == 0 && updatedCount == 0) {
            AppLog.info(TAG, "validateAndCleanupLocalFiles($mode): all ${snapshot.size} songs clean")
        } else {
            AppLog.info(
                TAG,
                "validateAndCleanupLocalFiles($mode): removed ${missingIds.size} missing, " +
                    "skipped $checkFailedCount check failures, $removedPlaylistRefs playlist refs, " +
                    "$updatedCount/${candidates.size} metadata updated",
            )
        }
        // 任何变化(删歌或元数据更新)都要通知 UI 刷新快照, 否则元数据更新要重启才可见
        if (missingIds.isNotEmpty() || updatedCount > 0) {
            notifySongsChanged()
        }
        LocalFileValidationResult(
            totalSongs = snapshot.size,
            missingCount = missingIds.size,
            removedPlaylistRefs = removedPlaylistRefs,
            removedSongIds = missingIds.toList(),
            metadataUpdatedCount = updatedCount,
            mode = mode,
        )
    }

    /**
     * 扫描曲库中同一物理文件（真实路径相同）重复入库的重复组。
     *
     * 依赖 [SongPathResolver] 将每条歌曲 URI 解析为真实磁盘路径做归一；
     * 解析不出的歌曲（无法定位物理文件）不进组，避免误判。
     *
     * @return 存在重复的组；只返回 [DuplicateSongGroup.isDuplicate] 为 true 的组
     */
    suspend fun scanDuplicateSongGroups(): List<DuplicateSongGroup> = withContext(Dispatchers.IO) {
        val ctx = context ?: return@withContext emptyList()
        val snapshot = lock.read { songs.toList() }

        // path → (song) 分组，保留每次 map 的最小 songId（即最早导入）
        val byPath = HashMap<String, MutableList<Song>>()
        snapshot.forEach { song ->
            val p = SongPathResolver.resolveRealPath(ctx, song.uri) ?: return@forEach
            byPath.getOrPut(p) { mutableListOf() }.add(song)
        }

        byPath.map { (path, songs) ->
            DuplicateSongGroup(
                realPath = path,
                songs = songs.sortedBy { it.id },
            )
        }
            .filter { it.isDuplicate }
            .sortedBy { it.keep.id }
    }

    /**
     * 清理重复：保留每组 songId 最小的一条，移除其余重复项。
     *
     * 重复项**只从曲库移除**（songIds 引用 + 持久化），**不删除底层物理文件**
     * （保留项仍指向同一文件，删物理文件会连保留项一起毁掉）。
     * 同时清理重复项在播放统计/秒切/情绪等关联数据中的记录。
     *
     * @param groupIds 要从哪些组清理重复（传 null = 清理全部重复组）
     * @return 清理掉的重复歌曲 id 列表
     */
    suspend fun deduplicateSongs(groups: List<DuplicateSongGroup>): List<Int> =
        withContext(Dispatchers.IO) {
            if (groups.isEmpty()) return@withContext emptyList()

            val toRemove = groups
                .filter { it.isDuplicate }
                .flatMap { it.duplicates }
                .map { it.id }
                .toSet()
            if (toRemove.isEmpty()) return@withContext emptyList()

            lock.write {
                for (index in playlists.indices) {
                    val playlist = playlists[index]
                    val kept = playlist.songIds.filterNot { it in toRemove }
                    if (kept.size != playlist.songIds.size) {
                        playlists[index] = playlist.copy(songIds = kept)
                        updatePlaylistSongCount(playlist.id)
                    }
                }
                songs.removeAll { it.id in toRemove }
                persistSongs()
                persistPlaylists()
            }

            // 清除重复项在播放统计 / 秒切 / 情绪等表里的孤儿关联
            cleanupMissingSongAssociations(toRemove)

            notifySongsChanged()
            AppLog.info(TAG, "deduplicateSongs: removed ${toRemove.size} duplicate songs")
            toRemove.toList()
        }

    /**
     * 重新提取并就地更新元数据。并行度 8（与 addFolder 一致），仅写有实际变化的行。
     * 封面缓存按 songId 命名：元数据变了但封面通常不变（同一首歌），故只在提取出的
     * 歌名/歌手/专辑与旧值不同时才删除旧封面缓存重新提取。
     */
    private suspend fun refreshMetadata(candidates: List<Song>): Int = withContext(Dispatchers.IO) {
        val ctx = context ?: return@withContext 0
        // 评审 2026-10-27 · M-8：原实现在每首候选歌的 async 内各自抢一次写锁，
        // 锁内做 O(n) 的 indexOfFirst —— 并发度 8 下每首歌都线性扫一遍整库，
        // 且写锁被频繁抢占，读路径（getSongs）会被反复阻塞。
        // 改为：async 内只做**无锁**的元数据/封面/指纹提取，收集结果后
        // **一次性**加写锁批量落库（循环前建 id→下标索引，O(1) 查表）。
        data class RefreshResult(
            val songId: Int,
            val title: String,
            val artist: String,
            val album: String,
            val sampleRate: Int,
            val bitDepth: Int,
            val bitRateKbps: Int,
            val channelCount: Int,
            val audioCodec: String,
            val spatialAudio: Boolean,
            val durationMs: Long,
            val albumArtUri: android.net.Uri?,
            val fileFingerprint: String?,
        )
        val results = kotlinx.coroutines.coroutineScope {
            candidates.map { song ->
                async(Dispatchers.IO) {
                    val uri = song.uri ?: return@async null
                    val displayName = try {
                        DocumentFile.fromSingleUri(ctx, uri)?.name
                    } catch (_: Exception) {
                        null
                    } ?: song.title
                    val fallbackTitle = AudioFileUtils.stripAudioExtension(displayName)
                    val meta = AudioMetadataExtractor.extractMetadata(ctx, uri, fallbackTitle)

                    val metadataChanged = meta.title != song.title ||
                        meta.artist != song.artist ||
                        meta.album != song.album ||
                        (meta.sampleRate != 0 && meta.sampleRate != song.sampleRate) ||
                        // 位深参与变化判定：老库 bitDepth=0，深度校验首次读到 24bit 时才会回写
                        (meta.bitDepth != 0 && meta.bitDepth != song.bitDepth) ||
                        (meta.bitRateKbps != 0 && meta.bitRateKbps != song.bitRateKbps) ||
                        (meta.channelCount != 0 && meta.channelCount != song.channelCount) ||
                        (meta.audioCodec.isNotBlank() && meta.audioCodec != song.audioCodec) ||
                        // codec 读取失败时不动 spatialAudio，避免把已识别的 true 清掉
                        (meta.audioCodec.isNotBlank() && meta.spatialAudio != song.spatialAudio) ||
                        (meta.durationMs > 0L && meta.durationMs != song.durationMs)

                    // 封面：仅当专辑/歌手变化时重取（同一首歌换封面极少见）。
                    // 缓存按内容哈希命名：封面内容没变会自动复用旧文件，变了会落新哈希文件，无需手动清缓存
                    var newArtUri = song.albumArtUri
                    if (meta.album != song.album || meta.artist != song.artist) {
                        try {
                            newArtUri = AlbumArtExtractor.getAlbumArtUri(ctx, uri)
                        } catch (e: Exception) {
                            AppLog.debug(TAG, "art refresh failed song=${song.id}: ${e.message}")
                        }
                    }

                    // 顺手把本次打开时的文件指纹写回, 下次 Quick 预筛即以此为准
                    val newFingerprint = try {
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
                            "$size/$mtime"
                        }
                    } catch (_: Exception) {
                        null
                    }
                    if (!SongFileOps.shouldPersistMetadataRefresh(
                            metadataChanged = metadataChanged,
                            previousFingerprint = song.fileFingerprint,
                            currentFingerprint = newFingerprint,
                        )
                    ) {
                        return@async null
                    }

                    if (metadataChanged) {
                        AppLog.info(TAG, "metadata refreshed: id=${song.id} '${song.title}' -> '${meta.title}'")
                    }
                    RefreshResult(
                        songId = song.id,
                        title = meta.title,
                        artist = meta.artist,
                        album = meta.album,
                        sampleRate = meta.sampleRate,
                        bitDepth = meta.bitDepth,
                        bitRateKbps = meta.bitRateKbps,
                        channelCount = meta.channelCount,
                        audioCodec = meta.audioCodec,
                        spatialAudio = meta.spatialAudio,
                        durationMs = meta.durationMs,
                        albumArtUri = newArtUri,
                        fileFingerprint = newFingerprint,
                    )
                }
            }.awaitAll().filterNotNull()
        }
        if (results.isEmpty()) return@withContext 0
        lock.write {
            val indexById = songs.withIndex().associate { (i, s) -> s.id to i }
            for (r in results) {
                val idx = indexById[r.songId]
                if (idx != null) {
                    songs[idx] = songs[idx].copy(
                        title = r.title,
                        artist = r.artist,
                        album = r.album,
                        sampleRate = if (r.sampleRate != 0) r.sampleRate else songs[idx].sampleRate,
                        bitDepth = if (r.bitDepth != 0) r.bitDepth else songs[idx].bitDepth,
                        bitRateKbps = if (r.bitRateKbps != 0) r.bitRateKbps else songs[idx].bitRateKbps,
                        channelCount = if (r.channelCount != 0) r.channelCount else songs[idx].channelCount,
                        audioCodec = if (r.audioCodec.isNotBlank()) r.audioCodec else songs[idx].audioCodec,
                        spatialAudio = if (r.audioCodec.isNotBlank()) r.spatialAudio else songs[idx].spatialAudio,
                        durationMs = if (r.durationMs > 0L) r.durationMs else songs[idx].durationMs,
                        albumArtUri = r.albumArtUri,
                        fileFingerprint = r.fileFingerprint ?: songs[idx].fileFingerprint,
                    )
                }
            }
        }
        persistSongs()
        // m-9（评审）：通知移至写锁外，避免回调在锁内执行阻塞读路径
        notifySongsChanged()
        results.size
    }

    /** 启动时清除已不存在歌曲的失败记录，避免旧 DataStore 项无限残留。 */
    private suspend fun cleanupOrphanEmotionFailures(existingSongIds: Set<Int>) {
        val failures = emotionFailureRepository ?: return
        val orphanIds = failures.currentFailures().keys.filterNot { it in existingSongIds }
        if (orphanIds.isNotEmpty()) failures.clearAll(orphanIds)
    }

    /** 删除、文件校验和去重共用：Room 关联与 DataStore 失败记录必须一起清理。 */
    private suspend fun cleanupMissingSongAssociations(songIds: Set<Int>) {
        if (songIds.isEmpty()) return
        val dao = melodyDao
        if (dao != null) {
            // 分批执行，避免整目录丢失时数万 ID 一次性绑定触发 SQLite 'too many SQL variables'。
            songIds.toList().chunked(900).forEach { chunk ->
                dao.deletePlayStatsForSongs(chunk)
                dao.deletePlaybackEventsForSongs(chunk)
                dao.deleteQuickSkipSongsFor(chunk)
                dao.deleteQuickSkipShortPlaysFor(chunk)
                dao.deleteSongEmotionsFor(chunk)
            }
            dao.deleteOrphanArtists()
            dao.deleteOrphanAlbums()
        }
        emotionFailureRepository?.clearAll(songIds.toList())
    }


    fun getFavoriteSongs(): List<Song> = lock.read {
        playlists.firstOrNull { it.name == "我的最爱" }
            ?.let { playlist ->
                // m8（评审 2026-09-03）：同 getSongsByPlaylistId，O(n²) → O(n)
                val songsById = songs.associateBy { it.id }
                playlist.songIds.mapNotNull(songsById::get)
            }
            ?: emptyList()
    }

    // ─────────────────────────────────────────────────────────────
    // 版本归组管理
    // ─────────────────────────────────────────────────────────────

    /**
     * 更新歌曲的 titleOverride（版本归组键覆盖）。
     *
     * - 传入目标组的 groupKey：关联到该分组（可跨歌名/歌手/专辑）。
     * - 传入 "标题#id"：移出分组，独立成组。
     * - 传入 null：清除覆盖，恢复默认分组键（歌名 + 歌手 + 专辑完全一致才同组）。
     *
     * @param songId        目标歌曲的 ID
     * @param titleOverride 新的分组键（null 表示清除覆盖）
     * @return true 表示修改成功
     */
    fun updateSongTitleOverride(songId: Int, titleOverride: String?): Boolean {
        val result = lock.write {
            val index = songs.indexOfFirst { it.id == songId }
            if (index < 0) return@write false
            songs[index] = songs[index].copy(titleOverride = titleOverride)
            persistSongs()
            AppLog.info(TAG, "updateSongTitleOverride: song=$songId")
            true
        }
        // M-7（评审）：titleOverride 决定 Song.groupKey，分组变更后必须通知 UI 刷新，
        // 否则其他变更路径（deleteSong/deduplicateSongs）都有通知，此处遗漏导致 UI 不刷新。
        if (result) notifySongsChanged()
        return result
    }
}
