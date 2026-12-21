package cn.com.dcsgo.mihx.feature.player

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope

import cn.com.dcsgo.mihx.core.model.PlayMode
import cn.com.dcsgo.mihx.core.model.PlayQueue
import cn.com.dcsgo.mihx.core.model.Playlist
import cn.com.dcsgo.mihx.core.model.Song
import cn.com.dcsgo.mihx.core.model.SongEmotion
import cn.com.dcsgo.mihx.domain.importing.FolderImportResult
import cn.com.dcsgo.mihx.domain.model.DeleteSongResult
import cn.com.dcsgo.mihx.domain.model.DuplicateSongGroup
import cn.com.dcsgo.mihx.domain.model.FileCheckMode
import cn.com.dcsgo.mihx.domain.model.LocalFileValidationResult
import cn.com.dcsgo.mihx.domain.model.SongSortMode
import cn.com.dcsgo.mihx.domain.repository.ListeningFootprint
import cn.com.dcsgo.mihx.domain.repository.ListeningFootprintRepository
import cn.com.dcsgo.mihx.domain.repository.MediaStorageStatsRepository
import cn.com.dcsgo.mihx.domain.repository.PlaybackStatsSnapshot
import cn.com.dcsgo.mihx.domain.repository.SongEmotionRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import java.time.LocalDateTime
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged

import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.sync.withLock

/**
 * Main ViewModel for the music player screen.
 *
 * This class exposes the player API used by Compose and delegates behavior to
 * independently testable player components.
 *
 * UI code should call this public API instead of holding Repository or Media3
 * controller instances directly.
 */
