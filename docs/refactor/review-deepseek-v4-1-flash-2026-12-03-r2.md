# 全项目代码审查报告 · 复核（deepseek-v4.1-flash）

| 项目 | 内容 |
|---|---|
| 审查日期 | 2026-12-03（复核轮） |
| 审查工具 | Open Code Review v1.14.7（delegation 模式，宿主模型 deepseek-v4.1-flash-1017） |
| 仓库 | melody-in-heart-x（main） |
| 审查范围 | 全项目代码，排除 `openwiki/` |
| 审查方式 | range 快照（根 commit → HEAD，覆盖全部跟踪文件）+ 6 大模块并行逐文件静态复核 |
| 说明 | 本轮为首轮整改后的**重新审查**，反映当前代码真实问题 |

## 一、结论摘要

共发现 **66** 个问题：**critical 0 · high 2 · medium 15 · low 49**。

按类别：bug 39、performance 16、maintainability 4、documentation 2、test 2、security 2、style 1。

**整体评价**：无 critical。2 条 high 需重点关注——
1. `data` 层封面落盘的并发等待超时后仍标记 `ownsHash=true`，可能并发写坏同一封面/中断导入；
2. `app/build.gradle.kts` 的 release 签名 fail-fast 在 **Gradle 配置阶段**抛异常：干净克隆/CI 若没有 keystore.properties，连 `test`/`assembleDebug` 都无法完成配置（这是首轮“签名 fail-fast(Q1=A)”改造带来的副作用，需调整为“仅 release 相关任务才失败”）。
medium 集中的主题：播放统计/设置整页高频重组、导入/落盘异常一致性、蓝牙 receiver 重复注册、批量加歌单逐首刷新等。

### 按模块统计

| 模块 | 高危 | 中危 | 低危 | 小计 |
|---|---|---|---|---|
| data 数据层 | 1 | 4 | 7 | 12 |
| domain + core/model + tools | 0 | 0 | 9 | 9 |
| player 引擎 + core/ui/common/skin | 0 | 2 | 7 | 9 |
| feature/playlist + player + home | 0 | 1 | 7 | 8 |
| feature/user + settings + lyrics | 0 | 4 | 10 | 14 |
| app + 构建 + Manifest | 1 | 4 | 9 | 14 |

## 二、高危问题（high）

### `app/build.gradle.kts:58-76` · bug

问题：release 签名缺失时在「配置阶段」直接抛异常，导致所有 Gradle 任务（含 assembleDebug、test、lint）都无法配置。证据：requireReleaseSigning 默认 true，releaseSigningConfig 在 android{} 块内用 run{} 求值，storeFile 为 null 时执行 throw GradleException（第 64-67 行）；这段代码不在任何 task 内，Gradle 配置每个构建都会执行。而 keystore.properties 已被 .gitignore 排除，新克隆/CI 无该文件。影响：干净环境下 ./gradlew test 或 assembleDebug 直接失败，项目不可构建；与注释「仅 assembleRelease 失败」的意图不符。建议：把签名校验延迟到 release 变体（例如在 buildTypes.release 的 signingConfig 赋值处按任务/变体判断，或用 providers + onlyIf/doFirst），debug/benchmark/test 在无密钥时必须能正常配置。

### `data/src/main/java/cn/com/dcsgo/mihx/data/util/AlbumArtExtractor.kt:196-275` · bug

同哈希封面写入互斥的超时分支存在逻辑错误：while 循环因 deadline 超时 break（第199行）或 InterruptedException break（第204行）时，`inFlightArtHashes.add(hash)` 并未成功，但第215行 `ownsHash = true` 是无条件执行的；随后 finally（第267-275行）会误删真正写入者的 hash 标记并 signalAll。后果：第三个线程会重新 add 成功并用同一个 `art_<hash>.jpg.tmp`（第220行）并发写入，超时线程还会在 finally 删除该 tmp，导致持有者 renameTo 失败后退化为 `tmpFile.copyTo`（第252-255行）抛 FileNotFoundException；该异常会从 getAlbumArtUri 传播到 MusicRepository.addFolder 的 async，中断整次导入；即使不抛异常也可能落盘被并发改写的 JPEG。建议：仅在循环正常退出（add 成功）时置 ownsHash=true，例如把 add 结果作为循环条件变量、break 后保持 false，或在 finally 用“本次是否 add 成功”的局部标志判断。

## 三、中危问题（medium）

### data 数据层

- **`data/src/main/java/cn/com/dcsgo/mihx/data/repository/MusicRepository.kt:130-142`** · `bug`

  启动恢复失败仍被标记为已加载：loadPersistedSongs 在 try/catch 中执行 legacyJsonMigration.migrateIfNeeded() 与 restoreFromRoom()，catch(Exception) 只记录日志，随后（第141行）无条件 `libraryLoaded = true`。若 Room 恢复因 SQLiteFull/SQLiteCorrupt/磁盘 IO 抛异常，本次进程内所有后续 loadSongs 都会走短路分支返回空曲库（第153-158行），播放队列/进度恢复拿到 0 首，且不会重试，只能重启进程。建议：恢复失败时不要置位 libraryLoaded（或记录失败态并允许下次重试），并把异常上抛给启动流程以便提示/降级。

- **`data/src/main/java/cn/com/dcsgo/mihx/data/repository/MusicRepository.kt:512-592`** · `bug`

  导入时单个文件处理异常会中断整批且不做回滚/落盘：addFolder 用 audioFiles.map{ async(IO){...} }.awaitAll() 并发处理，任一 async 抛异常（如 AlbumArtExtractor.getAlbumArtUri 抛出、onProgress 回调抛异常、内存不足）都会让 awaitAll 抛出，直接跳过第591-592行 persistSongs()/persistPlaylists()。此时已加入内存 songs/playlist 的条目不会写库，但第486行 createPlaylistInternal 已把空歌单异步落盘，造成内存与 DB 不一致（重启后已处理文件丢失、歌单为空），异常还会冒泡到 UI 调用方。建议：对每个文件的处理加 try/catch 记录并继续，或用 supervisorScope/supervisorScope+逐个结果聚合，确保无论个别文件失败都能走到最终持久化与通知。

- **`data/src/main/java/cn/com/dcsgo/mihx/data/repository/MusicRepository.kt:750-791`** · `bug`

  删歌先���除物理文件、再异步落盘，失败时不可回滚：deleteSong 在 Dispatchers.IO 里先调用 SongFileOps.deleteBackingFile 真实删除用户文件（第755行，不可逆），随后在写锁内只调用 persistSongs()/persistPlaylists()（第773-774行）把快照排入 persistScope 队列，并不等待落盘；而 cleanupMissingSongAssociations 是立即 await 执行的（第787行）。若此刻进程被杀或持久化协程抛异常（仅被 persistExceptionHandler 记录），DB 仍保留该歌曲、其播放统计/情绪却被删除，且物理文件已不存在——用户会看到“删了但数据库还在/统计丢失”，下次文件校验才自愈。建议：至少对删除操作的关键落盘做可等待/可重试保障（或在删除文件前先成功持久化移除），并考虑为 persistScope 提供生命周期结束时的 flush。

- **`data/src/main/java/cn/com/dcsgo/mihx/data/repository/SongEmotionsRepository.kt:187-211`** · `bug`

  saveCorrection 与 upsert 的“各自原子”并未放进事务，仍存在丢失用户校准的竞态：saveCorrection 先 `updateSongEmotionCorrection`（UPDATE ... WHERE songId）返回 0，再调用 `insertUserOnlyCorrectionIfAbsent`（INSERT OR IGNORE）；upsert（第132-175行）先 insertSongEmotionIfAbsent 再 UPDATE，两个 DAO 方法各是独立隐式事务。窗口场景：保存校准时 UPDATE 因行不存在返回 0 → 此刻后台分析 upsert 插入模型行（userTags 为 null）→ saveCorrection 的 INSERT OR IGNORE 因行已存在被忽略 → 用户词条静默丢失。注释声称已消除 TOCTOU，但实际未包裹事务。建议：将 saveCorrection 的 UPDATE+INSERT、upsert 的 INSERT+UPDATE 分别放进 `database.withTransaction`（或 @Transaction DAO 方法），或合并为单条 UPSERT SQL。

### player 引擎 + core/ui/common/skin

- **`player/src/main/java/cn/com/dcsgo/mihx/player/BluetoothStateManager.kt:147-168`** · `bug`

  initialize() 缺少幂等（已初始化）守卫。第168行 context.registerReceiver(bluetoothReceiver, filter, ...) 在 receiver 已注册时会抛 IllegalArgumentException: Receiver already registered，而此处未 try/catch，直接崩溃。证据：同模块 BluetoothAudioQualityManager.startMonitoring() 有 `if (isMonitoring) return` 守卫，本类没有；调用链 PlayerRuntime 启动路径（bluetoothPlaybackMonitoringEnabled=true 时 startup 调 bluetoothGraph.initialize()，PlayerRuntime.kt:629）与设置页 initializeBluetoothPlayback()（PlayerRuntime.kt:1052）都会走到 BluetoothPlaybackCoordinator.initialize()→本方法，若启动已初始化、用户再到设置重复开启且未先 release，第二次即 registerReceiver 抛异常。影响：开启蓝牙监控场景下可复现崩溃，且崩溃点在 coordinator.initialize 前置，会导致其后的 audioQualityManager.startMonitoring() 不执行。建议：增加 @Volatile isInitialized 标志，进入时判空 return，registerReceiver/unregisterReceiver 成对幂等，release() 置回 false。

- **`player/src/main/java/cn/com/dcsgo/mihx/player/PlaybackController.kt:478-490`** · `bug`

  playSingle 通过 runWhenConnected 的返回值判定是否成功，但 runWhenConnected（第305-347行）在快路径捕获 action 异常后仅记录日志、仍返回 true。若 setMediaItem/prepare/play 抛异常（MediaController 状态异常等），playSingle 仍返回 true；上游 PlaybackSessionCoordinator.startSinglePlayback 据此继续 durationTracker.startPlayback(...)（PlaybackSessionCoordinator.kt:123-126）启动计时并增量原始播放次数。影响：动作实际失败时仍被计为已播放，产生错误的播放时长/次数统计，并可能在 UI 显示'正在播放'而实际无声。建议：让 runWhenConnected 快路径区分'已执行成功'与'执行抛异常'（异常返回 false），或 playSingle 内部对 action 结果单独回传，避免把'入队等待'与'已成功执行'混用同一个 true。

### feature/playlist + player + home

- **`feature/home/src/main/java/cn/com/dcsgo/mihx/feature/home/HomeScreen.kt:115-117`** · `performance`

  定时关闭倒计时以普通 Long 参数逐层透传（HomeRouteState.sleepTimerRemainingMs / HomeScreen 的 sleepTimerRemainingMs: Long），而播放位置已改为 StateFlow<Long> 交给进度条叶子订阅。倒计时每秒只写窄流，调用方 NowPlayingSurface.kt:57/88 只能在顶层 collectAsStateWithLifecycle 并把它作为 remember 键重建 HomeRouteState，于是定时关闭激活期间每秒重建整个 HomeRouteState 并使整棵 Home 子树重组，违背 M-6『仅由定时关闭 Chip 局部订阅、避免整壳重组』的初衷。建议把 sleepTimerRemainingMs 也改成 StateFlow<Long> 传入，在 SleepTimerChip 叶子内 collectAsStateWithLifecycle。

### feature/user + settings + lyrics

- **`feature/user/src/main/java/cn/com/dcsgo/mihx/feature/user/MoodSlotEditDialog.kt:178-220`** · `bug`

  问题：编辑时段时只展示 availableTags.take(12) 个词条（包含区 178 行、排除区 194 行），而调用方 AppNavHost.kt:606 传入的是全部词条（EmotionGroup 约 40 个，按歌曲数排序）。证据：第 178 行 availableTags.take(12).forEach；第 194 行 excludedCandidates = availableTags.take(12).filterNot { it in tags }。影响：排名 13 以后的情绪词条既不能被勾选，也不能被排除；编辑一个已含第 13+ 名词条的旧时段时，该词条仍留在 tags 状态里参与池子统计与保存，但界面上看不到也无法取消，用户会以为配置生效/未生效与显示不一致。建议：去掉 take(12) 或提供“展开更多”，并保证已选中但不在前 12 的词条始终回显。

- **`feature/user/src/main/java/cn/com/dcsgo/mihx/feature/user/VersionComparisonRoute.kt:16-17`** · `performance`

  问题：版本对比页把播放位置作为普通 Long 放进 route state，调用方在 AppNavHost.kt:790 用 collectAsStateWithLifecycle() 读取 positionMs，播放器每 200ms 更新一次就会重建 VersionComparisonRouteState 并重组整个对比页。证据：本文件 16-17 行 currentPositionMs: Long；VersionComparisonScreen.kt:190-193 只在底部操作条使用它；项目在歌词页已专门改成窄流（LyricsRoute.kt:18-25 注释 M-11）。影响：对比表、LazyRow、多个 AsyncImage 每秒约 5 次无效重组，长版本组可能掉帧。建议：参照 LyricsRouteState 把 currentPositionMs 改为 StateFlow<Long>，只让 ComparisonActionBar 叶子节点 collectAsStateWithLifecycle()，把重组范围收缩到底部进度条。

- **`feature/user/src/main/java/cn/com/dcsgo/mihx/feature/user/VersionManagementScreen.kt:345-353`** · `bug`

  问题：点击“定位到正在播放”FAB 后把 locateGroupKey 设为当前组，且此后再没有清除逻辑；VersionGroupRow 里 isExpanded = forceExpanded || userExpanded（VersionManagementComponents.kt:161-162），因此该分组被永久强制展开。证据：第 152 行 locateGroupKey 状态、346 行 forceExpanded 计算、250-251 行只赋值不清空；标题行点击只切换 userExpanded（组件 187 行），无法覆盖 forceExpanded。影响：用户定位后想手动折叠该分组，点击标题毫无反应；只能再定位另一组或退出页面，交互像卡死。建议：定位后只做一次展开（如滚动完成/一次重组后清空 locateGroupKey），或让用户点击标题时优先清除 force 状态。

- **`feature/user/src/main/java/cn/com/dcsgo/mihx/feature/user/VersionReferenceStrip.kt:109-114`** · `bug`

  问题：版本横滑条里“推荐”角标和“已选”角标都使用 Modifier.align(Alignment.TopStart)，落在同一个位置。证据：VersionComparisonScreen.kt:107 把 referenceIndex 初始化为 comparison.recommendedIndex，所以进入页面默认就是“推荐==已选”的那一列，两个角标必然重叠；推荐角标先画、已选角标后画，最终只能看到“已选”。影响：默认状态下用户看不到“推荐”信息，版本对比页首屏信息缺失。建议：二选一显示（已选优先只显示“已选”，或在推荐且未选中时才显示“推荐”），或把两个角标放到不同角落（如推荐在 TopStart、已选在 BottomStart）。

### app + 构建 + Manifest