@HiltViewModel
class PlayerViewModel @Inject constructor(
    private val runtimeOwner: PlayerRuntimeOwner,
    private val mediaStorageStatsRepository: MediaStorageStatsRepository,
    private val songEmotionRepository: SongEmotionRepository,
    private val listeningFootprintRepository: ListeningFootprintRepository,
) : ViewModel() {

    private val runtime = runtimeOwner.acquireForViewModel()

    private val playStatsRepository = runtime.playStatsRepository
    val uiState: StateFlow<PlayerUiState> = runtime.uiState

    /** 播放位置（毫秒）窄流：播放中每 ~500ms 更新，仅供进度条/歌词等局部订阅，避免整壳重组。 */
    val positionMs: StateFlow<Long> = runtime.positionMs

    /**
     * 当前歌曲的情绪数据（播放页进度条上方的只读词条）。
     *
     * 使用轻量全量流而不是 [SongEmotionRepository.get]：单条查询会带回 embedding，
     * 而播放页只需要 curve / userTags。只在页面订阅时收集，离开 5s 后自动停止。
     */
    val currentEmotion: StateFlow<SongEmotion?> = combine(
        uiState,
        songEmotionRepository.observeAll(),
    ) { state, emotions ->
        state.currentSong?.id?.let { emotions[it] }
    }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)


    /** 定时关闭剩余毫秒窄流：倒计时每秒更新，仅供定时关闭 Chip 局部订阅，避免整壳重组（M-6）。 */
    val sleepTimerRemainingMs: StateFlow<Long> = runtime.sleepTimerRemainingMs

    /** 本地歌曲文件校验结果（未确认前保留，供结果页重复进入）。 */
    val validationResult: StateFlow<LocalFileValidationResult?> = runtime.validationResult

    /** 本地歌曲文件校验是否正在后台运行。 */
    val isValidating: StateFlow<Boolean> = runtime.isValidating

    /** 校验失败信息（R-50）：页面据此展示错误并允许重试。 */
    val validationError: StateFlow<String?> = runtime.validationError

    /** 本次校验的开始时间（R-50）：用于判断屏幕上的结果是本次的还是旧的。 */
    val validationStartedAt: StateFlow<LocalDateTime?> = runtime.validationStartedAt

    /** 校验结果产生时间（R-50）：旧结果必须带时间戳。 */
    val validationResultAt: StateFlow<LocalDateTime?> = runtime.validationResultAt

    /** 重复扫描失败信息（R-50）。 */
    val duplicateScanError: StateFlow<String?> = runtime.duplicateScanError

    /** 重复扫描开始时间（R-50）。 */
    val duplicateScanStartedAt: StateFlow<LocalDateTime?> = runtime.duplicateScanStartedAt

    /** 重复扫描结果产生时间（R-50）。 */
    val duplicateScanResultAt: StateFlow<LocalDateTime?> = runtime.duplicateScanResultAt

    /** Current playback queue. */
    val playQueue: PlayQueue get() = runtime.playQueue

    /** Current song. */
    val currentSong: Song? get() = runtime.currentSong

    /** Current play mode. */
    val currentPlayMode: PlayMode get() = runtime.currentPlayMode

    /**
     * 秒切歌曲列表（M-5）：启动/增删/曲库变更时后台刷新，UI collectAsState 消费；
     * 旧 getQuickSkipSongs() 在组合期同步查库，已移除。
     */
    val quickSkipSongs: StateFlow<List<Song>> = runtime.quickSkipSongs

    /** Adds a song to the quick-skip list. */
    fun addToQuickSkipSongs(songId: Int) {
        runtime.addToQuickSkipSongs(songId)
    }

    /** Removes a song from the quick-skip list. */
    fun removeFromQuickSkipSongs(songId: Int) {
        runtime.removeFromQuickSkipSongs(songId)
    }

    /** Returns whether a song is in the quick-skip list. */
    fun isInQuickSkipSongs(songId: Int): Boolean = runtime.isInQuickSkipSongs(songId)

    /** Synchronizes quick-skip songs to their playlist using replacement mode. */
    fun syncQuickSkipSongsToPlaylist() {
        runtime.syncQuickSkipSongsToPlaylist()
    }

    /** Switches to another version of the same song. */
    fun switchToVersion(targetSong: Song) {
        runtime.switchToVersion(targetSong)
    }

    /** Groups songs by title/version key without touching repository state. */
    fun getGroupedSongs(songs: List<Song>): List<List<Song>> = runtime.getGroupedSongs(songs)

    /** Finds same-name songs from a supplied immutable list. */
    fun getSongsWithSameName(song: Song, songs: List<Song>): List<Song> {
        return runtime.getSongsWithSameName(song, songs)
    }

    /** Replaces the playback queue and starts playback at [startIndex]. */
    fun setPlayQueue(songs: List<Song>, startIndex: Int = 0, mode: PlayMode? = null) {
        runtime.setPlayQueue(songs, startIndex, mode)
    }

    /** Adds a song to the end of the queue, ignoring duplicates. */
    fun addToPlayQueue(song: Song): Boolean = runtime.addToPlayQueue(song)

    /** Inserts a song immediately after the current song and temporarily switches to sequential playback. */
    fun addSongToNextPlay(song: Song) {
        runtime.addSongToNextPlay(song)
    }

    /** Inserts songs immediately after the current song, moving existing items and ignoring duplicates in the input. */
    fun addSongsToNextPlay(songs: List<Song>): Int = runtime.addSongsToNextPlay(songs)

    /** Adds songs to the queue tail and returns the number actually added. */
    fun addToPlayQueue(songs: List<Song>): Int = runtime.addToPlayQueue(songs)

    /** Removes a song from the queue and advances playback if it was current. */
    fun removeFromPlayQueue(songId: Int) {
        runtime.removeFromPlayQueue(songId)
    }

    /** Removes a queue item at the supplied queue index. */
    fun removeFromPlayQueueAt(index: Int) {
        runtime.removeFromPlayQueueAt(index)
    }

    /** Clears the playback queue. */
    fun clearPlayQueue() {
        runtime.clearPlayQueue()
    }

    /** Cycles through the available play modes. */
    fun togglePlayMode() {
        runtime.togglePlayMode()
    }

    /** Sets a specific play mode. */
    fun setPlayMode(mode: PlayMode) {
        runtime.setPlayMode(mode)
    }

    /** Plays the song at a queue index. */
    fun playQueueItem(index: Int): Boolean = runtime.playQueueItem(index)

    /** Plays a song, preferring the current queue when the song is already queued. */
    fun playSong(song: Song) {
        runtime.playSong(song)
    }

    /** Plays a song from a supplied context list by replacing the active queue. */
    fun playSongFromContext(song: Song, contextSongs: List<Song>) {
        runtime.playSongFromContext(song, contextSongs)
    }

    /** Toggles playback. */
    fun togglePlayPause() {
        runtime.togglePlayPause()
    }

    /** Moves to the previous item. */
    fun playPrevious() {
        runtime.playPrevious()
    }

    /** Moves to the next item. */
    fun playNext() {
        runtime.playNext()
    }

    /** Marks the start of a seek gesture. */
    fun startSeeking() {
        runtime.startSeeking()
    }

    /** Ends a seek gesture and jumps to the requested position. */
    fun endSeeking(positionMs: Long) {
        runtime.endSeeking(positionMs)
    }

    /** Seeks to the requested playback position. */
    fun seekTo(positionMs: Long) {
        runtime.seekTo(positionMs)
    }

    /** Clears the current error message after it is shown. */
    fun clearError() {
        runtime.clearError()
    }

    /** 在后台校验本地歌曲文件有效性并清理失效数据（mode 决定元数据刷新范围）。 */
    fun validateLocalFiles(mode: FileCheckMode = FileCheckMode.QUICK) {
        runtime.validateLocalFiles(mode)
    }

    /**
     * 统计本地歌曲的文件大小。
     *
     * 优先使用库内已持久化的 size，缺失项再按 SAF URI 实时补测；
     * 音质分档与占比由 `LocalMusicStorageStats.from` 统一计算。
     */
    suspend fun measureLocalSongFileSizes(songs: List<Song>): Map<Int, Long> =
        mediaStorageStatsRepository.measureFileSizes(songs)

    // ── 重复文件去重 ──
    /** 重复歌曲分组（真实路径相同）。 */
    val duplicateGroups: StateFlow<List<DuplicateSongGroup>> = runtime.duplicateGroups

    /** 是否正在扫描重复。 */
    val isScanningDuplicates: StateFlow<Boolean> = runtime.isScanningDuplicates

    /** 是否已执行过重复扫描（无论结果空/非空，用于区分"未扫"与"扫描后无重复"）。 */
    val hasScannedDuplicates: StateFlow<Boolean> = runtime.hasScannedDuplicates

    /** 在后台扫描曲库重复（真实路径相同）。 */
    fun scanDuplicateSongs() {
        runtime.scanDuplicateSongs()
    }

    /** 清理全部重复组，保留每组 songId 最小的一条。 */
    fun deduplicateAll() {
        runtime.deduplicateAll()
    }

    // ── 本地音乐排序 ──

    /** 排序方式（持久化，跨会话记忆）。M-5：initialValue 用占位值，真实值随流即刻到达 */
    val songSortMode: StateFlow<SongSortMode> = runtime.songSortMode
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = SongSortMode.IMPORT_ORDER,
        )

    /** 排序方向（true = 升序） */
    val songSortAscending: StateFlow<Boolean> = runtime.songSortAscending
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = true,
        )

    fun setSongSortMode(mode: SongSortMode) {
        runtime.setSongSortMode(mode)
    }

    fun setSongSortAscending(ascending: Boolean) {
        runtime.setSongSortAscending(ascending)
    }

    /** 用户确认校验结果后清除（结果页徽标消失）。 */
    fun acknowledgeValidationResult() {
        runtime.acknowledgeValidationResult()
    }

    // ── 播放统计快照缓存（stale-while-revalidate）──
    // USER/统计页进入时先取缓存(切页零 DB 等待),再后台刷新。
    // 快照查询含 8 个 Room 全扫,1100+ 首歌库每次进页都跑会掉帧。
    private var cachedStatsSnapshot: PlaybackStatsSnapshot? = null
    private val statsSnapshotMutex = kotlinx.coroutines.sync.Mutex()

    /**
     * 加载播放统计快照（周/月 Top、总时长等），供 USER / 播放统计 / 歌曲榜单路由展示。
     *
     * 有缓存时立即返回旧值（调用方可继续调用 [refreshPlaybackStatsSnapshot] 后台刷新），
     * 无缓存时才真正等 DB。
     */
    suspend fun loadPlaybackStatsSnapshot(): PlaybackStatsSnapshot =
        cachedStatsSnapshot ?: refreshPlaybackStatsSnapshot()

    /** 当前缓存的统计快照（可能为 null）。供 UI 先渲染缓存、再调用一次 refresh 刷新，避免重复查询。 */
    fun peekCachedStatsSnapshot(): PlaybackStatsSnapshot? = cachedStatsSnapshot

    /** 强制从 DB 重取快照并更新缓存（USER 页 onRefresh / 手动下拉时用） */
    suspend fun refreshPlaybackStatsSnapshot(): PlaybackStatsSnapshot =
        statsSnapshotMutex.withLock {
            playStatsRepository.playbackStatsSnapshot().also { cachedStatsSnapshot = it }
        }

    /**
     * 加载听歌足迹（周 / 月 / 年）快照。
     *
     * 内部会先做「首次回填 + 到期年度结算补齐」，再返回展示数据；
     * 周 / 月类目限定在本年，[java.time.LocalDate.now] 取当前年。
     */
    suspend fun loadListeningFootprint(): ListeningFootprint =
        listeningFootprintRepository.loadFootprint(java.time.LocalDate.now().year)

    /** 仅触发听歌足迹的「到期结算补齐」（供打开播放统计页时调用，不返回数据）。 */
    suspend fun ensureFootprintSettled() {
        listeningFootprintRepository.ensureUpToDate()
    }

    /**
     * 加载按播放次数降序排序的歌曲计数列表（songId, count）。
     * @param useRawCounts true 取原始播放次数，false 取有效播放次数。
     */
    suspend fun loadRankedCounts(useRawCounts: Boolean): List<Pair<Int, Int>> =
        playStatsRepository.getRankedCounts(useRawCounts = useRawCounts, descending = true)

    /**
     * Imports a folder from an SAF tree URI and reports progress to UI.
     *
     * @param treeUri tree URI returned by OpenDocumentTree
     * @param onResult callback with the number of newly added songs
     */
    fun importFolder(treeUri: Uri, onResult: (Int) -> Unit) {
        runtime.importFolder(treeUri, onResult)
    }

    /** 向应用壳提供可区分的导入结果；旧 PlayerRuntime 数量入口保持不变。 */
    fun importFolderDetailed(treeUri: Uri, onResult: (FolderImportResult) -> Unit) {
        runtime.importFolderDetailed(treeUri, onResult)
    }

    /** Returns songs from a playlist using the current UI snapshot. */
    fun getSongsByPlaylist(playlist: Playlist): List<Song> = runtime.getSongsByPlaylist(playlist)

    /** Creates a playlist. */
    fun createPlaylist(name: String): Playlist? = runtime.createPlaylist(name)

    /** Deletes a playlist. */
    fun deletePlaylist(playlistId: Int) {
        runtime.deletePlaylist(playlistId)
    }

    /** Renames a playlist. */
    fun renamePlaylist(playlistId: Int, newName: String): Boolean {
        return runtime.renamePlaylist(playlistId, newName)
    }

    /** Adds a song to a playlist. */
    fun addSongToPlaylist(playlistId: Int, songId: Int): Boolean {
        return runtime.addSongToPlaylist(playlistId, songId)
    }

    /** 批量加入歌单（单次持锁/持久化），返回实际新增数量。 */
    fun addSongsToPlaylist(playlistId: Int, songIds: List<Int>): Int {
        return runtime.addSongsToPlaylist(playlistId, songIds)
    }

    /** Removes a song from a playlist. */
    fun removeSongFromPlaylist(playlistId: Int, songId: Int) {
        runtime.removeSongFromPlaylist(playlistId, songId)
    }

    /** Reorders songs within a playlist and persists the order. */
    fun reorderPlaylist(playlistId: Int, orderedSongIds: List<Int>) {
        runtime.reorderPlaylist(playlistId, orderedSongIds)
    }

    /** Returns whether a song is in a playlist. */
    fun isSongInPlaylist(playlistId: Int, songId: Int): Boolean {
        return runtime.isSongInPlaylist(playlistId, songId)
    }

    /** Deletes a song and removes it from UI state after the physical file is deleted. */
    suspend fun deleteSong(songId: Int): DeleteSongResult = runtime.deleteSong(songId)

    /** Detaches a song from its current version group by assigning a unique title override. */
    fun detachSongFromGroup(song: Song): Boolean = runtime.detachSongFromGroup(song)

    /** Reassigns a song to another song's version group. */
    fun reassignSongToGroup(song: Song, targetSong: Song): Boolean {
        return runtime.reassignSongToGroup(song, targetSong)
    }

    /** Clears a song title override and restores its natural group key. */
    fun resetSongGroupKey(song: Song): Boolean = runtime.resetSongGroupKey(song)

    /**
     * Builds a random queue and starts playback immediately.
     * M-5（评审 2026-10-15）：改异步 + 回调 —— 原同步返回 Boolean 需要在主线程
     * runBlocking 查播放计数。回调在主线程执行，可直接 toast。
     *
     * @param onResult started=是否已生成随机队列并开始播放；moodSlotName=命中的情境时段名（归因）
     */
    fun playRandomQueue(onResult: (started: Boolean, moodSlotName: String?) -> Unit = { _, _ -> }) {
        runtime.playRandomQueue(onResult)
    }

    /**
     * 关联播放：清空播放队列，仅保留当前歌曲，再追加其关联专辑歌曲与关联歌手的所有歌曲（去重随机）。
     * @return 实际追加的关联歌曲数量
     */
    fun playRelatedSongs(currentSong: Song): Int {
        return runtime.playRelatedSongs(currentSong)
    }

    /**
     * Starts infinite random playback.
     * M-5：同 [playRandomQueue]，异步 + 回调。
     */
    fun startInfinitePlay(onResult: (started: Boolean, moodSlotName: String?) -> Unit = { _, _ -> }) {
        runtime.startInfinitePlay(onResult)
    }

    /** Stops infinite playback mode. */
    fun stopInfinitePlay() {
        runtime.stopInfinitePlay()
    }

    /** 开始定时关闭。 */
    fun startSleepTimer(durationMinutes: Int, playLastSong: Boolean) {
        runtime.startSleepTimer(durationMinutes, playLastSong)
    }

    /** 取消定时关闭。 */
    fun cancelSleepTimer() {
        runtime.cancelSleepTimer()
    }

    /** Enables or disables global uniform random playback. */
    fun setGlobalUniformRandomEnabled(enabled: Boolean) {
        runtime.setGlobalUniformRandomEnabled(enabled)
    }

    fun setDailyListeningGoalMinutes(minutes: Int) {
        runtime.setDailyListeningGoalMinutes(minutes)
    }

    fun initializeBluetoothPlayback() {
        runtime.initializeBluetoothPlayback()
    }

    fun releaseBluetoothPlayback() {
        runtime.releaseBluetoothPlayback()
    }

    fun setPlaybackNotificationEnabled(enabled: Boolean) {
        runtime.setPlaybackNotificationEnabled(enabled)
    }

    override fun onCleared() {
        // 仅释放当前界面的租约；Service 存活时播放期任务继续运行。
        runtimeOwner.onViewModelCleared(runtime)
        super.onCleared()
    }
}