- **`app/src/main/java/cn/com/dcsgo/mihx/app/AppNavHost.kt:290-293`** · `performance`

  问题：歌单详情在 composable 体内直接调用 observeResume(playlistId) 构造 Flow，未包 remember。证据：val resume by playlistResumeViewModel.observeResume(playlistId ?: -1).collectAsStateWithLifecycle(...)；每次重组都会产生新的 Flow 实例，collectAsStateWithLifecycle 以 Flow 为 key 会取消旧收集并重新订阅。底层 PlaylistResumeDataStore.observeResume 是 DataStore.store.data.map{JSON 解析}，重新订阅会重新读盘。影响：歌单详情页每次状态变化（播放/暂停、歌单增删、返回重进）都重复读 DataStore 并重建续播状态，可能引起横幅闪烁与额外 IO。建议：val resumeFlow = remember(playlistId) { playlistResumeViewModel.observeResume(playlistId ?: -1) } 后再 collect。

- **`app/src/main/java/cn/com/dcsgo/mihx/app/AppNavHost.kt:984-993`** · `performance`

  问题：批量「加入歌单」在 UI 线程逐个调用 addSongToPlaylist，每次都会触发全量快照与状态发射。证据：songs.forEach { playerViewModel.addSongToPlaylist(playlist.id, song.id) }；PlayerPlaylistFacade.addSongToPlaylist 每次成功后 refresh()，refresh() 里 playlistManager.snapshot() 复制整份 songs/playlists 并 updateState（全树重组）。相同写法还出现在 AppNavHost.kt:385-387、423-425、AppRootPlayerSheets.kt:132-136/165-169、AppRouteActionMappers.kt:55-57。影响：失败歌曲/歌手/专辑全量加入（可能上百首）时执行 N 次 O(曲库大小) 拷贝与 N 次全局状态发射，主线程明显卡顿甚至 ANR。建议：新增批量 API（底层已有 MusicRepository.replacePlaylistSongs 单次写锁+单次落盘），一次计算并刷新，或至少合并 refresh 到最后一次。

- **`app/src/main/java/cn/com/dcsgo/mihx/app/permissions/PermissionCoordinator.kt:46-88`** · `bug`

  问题（待确认）：把捕获 launcher/回调的 RuntimePermissionRequest 存进 Activity 作用域 ViewModel，跨配置变更后 onGranted 仍持有旧组合的 folderPickerLauncher 与旧 Context。证据：pendingViewModel.pending = RuntimePermissionRequest(deniedMessage, onGranted, onDenied)（第 81-86 行），其中 onGranted 闭包在 remember 块内构造并捕获 folderPickerLauncher；旋转后新 Activity 的新 launcher 触发回调，却调用旧 launcher.launch(null)。影响：旋转期间授权后「已授权但目录选择器不弹出」；同时 ViewModel 短暂持有已 destroyed 的 Activity 引用。建议：待处理请求只存「意图枚举/权限名」，回调统一走 rememberUpdatedState 中的最新 launcher；或使用 keep-alive 的 ActivityResultRegistry 封装并在 onDestroy 清理 pending。

- **`app/src/main/java/cn/com/dcsgo/mihx/app/shell/AppShell.kt:100-126`** · `bug`

  问题：路由归属表漏掉 STORAGE_STATS 与 DUPLICATE_DETAIL，二者会落到 else 兜底 HOME（播放页）。证据：USER_CHILDREN/PLAYLIST_CHILDREN/PLAYLIST_PREFIXES 均不含 "storage-stats" 与 "duplicate-detail"（第 100-126 行），而这两个页面分别由曲库的 onShowStorageStats（AppRouteActionMappers.kt:62）和文件检查的 onOpenDetail（AppNavHost.kt:677-679）打开。影响：进入这两个子页时 owningTopLevelRoute 返回 HOME，shouldShowMiniPlayer 因「等于播放页路由」而隐藏迷你播放条，底部导航错误高亮「播放」Tab，横滑/转场序号也按播放页计算。建议：把 STORAGE_STATS 归入 PLAYLIST_CHILDREN，DUPLICATE_DETAIL 归入 USER_CHILDREN，并在 AppShellEquivalenceTest 中补上这两个路由断言。

## 四、低危问题（low）

### data 数据层（7 条）

- **`data/src/main/java/cn/com/dcsgo/mihx/data/local/migration/SharedPreferencesLegacyJsonMigration.kt:69-77`** · `bug`

  迁移成功后删除旧 SharedPreferences 发生在数据库事务内部（第29行 db.withTransaction），但 SharedPreferences 文件的删除不在事务里：若 deleteSharedPreferences 之后事务提交失败/进程被杀，DB 回滚（迁移标记未落库），而 play_stats_prefs / quick_skip_songs_prefs 已被删除，下次启动重试时这些统计数据已不存在，造成播放统计与短播计数永久丢失。建议：把旧 prefs 删除挪到 withTransaction 成功返回之后，并仅在迁移标记持久化成功后再清理。

- **`data/src/main/java/cn/com/dcsgo/mihx/data/repository/MusicRepository.kt:443-452`** · `bug`

  导入时无条件请求 WRITE 持久化权限（待确认）：addFolder 调用 takePersistableUriPermission(treeUri, READ|WRITE)，但导入只需要读取；部分 DocumentsProvider（云盘/只读目录）只授予 READ，此时该调用抛 SecurityException，代码直接 `return@withContext 0`，导入静默失败且用户无任何提示。建议：只申请 READ 权限；或分别尝试请求实际被授予的 flags（解析返回的 Intent flags 或 try/catch 后退化为仅 READ）。

- **`data/src/main/java/cn/com/dcsgo/mihx/data/repository/RoomMusicLibraryDataSource.kt:57-63`** · `bug`

  启动时歌手/专辑目录重建条件过严（待确认）：`catalogNeedsRebuild = restoredSongs.isNotEmpty() && dao.artists().isEmpty() && dao.albums().isEmpty()` 要求两张表同时为空。若历史上出现过“artists 表空但 albums 表非空”（例如某次 syncLibraryCatalog 部分失败、或旧迁移只建了 albums），冷启动不会重建目录，导致歌手 Tab/歌曲 artistIds 长期为空，直到下一次任意 persistSongs 触发 syncLibraryCatalog。建议改为 `dao.artists().isEmpty() || dao.albums().isEmpty()`（或校验 song_artist_cross_ref 是否与曲库一致）再决定是否重建。

- **`data/src/main/java/cn/com/dcsgo/mihx/data/repository/RoomMusicLibraryDataSource.kt:83-94`** · `performance`

  每次曲库变更都做全表重写 + 目录全量重建：persistSongs 调用 dao.replaceSongs（DELETE 全表 songs/overrides 再整批 upsert，MelodyDao 384-393）随后调用 syncLibraryCatalog（清空并重建全部 song_artist_cross_ref、全量读 artists()/albums()、还会 `songs()` SELECT * 做 albumId 回填，MelodyDao 413-460）。该路径在每次删歌、改标题覆盖、封面刷新、元数据刷新时都会触发；上万首曲库下相当于每次小改动都重写整库并重建目录，带来明显 IO/CPU 与存储写放大。建议：增量持久化（只 upsert 变化行、按需增删关联），或至少把 replaceSongs 与 syncLibraryCatalog 合并进同一个事务并减少 SELECT *。

- **`data/src/main/java/cn/com/dcsgo/mihx/data/repository/SongEmotionsRepository.kt:109-118`** · `performance`

  observeAll 在 Flow 收集线程上解析整表曲线（待确认）：`melodyDao.observeAllSongEmotions().map { rows -> rows.associate { it.liteToDomain() } }` 中的 liteToDomain 会调用 `curveJson.cachedCurve`（JSONArray 解析）和 parseTags，map 下游默认在收集者上下文执行。若 UI 用 `stateIn(viewModelScope)` 在 Main 收集，首次发射会把整库 curveJson 在主线程解析（1000 首时可能数十~数百 ms 的卡顿）。建议在 map 前加 `.flowOn(Dispatchers.Default)` 或 `.map{}.flowOn(Dispatchers.IO)`，保证解析在后台线程。

- **`data/src/main/java/cn/com/dcsgo/mihx/data/util/AudioMetadataExtractor.kt:146-175`** · `performance`

  内嵌封面先整体物化再判断大小（待确认）：extractMetadataWithEmbeddedArt 第174行直接取 `retriever.embeddedPicture`，第175行才用 `MAX_ART_BYTES` 过滤；readEmbeddedArtBytes 同样是先取 `retriever.embeddedPicture`（第146-151行）再比较。对损坏或恶意构造的音频（超大 APIC/图片块），字节数组在检查前就已分配，导入大文件夹时可能触发 OOM。MediaMetadataRetriever 无分片读取 API，但可在导入流程中先按文件大小/轨道信息预筛，或将封面提取放入可捕获 OutOfMemoryError 的受控路径并降级为无封面。

- **`data/src/main/java/cn/com/dcsgo/mihx/data/util/LrcParser.kt:362-409`** · `bug`

  LRC 解析有两处会导致歌词缺失/整体错位：(1) 时间戳正则固定 `\d{2}:\d{2}`，对常见的单位数分钟写法 `[1:23.45]` 无法匹配，整行被静默丢弃；(2) `offsetMs` 只在解析到 `[offset:]` 之后的行时累加（第403-406行），若 offset 标签出现在部分歌词行之后，前面已解析的行不会应用偏移，而 LRC 规范中 offset 是全文生效的。建议：时间戳分钟改为 `\d{1,2}`；先扫描出 offset 再统一对全部 LyricLine 应用，或在最后统一 `sortedLines.map { it.copy(timeMs = it.timeMs + offsetMs) }`。

### domain + core/model + tools（9 条）

- **`core/model/src/main/java/cn/com/dcsgo/mihx/core/model/LibraryCatalog.kt:12-29`** · `bug`

  问题：deriveArtists 直接遍历 song.parsedArtists 累加到 byArtist，而 Song.parsedArtists 只做 split('/')+trim+filter，未去重。证据：Song.parsedArtists 定义（Song.kt:90）不去重；当元数据歌手字段出现重复名（如 "A / A"）时，同一首歌会被 add 到同一歌手的 list 两次。影响：该歌手的 songCount 会虚高（显示"N 首"多于实际），派生数据与 Room 持久化路径（artists 表+cross_ref）不一致。建议：在 forEach 内对 song.parsedArtists 先 distinct()，或在 Song.parsedArtists 上去重。

- **`core/model/src/main/java/cn/com/dcsgo/mihx/core/model/PlayQueue.kt:282-306`** · `bug`

  问题：currentPlayOrderIds() 与类头注释「playOrderIds 为空时按 playMode 从 songs 派生」（PlayQueue.kt:53）不一致。证据：当 playOrderIds 为空时，normalized 为空、missing 会遍历 sourceSongs 把全部 id 按原序补入，故返回的是原始 songs 顺序；末尾 `ifEmpty{ buildPlayOrderIds(...) }` 只在 sourceSongs 也为空时才触发，实际永不走 playMode 派生分支。影响：对反向/随机模式且未填充 playOrderIds 的队列（手动构造、或 playOrderIds 丢失后），播放顺序会退化为顺序而非 REVERSE/SHUFFLE；正常 setQueue/setPlayMode 路径会填充 playOrderIds 掩盖了该缺陷。建议：playOrderIds 为空时显式返回 buildPlayOrderIds(sourceSongs, currentIndex.coerceAtLeast(0), playMode)。

- **`core/model/src/main/java/cn/com/dcsgo/mihx/core/model/SongEmotion.kt:71-72`** · `performance`

  问题（待确认）：compensatedCurve 是 getter，每次访问都会 `curve.map { (v,a) -> (v+shift) to a }` 重建整条曲线列表；而 emotionMatchRatiosOf / emotionVoteRatiosOf / emotionConfidenceOf / modelTagsOf 等每个入口各自调用一次 compensatedCurve。证据：注释提到 EmotionDisplay 已做「只投票一次」优化（EmotionDisplay.kt），但时段统计（MoodPoolStats 的 ratiosBySong 构建）与探索计票在批量遍历全库时仍会每首歌重建一次 ~数十~上百窗的 Pair 列表。影响：全库（约千首）批量统计时产生大量短命对象与 GC 压力；非单曲展示热路径，影响有限。建议：批量统计路径复用一次 compensatedCurve 结果（如先物化再传 voteRatios），或对常见调用做局部缓存/避免重复访问 getter。

- **`core/model/src/main/java/cn/com/dcsgo/mihx/core/model/WordPreference.kt:46-50`** · `documentation`

  问题：likeSharePercent 的 KDoc 写着「喜欢票占比（0~100，四舍五入）」，但实现是整数除法截断。证据：`(likeVotes.toLong() * 100L / total).toInt()` 是向下取整；如 likeVotes=499、dislikeVotes=501 时真实值 49.9%，返回 49 而非 50（EmotionTagsCorrectionTest 用 400/1900=21 恰好整除区间附近，掩盖了差异）。影响：UI 显示的喜欢占比在极端票型下可能偏低 1 个百分点，与文档描述不一致，易误导使用者/后续维护者。建议：要么改注释为「向下取整/截断」，要么改用 `Math.round` 实现真正的四舍五入。

- **`docs/architecture/evidence-runtime-compile/on-device/Probe.java:82-89`** · `bug`

  问题：探针第 3 段想打印 java.*/javax.* 包数量，但实际构造了一个全新的空 HashMap 并遍历其 entrySet（循环体是 no-op），TreeSet pkgs 始终为空。证据：`for (Map.Entry<Package,?> e : new java.util.HashMap<Package,Object>().entrySet()) {}` 后直接 `pkgs.size()`，恒为 0。影响：真机探针输出的「包数量」恒为 0，与注释「android 的 Package 不含 bootclasspath 全量，故为下界」的说法不符，会让人误判安卓运行时包面，污染证据结论。建议：改用 `Package.getPackages()`（或删除此段并说明），并修正注释。

- **`domain/src/main/java/cn/com/dcsgo/mihx/domain/playback/MoodSlotResolver.kt:125-148`** · `bug`

  问题：时段配置校验 validate() 未校验 startMinutes/endMinutes 是否落在 [0,1439]（TimeSlotConfig 文档明确「当日分钟数 0–1439」）。证据：validate 只检查名称、词条、start==end 和重叠，TimeSlotConfig.covers() 把 minuteOfDay 归一化到 0..1439，但 startMinutes 不归一化；一旦保存越界值（如 1500 或 -1），crossesMidnight/覆盖判断会给出意料之外的区间或永不命中。影响：越界配置可静默保存并导致某时段永不生效或误覆盖；虽 TimePicker 通常只产生合法值，但作为域层校验应防御。建议：validate 增加 `candidate.startMinutes !in 0 until MINUTES_PER_DAY || candidate.endMinutes !in 0 until MINUTES_PER_DAY` 的 Invalid 分支。

- **`domain/src/main/java/cn/com/dcsgo/mihx/domain/playback/PlaybackQueueActionPlanner.kt:35-50`** · `bug`

  问题：replaceQueue 里 createQueue/PlayQueue.setQueue 会把越界 startIndex 归一化到 [0, lastIndex]，但返回的 PlaybackAction.PlayQueueIndex(startIndex) 用的是**未归一化**的入参。证据：QueueManager.createQueue→setQueue 内部 `startIndex.coerceIn(0, size-1)`，而第 47 行直接 `PlayQueueIndex(startIndex)`。影响：若上层传入越界索引（如过滤后索引未重映射），队列 currentIndex 与 playbackAction 不一致，上层 playQueueItem(越界) 会静默不播放（返回 null），造成点击无反应。建议：playbackAction 改用 newQueue.currentIndex（已归一化）作为 index。

- **`domain/src/main/java/cn/com/dcsgo/mihx/domain/playback/SongVersionComparer.kt:206-214`** · `bug`

  问题：diffHint() 调用 compare(songs, fileNameOf) 时只传了 fileNameOf，未传 bitRateOf/fileSizeOf，而 compare 默认把这二者当空串（视为「无数据」）。证据：compare 的 hasBitRate/hasFileSize 用 `any { bitRateOf(it).isNotBlank() }`，默认空串恒 false。影响：当两个版本的差异**仅**在比特率或文件大小（而格式/采样率等相同）时，diffHint 会错误返回「规格一致」，版本管理分组行提示与实际不符。建议：diffHint 增加 bitRateOf/fileSizeOf 参数并透传，或明确其只比对基础字段并在文档注明。

- **`domain/src/main/java/cn/com/dcsgo/mihx/domain/playback/SongVersionManager.kt:35-55`** · `bug`

  问题：switchToVersion 的 InsertNext 分支把目标版本插到 songs 的 currentIndex+1，但用 queue.withSongs(updatedSongs) 重算 playOrderIds——currentPlayOrderIds 的策略会把「不在旧 playOrderIds 里的新歌」追加到顺序末尾，而非紧随当前歌。证据：withSongs→currentPlayOrderIds（PlayQueue.kt:282）先 normalize 旧序列再补 missing，新歌落入 missing 末尾。影响：在 SHUFFLE 模式下，若调用方依赖 controller 的自然播放顺序（而非立即用 plan.index 播放），「切换到该版本」的下一首可能不是目标版本；SEQUENTIAL 因 ControllerQueuePlanner 用 songs 原序而侥幸正确。建议：InsertNext 分支显式构造 playOrderIds，使 targetSong 紧随当前歌；或确认调用方始终直接用 plan.index 播放并补充随机模式单测。

### player 引擎 + core/ui/common/skin（7 条）

- **`core/common/src/main/java/cn/com/dcsgo/mihx/core/common/ArtworkUriAccess.kt:53-57`** · `performance`

  grantedUris 是进程级静态 ConcurrentHashMap.newKeySet<String>()，只增不减（无上限、无淘汰）。每张不同封面 URI 永久驻留，大曲库（数千专辑、每次换图产生新 URI）会持续增长；且授权是运行时授予、进程重启即失效，Set 也随进程重建，无跨重启意义。影响：长期运行/频繁换封面的进程存在轻微内存增长（每项为短字符串，量级不大）。建议：为 Set 设容量上限并做 LRU/定期清理，或仅在需要时以 WeakReference 缓存。

- **`core/ui/src/main/java/cn/com/dcsgo/mihx/ui/components/SongInfoDialog.kt:153-161`** · `security`

  确认按钮把 songInfo.filePath（完整本地/SAF 路径，可能含用户名、外部存储目录结构）写入系统剪贴板（copyToClipboard，第216-219行）。Android 13+ 剪贴板会被系统剪贴板预览/以及用户粘贴到其他 App 时暴露；路径也常含个人目录信息。影响：属用户主动操作的隐私暴露面，非高危但应在隐私合规上留意。建议：若只需展示不给复制用途，可去掉复制或复制脱敏后的文件名；至少保持为用户显式点击（当前已是），并在隐私说明中注明。

- **`core/ui/src/main/java/cn/com/dcsgo/mihx/ui/lyrics/LyricsView.kt:101-108`** · `maintainability`

  LaunchedEffect(currentLineIndex) 每次当前行变化都 animateScrollToItem 强制滚动到该行，但没有任何'用户手动滚动'检测/暂停逻辑。用户点开歌词想上下翻看时，播放位置推进（200ms 一次）触发 currentLineIndex 变化后会把列表强行拉回当前行，无法自由浏览。影响：交互体验受损（用户手动浏览被打断）。建议：监听 listState.isScrollInProgress 或用户拖动后设置一段时间内暂停自动跟随，再恢复跟随。

- **`player/src/main/java/cn/com/dcsgo/mihx/player/EmotionAnalyzer.kt:77-118`** · `maintainability`

  注释与实现不一致：第77行 `return synchronized(lock) { try {` 已经把 decodeToPcm16kMono(uri)（第78行）包在锁内，整段解码+推理全程持 lock；而第115-117行注释声称'解码在锁外(纯 CPU, 无共享状态); 推理全程持锁'。实际行为是解码也在锁内（因此 WorkManager 周期扫描与手动扫描并发时是全串行，反而是安全的），但注释会误导后续维护者以为解码不持锁，可能据此引入并发解码导致内存翻倍。影响：可维护性/误导，非功能缺陷。建议：要么修正注释改为'解码与推理同一把锁串行化'，要么真的把解码移到锁外并单独处理内存预算并发（需谨慎）。

- **`player/src/main/java/cn/com/dcsgo/mihx/player/FfmpegPcmDecoder.kt:194-196`** · `bug`

  decode() 的 finally 仅 `try { decoder.release() } catch (ignored: Exception) { }`，未捕获 Throwable；同类 MediaCodec 路径（EmotionAnalyzer.kt:417-420 的 finally `codec.release(); extractor.release()`）更是完全没有 try/catch。若 release 在个别 ROM 上抛出异常（如 release 时状态机异常），会覆盖已计算好的返回值/null 并向上冒泡，被 analyze 统一记为 INFERENCE_ERROR（或使本来成功的解码被判失败）。影响：资源释放异常污染解码结果，属于低概率但真实的结果错判/潜在崩溃面。建议：两处 release 都用 runCatching 包裹并把异常记 warning，确保释放失败不影响已取得的 PCM/返回语义。

- **`player/src/main/java/cn/com/dcsgo/mihx/player/PlayDurationTracker.kt:107-113`** · `bug`

  startPlayback 用 `initialPlayedMs.coerceIn(0L, durationMs)` 初始化累计时长；coerceIn 要求 min<=max，若 durationMs 为负（如未来有调用方传入 C.TIME_UNSET=-1 或未初始化时长），会抛 IllegalArgumentException: Cannot coerce value to an empty range。当前调用点（PlaybackSessionCoordinator.startPlayback/startSinglePlayback）取的是 controller.durationMs()，其实现已 coerceAtLeast(0)，故现状安全，故标 low 待确认。影响：接口对 durationMs 无约束，一旦新增/改动的调用方传入未知时长即崩在播放起播路径。建议：改为 `initialPlayedMs.coerceIn(0L, durationMs.coerceAtLeast(0L))`，或对 durationMs<=0 视为未知并跳过累计。

- **`player/src/main/java/cn/com/dcsgo/mihx/player/PlaybackController.kt:501-522`** · `bug`

  pendingQueueMutation 是单个 @Volatile Boolean（第81-82行），onTimelineChanged 里无条件置 false（第170行），无法区分'是哪一轮队列修改命令的回执'。当连续下发两次队列修改（如 syncQueue 增量 remove/add 后紧接着又一次 syncQueue），若前一命令的回执晚到，会把后一命令刚置 true 的 pending 误清为 false，使下一轮 syncQueue 误以为本地镜像已是最新，进而在过期镜像上计算 trimCount/commonCount 并下发 removeMediaItems 索引，可能移除/追加错位（切歌起播瞬间队列错乱）。说明：当前所有 MediaController 调用经 runWhenConnected 快路径假定在主线程，且与 onTimelineChanged 同线程串行，故实际触发概率低，故标 low 待确认——但该设计对'非主线程调用 syncQueue'无保护，属脆弱点。建议：改用递增 generation/token，回执只清除对应 generation 的 pending；或对 syncQueue 入口断言主线程。

### feature/playlist + player + home（7 条）

- **`feature/player/src/main/java/cn/com/dcsgo/mihx/feature/player/PlayerControllerStateFacade.kt:46-57`** · `performance`

  onControllerPlaybackSynced 在每次 controller 快照（高频回调）判断 `remainingMediaItems() <= 5` 且非无限播放时触发 syncPlayerQueue(synced.playQueue)。指纹含 startIndex（由 currentIndex 派生），故队尾每切一首 startIndex 变化都会重建控制窗口。若 planner 是滑动窗口则属必要设计，否则会在近队尾每首歌都重建队列，可能引入卡顿/重启。建议确认 planner 语义或仅在歌曲集合真正变化时同步。（待确认）

- **`feature/player/src/main/java/cn/com/dcsgo/mihx/feature/player/PlayerRandomQueueFacade.kt:78`** · `bug`

  recentPlayedSongIds 为普通 mutableSetOf<Int>()，在 playRandomQueue 等多个挂起入口被读写，无同步保护；当前依赖调用方全部运行在 Main 线程才安全。若将来改调度或从后台线程调用会出现并发修改/数据竞争。建议加锁或改为主线程限定注释/不可变快照。（待确认）

- **`feature/player/src/main/java/cn/com/dcsgo/mihx/feature/player/PlayerRandomQueueFacade.kt:257-338`** · `bug`

  refillInfinitePlayQueue 先 `val current = state()` 取快照，随后等待 `rawPlayCounts(...)`（suspend 查库）返回前，若用户在此期间改队列/切歌，之后的 `updateState { playQueue = plan.queue ... }` 会用旧快照派生的 plan 覆盖新的用户操作，存在数据竞争/丢改。属挂起点竞态，建议在 updateState 内基于最新 state 重新取 currentIndex/校验，或对补队列加互斥。（待确认：正常交互下窗口余量足够，实际触发概率取决于时序。）

- **`feature/player/src/main/java/cn/com/dcsgo/mihx/feature/player/PlayerRuntime.kt:823-827`** · `bug`

  validateLocalFiles / scanDuplicateSongs / handleExploreSongSettled 以及 PlayerLibraryFacade.kt:52/81/95 等多处 `catch (e: Exception)` 未重抛 CancellationException，会把协程取消也一起吞掉（viewModelScope 取消时仍继续执行并落日志），破坏结构化并发。同仓 PlayerImportFacade.kt:28/84 与 PlayerPersistenceGraph.kt:62 已正确先重抛 CE，可对照。建议 catch 内 `if (e is CancellationException) throw e`（或改用 runCatching 时显式处理 CE）。

- **`feature/playlist/src/main/java/cn/com/dcsgo/mihx/feature/playlist/EmotionLibraryView.kt:110-111`** · `performance`

  `filteredSongs = filtered.map { it.song }` 在每次重组生成新 List，再传给 `selection.selectedSongs(filteredSongs)` 二次遍历；大列表多选/搜索输入时会持续产生额外分配与遍历。建议 remember(filtered) 缓存 filteredSongs（filtered 本身已 remember）。

- **`feature/playlist/src/main/java/cn/com/dcsgo/mihx/feature/playlist/LocalMusicManagementView.kt:142-148`** · `bug`

  LaunchedEffect(infoSong) 内未先 `songInfo = null` 再异步加载元数据；从歌曲 A 直接切到歌曲 B 时会用新标题短暂显示上一首的 SongInfo（旧元数据未清空）。同风格的 PlaylistScreen.kt:168 与 EmotionLibraryView.kt:368 都先清空再加载，此处及 ArtistDetailScreen.kt:104、AlbumDetailScreen.kt:119 均缺失，属一致性问题。建议加载前 `songInfo = null`。

- **`feature/playlist/src/main/java/cn/com/dcsgo/mihx/feature/playlist/PlaylistScreen.kt:499`** · `performance`

  PlaylistDetailView 内 `val displaySongs = selection.filterSongs(orderedSongs)` 在每次重组都全量遍历过滤；拖拽排序时 orderedSongIds 每帧变化都会触发重组，大歌单下即逐帧 O(n) 过滤，易造成拖拽卡顿。建议用 remember(orderedSongs, selection.searchQuery) 缓存过滤结果。

### feature/user + settings + lyrics（10 条）

- **`feature/user/src/main/java/cn/com/dcsgo/mihx/feature/user/MoodTimeSlotScreen.kt:365-371`** · `bug`

  问题：时段卡“合计可随机”用 remember(state.configs, state.tagCounts) 缓存，但真正决定数字的是 state.poolCountOf 闭包（底层读 emotionRatios/librarySize）；键里没有它，闭包或底层情绪数据变化而 configs/tagCounts 结构相等时不会重算。证据：369-371 行 remember 只以 configs、tagCounts 为键并调用 configs2Items(state)（758 行调用 poolCountOf）；MoodSlotEditDialog.kt:107-114 的 poolStats 也只以 tags/excludedTags 为键。影响：情绪分析推进或词条占比更新后，弹层/列表显示的池子大小可能是旧值，直到配置或词条计数改变。建议：把 poolCountOf 依赖的版本号/统计数据也作为 key，或让调用方提供可观察的统计快照并在其变化时刷新。

- **`feature/user/src/main/java/cn/com/dcsgo/mihx/feature/user/PlaybackStatsComponents.kt:316`** · `bug`

  问题：本周柱状图用 remember { LocalDate.now() } 固定“今天”，没有随日期变化重新计算。证据：第 316 行 today = remember { LocalDate.now() }，用于 342、350-352 行的高亮判断。影响：页面跨过午夜仍高亮昨天；若应用从后台恢复后统计刷新（snapshot 更新）但页面进程未重建，柱状图高亮会落后一天。建议：把 today 提到调用方随统计快照刷新一起更新，或使用 produceState/定时刷新（与 AppNavHost 的分钟级刷新一致）。

- **`feature/user/src/main/java/cn/com/dcsgo/mihx/feature/user/PlaybackStatsScreen.kt:338-366`** · `bug`

  问题：TOP 榜预览与完整榜单都用“song.id == currentSong?.id”判断是否正在播放，没有考虑播放器是否处于暂停。证据：本文件 347-365 行 TopPreview 内 isPlaying = song.id == currentSong?.id；SongTopListScreen.kt:158 同样只比较 currentSong.id；而 TopListRow（PlaybackStatsComponents.kt:260-267）会据此显示“正在播放”图标并加粗。影响：暂停后当前歌曲仍在榜单上高亮并显示“正在播放”，信息错误。建议：把 isPlaying 纳入 PlaybackStatsRouteState/SongTopListRouteState，判定改为 isPlaying && song.id == currentSong?.id。

- **`feature/user/src/main/java/cn/com/dcsgo/mihx/feature/user/UserScreen.kt:88-139`** · `bug`

  问题：sectionOrder 未做空列表回退和去重，直接 forEach 生成固定 key 的 LazyColumn item。证据：本文件 90 行 sectionOrder.forEach、92/99/107/116/127/135 行 item(key=...)。调用链 AppNavHost.kt:472 直接传 shell.myPageSectionOrder，而 SkinShellResolver.kt:104 在缺少 me.sections 时返回 emptyList（注释却说空表示回落），SkinParser 也未拒绝重复 part。影响：缺少 sections 的皮肤会让“我的”页整页空白；重复 part 会触发 Compose “Key was already used” 崩溃（当前内置皮肤均有合法 sections，故待确认/暂未触发）。建议：UserScreen 或 UserRoute 统一归一化 sectionOrder.ifEmpty { UserSections.DEFAULT_ORDER }.distinct()，或在解析层拒绝重复并显式回落。

- **`feature/user/src/main/java/cn/com/dcsgo/mihx/feature/user/VersionComparisonActionBar.kt:35-63`** · `bug`

  问题：底部进度条的 durationMs/currentPositionMs 来自全局当前播放歌曲（AppNavHost.kt:797-798 直接取 uiState.durationMs），并不属于当前对比分组或选中的基准版本。证据：本文件 35-63 行仅按 durationMs 画 Slider，VersionComparisonScreen.kt:190-193 原样传入。影响：用户正在听别的歌时进入某分组对比页，拖动进度条 seek 的是那首别的歌，但界面语义看起来像在对比当前版本（待确认产品预期）。建议：仅在 currentSong 属于当前对比分组时显示进度拖动，或明确标注“正在控制全局播放器”；也可改为播放选中版本后才启用 Slider。

- **`feature/user/src/main/java/cn/com/dcsgo/mihx/feature/user/VersionComparisonScreen.kt:91-107`** · `bug`

  问题：referenceIndex 只在 songs 变化时初始化成 comparison.recommendedIndex，而 comparison 还依赖异步加载的 versionInfos；比特率回填后 SongVersionComparer 的推荐规则（qualityScore 相同再比 bitRate，见 SongVersionComparer.kt:103-107）可能改变 recommendedIndex，但 referenceIndex 不会跟随。证据：91 行 comparison = remember(songs, versionInfos)，107 行 referenceIndex = remember(songs) { comparison.recommendedIndex }；VersionReferenceStrip.kt:109-114 的“推荐”与“已选”因此可能指向不同版本。影响：用户未手动选择时，页面底部“播放选中”仍播放旧推荐版本，与新出现的“推荐”角标不一致。建议：区分“自动选择”和“用户手动选择”两种状态；未手动选择前用 derivedStateOf 跟随 comparison.recommendedIndex，用户点击后再固定。

- **`feature/user/src/main/java/cn/com/dcsgo/mihx/feature/user/VersionComparisonScreen.kt:138-152`** · `bug`

  问题：comparison.isEmpty 时直接 return 一个全屏 Box，只显示“没有可对比的版本”，既没有 TopAppBar 也没有返回按钮/Scaffold。证据：第 138-152 行早返回，返回后不再渲染 TopAppBar（156 行起才有）。影响：当分组最后一个版本被删除（删除确认后状态立即更新）或进入已被清空的分组时，页面变成没有可见出口的死页，用户只能依赖系统返回手势。建议：空状态也放入 Scaffold 并提供返回按钮，或在删除导致分组失效时由调用方自动导航返回。

- **`feature/user/src/main/java/cn/com/dcsgo/mihx/feature/user/VersionManagementComponents.kt:160-162`** · `bug`

  问题：分组展开状态 userExpanded 用普通 remember（非 rememberSaveable）放在 LazyColumn item 内，且 item 会随滚动销毁/重建。证据：160-162 行 var userExpanded by remember(group.groupKey) { mutableStateOf(false) }；VersionManagementScreen.kt:341-344 的 itemsIndexed 使用 LazyColumn。影响：用户展开某个分组、向下滚动使其离开组合再滚回来，分组又变回折叠状态，长列表里反复展开很烦；同理 VersionItemRow 的 showMoreMenu（359 行）也会丢失。建议：改用 rememberSaveable(group.groupKey)，或把展开集合提升到页面级状态（Set<String>）统一管理。

- **`feature/user/src/main/java/cn/com/dcsgo/mihx/feature/user/VersionManagementScreen.kt:136-142`** · `maintainability`

  问题：类注释宣称“搜索使用 derivedStateOf 延迟计算，防止输入时频繁重建列表”（81-85 行），且分组计算号称只在数据变化时重算，但 displayGroups 实际是普通 if + versionGroups.filter，每次重组（包括搜索每敲一个字、播放状态变化）都会 O(n) 重新过滤并分配列表。证据：81-85 行 KDoc 与 136-142 行实现不一致；versionGroups 虽然 remember(songs)，过滤没有。影响：千级分组时输入搜索会有明显分配/重组压力，且注释误导后续维护者以为已有优化。建议：改成 remember(versionGroups, searchQuery) { ... } 或 derivedStateOf，并同步修正 KDoc。

- **`feature/user/src/test/java/cn/com/dcsgo/mihx/feature/user/UserSectionsTest.kt:125-152`** · `test`

  问题：用于锁定“描述与代码分区一致”的测试并未限定在“我的”页。证据：131-134 行算出 meBlock 后完全没有使用；137-140 行对整个 DefaultSkin 文本用 Regex 抓取所有 "part"；142-143 行 KNOWN_NON_SECTION_PARTS 里又重复列出 userInfo/playStats 等分区名；147-152 行只断言每个 UserSections key 在全局任何位置出现过。影响：即使 DefaultSkin 的 me 页删掉/调换某个分区，只要同一 part 名在曲库页等别处出现，测试仍会通过，这正好违背了文件头声称要防的“描述漂移”。建议：截取 pages.me 的 sections 块后只在该片段内抓取 part，并与 DEFAULT_ORDER 做集合/顺序断言，删除重复的 KNOWN_NON_SECTION_PARTS 条目。

### app + 构建 + Manifest（9 条）

- **`app/build.gradle.kts:94-97`** · `maintainability`

  问题（待确认）：release 仅打包 arm64-v8a，注释断言「minSdk 33 起所有真实设备均为 64 位」，但 x86_64 的 Chromebook/部分模拟器同样满足 minSdk 33 却无法安装 release 包。证据：release.ndk.abiFilters += "arm64-v8a"，而 benchmark 变体额外保留 x86_64（第 104-107 行），说明工程内确实存在 x86_64 运行场景。影响：Intel/ChromeOS 设备无法安装正式包（若该分发渠道存在）。建议：确认分发范围；若需覆盖 x86_64，release 保留 arm64-v8a + x86_64，或明确在文档中声明不支持并在上架信息中说明。

- **`app/src/main/java/cn/com/dcsgo/mihx/app/AppNavHost.kt:454-459`** · `performance`

  问题：页面内用 while(true)+delay(30s) 刷新当前分钟数，Activity 退到后台后组合仍存活，循环继续运行并周期性触发重组。证据：LaunchedEffect(Unit){ while(true){ moodNowMinute = currentMinuteOfDay(); delay(30_000L) } }；MOOD_TIME_SLOT 路由第 548-553 行有同样循环。影响：后台每 30 秒唤醒主线程并重组「我的」页，产生不必要耗电。建议：改为基于 Lifecycle 的 repeatOnLifecycle(STARTED)，或用 produceState 配合 withInfiniteAnimationFrameNanos/定时器，页面不可见时停止。

- **`app/src/main/java/cn/com/dcsgo/mihx/app/AppRouteStateMappers.kt:72-76`** · `performance`

  问题：selectedPlaylistSongs 在组合期同步做「按歌单过滤 + 分组 + flatten」，没有 remember/预计算。证据：selectedPlaylistSongs = selectedPlaylist?.let { getGroupedSongs(getSongsByPlaylist(playlist)).flatten() }，playlistRouteState 在 AppNavHost.kt:308-324 每次重组都会调用；librarySongs 已做 precomputed 优化，但歌单内歌曲没有。影响：大歌单（上千首）时每次重组都做 O(n) 过滤与分组，可能掉帧。建议：在调用方按 selectedPlaylist 与 uiState.songs 实例 remember 结果，或给 playlistRouteState 增加 precomputedPlaylistSongs 参数。

- **`app/src/main/java/cn/com/dcsgo/mihx/app/AppScaffold.kt:261-274`** · `style`

  问题：底部导航项用可点击 Text 实现，未提供可访问性选中语义，且点击区域高度约 36dp（8dp*2 + 文本行高），低于 48dp 最小触控目标。证据：Text(...).weight(1f).padding(vertical = 8.dp).clickable { onTabSelected(tab) }，没有 Modifier.selectable(selected, role = Role.Tab) 或 semantics { selected }。影响：TalkBack 无法朗读「已选中」状态，手指操作容错偏低。建议：改用 selectable(selected = selected, onClick, role = Role.Tab) 并加 minimumInteractiveComponentSize()（或 padding 提升到 ≥48dp），保留现有文字样式。

- **`app/src/main/java/cn/com/dcsgo/mihx/app/mood/MoodTimeSlotViewModel.kt:101-112`** · `performance`

  问题：poolStats 的全库扫描由组合期 lambda 触发，缓存未命中时在主线程执行。证据：AppNavHost.kt:561-563 将 poolCountOf = { tags, excluded -> moodTimeSlotViewModel.matchCount(...) } 传入 RouteState，配置页每张时段卡首次渲染都会走到 MoodPoolStats.from(emotionRatios,...)（遍历全库）。影响：曲库大且时段配置多时，首帧出现同步 O(时段数×曲库) 计算，可能卡顿。建议：在 loadStats 后台预计算常用组合，或把池统计改为 Flow 在 IO 线程计算并推送 UI，避免组合期直接调用。

- **`app/src/main/java/cn/com/dcsgo/mihx/app/player/PlayerSheetHost.kt:45-57`** · `documentation`

  问题：KDoc 描述的抽屉实现方式已与当前代码不一致，会误导后续维护。证据：注释称「抽屉现在登记为一条真实导航 route（AppRoutes.PLAYER_SHEET）」「关抽屉必须 popBackStack」，但 AppRoutes 已无 PLAYER_SHEET，AppRoot.kt:105-119 明确改为浮层+本地状态（showPlayerSheet），onDismiss 只是置状态（AppRoot.kt:61-67）；AppNavHost.kt:372-374 还保留「AppRoot 会监听栈变化把抽屉拉回来」的旧注释。影响：后续按注释修改（例如去 popBackStack 或加栈监听）会引入错误行为。建议：同步更新 PlayerSheetHost 与 AppNavHost 的注释为「浮层，不进导航栈」，并删除失效的栈监听描述。

- **`app/src/main/java/cn/com/dcsgo/mihx/app/shell/SkinSwitcherRoute.kt:334-354`** · `performance`

  问题：滑条每拖动一个像素就通过 onChange 回写 SharedPreferences。证据：PanelSlider 的 onValueChange 先更新 local 再 onChange(it)，AppRoot 的 onPanelCoverSizeChange/onPanelCoverCornerChange 立即 skinStore.setPanelCoverSize(...apply())；拖动一次会产生上百次 apply 写入。影响：拖动封面参数时主线程产生大量无效磁盘写入与状态更新，可能掉帧。建议：滑条拖动中只更新 UI 状态，onValueChangeFinished 时再持久化（或做 200ms 防抖）。

- **`app/src/test/java/cn/com/dcsgo/mihx/app/shell/AppShellEquivalenceTest.kt:105-124`** · `test`

  问题：路由归属回归测试漏掉 STORAGE_STATS 与 DUPLICATE_DETAIL，导致 AppShell.kt 的归属缺口无法被测试发现。证据：library 分支用例只列 PLAYLIST/歌单详情/artist/album/版本管理/秒切（第 113-121 行），user 分支也未含 DUPLICATE_DETAIL，而这两条真实路由确实存在（AppNavHost.kt:627、684）。影响：路由表退化（如本次漏配）不会触发任何单测失败，直到真机出现迷你条消失/高亮错误。建议：补两条断言：STORAGE_STATS → PLAYLIST，DUPLICATE_DETAIL → USER。

- **`keystore.properties:1-4`** · `security`

  问题（待确认）：签名密钥口令以明文写在 keystore.properties，且 storePassword 与 keyPassword 相同、为纯数字弱口令（8 位），别名固定 key0。证据：文件内容 storeFile=key/mihx、storePassword=12071207、keyAlias=key0、keyPassword=12071207。该文件与 key/ 已被 .gitignore 排除，因此不是「已泄露到仓库」，但本地/构建机密钥管理仍偏弱。影响：一旦构建机或密钥目录被读取，攻击者可直接重签并分发仿冒更新包。建议：口令改用 CI Secret/环境变量注入（build.gradle.kts 优先读环境变量），并使用强随机口令、考虑密钥轮换；避免 store/key 口令复用。

## 五、安全面小结

security 类别 2 条：

- **`core/ui/src/main/java/cn/com/dcsgo/mihx/ui/components/SongInfoDialog.kt:153-161`** · `security`

  确认按钮把 songInfo.filePath（完整本地/SAF 路径，可能含用户名、外部存储目录结构）写入系统剪贴板（copyToClipboard，第216-219行）。Android 13+ 剪贴板会被系统剪贴板预览/以及用户粘贴到其他 App 时暴露；路径也常含个人目录信息。影响：属用户主动操作的隐私暴露面，非高危但应在隐私合规上留意。建议：若只需展示不给复制用途，可去掉复制或复制脱敏后的文件名；至少保持为用户显式点击（当前已是），并在隐私说明中注明。

- **`keystore.properties:1-4`** · `security`

  问题（待确认）：签名密钥口令以明文写在 keystore.properties，且 storePassword 与 keyPassword 相同、为纯数字弱口令（8 位），别名固定 key0。证据：文件内容 storeFile=key/mihx、storePassword=12071207、keyAlias=key0、keyPassword=12071207。该文件与 key/ 已被 .gitignore 排除，因此不是「已泄露到仓库」，但本地/构建机密钥管理仍偏弱。影响：一旦构建机或密钥目录被读取，攻击者可直接重签并分发仿冒更新包。建议：口令改用 CI Secret/环境变量注入（build.gradle.kts 优先读环境变量），并使用强随机口令、考虑密钥轮换；避免 store/key 口令复用。

总体：源码中未发现硬编码密钥/命令注入/严重越权（py 工具脚本 subprocess 均为列表传参、无 eval）；但本地 `keystore.properties` 为明文弱口令（见上，文件已 gitignore、未入库，建议改用环境变量/CI Secret）。另需关注 release 签名配置阶段失败（见 high）与 `SongInfoDialog` 复制完整文件路径的隐私面（low）。

## 六、覆盖范围

- preview：可审 479 文件、排除 238（openwiki 已按用户要求排除）。
- 源码文件：`.kt` ~313 / `.kts` 18 / `.java` 3 / `.py` 12 等；各模块子代理逐文件通读（跳过 26~32 个 `src/test` 单测与不存在的 module Manifest）。
- 未逐条审查：资源 XML 布局/values、图片等非代码资产（按代码审查目标跳过）。

### 各模块覆盖

| 模块 | 审阅文件数 | 跳过 | findings |
|---|---|---|---|
| data 数据层 | 73 | 0 | 12 |
| domain + core/model + tools | 114 | 0 | 9 |
| player 引擎 + core/ui/common/skin | 61 | 26 | 9 |
| feature/playlist + player + home | 61 | 32 | 8 |
| feature/user + settings + lyrics | 34 | 0 | 14 |
| app + 构建 + Manifest | 64 | 25 | 14 |

## 附

- 标注“待确认”的条目需运行期/实机复测才能最终定性。
- 完整结构化清单：`tmp/review/r2_findings_*.json`（临时目录，git 忽略）。
- 本报告仅审查结论，未修改任何源码。

