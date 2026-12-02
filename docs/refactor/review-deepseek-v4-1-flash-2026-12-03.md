# 全项目代码审查报告（deepseek-v4.1-flash）

| 项目 | 内容 |
|---|---|
| 审查日期 | 2026-12-03 |
| 审查工具 | Open Code Review v1.14.7（delegation 模式，宿主模型 deepseek-v4.1-flash-1017） |
| 仓库 | melody-in-heart-x（main @ 8ae4e4d） |
| 审查范围 | 全项目代码，排除 `openwiki/` 目录 |
| 审查方式 | range 快照（根 commit → HEAD，覆盖全部跟踪文件，preview 计数 713）+ 6 大模块并行逐文件静态审查 |

## 一、结论摘要

共发现 **63** 个问题：**critical 0 · high 2 · medium 13 · low 48**。

按类别：bug 31、performance 16、maintainability 9、security 4、other 2、documentation 1。

**整体评价**：未发现 critical 级问题。2 个 high 均为“并发/异常路径导致进程崩溃或 OOM”，分别位于 data 层异步持久化与 player 音频情绪解码。安全面无硬编码密钥、无严重越权，但存在一处构建风险（release 缺 keystore 时默认回退 debug 签名，medium）。代码库整体工程质量较高（大量评审注释、架构门禁、测试），剩余问题集中在边界条件、生命周期、并发与可维护性。

### 按模块统计

| 模块 | 高危 | 中危 | 低危 | 小计 |
|---|---|---|---|---|
| data 数据层 | 1 | 3 | 6 | 10 |
| domain + core/model + tools 脚本 | 0 | 2 | 12 | 14 |
| player 引擎 + core/ui + common + skin | 1 | 2 | 9 | 12 |
| feature/playlist + player + home | 0 | 2 | 5 | 7 |
| feature/user + settings + lyrics | 0 | 2 | 7 | 9 |
| app + 构建配置 | 0 | 2 | 9 | 11 |

### 修复优先级建议

1. **立即修复（high）**：`MusicRepository` 异步落盘无异常处理导致崩溃/丢数据；`EmotionAnalyzer` 并发解码导致内存翻倍 OOM。
2. **尽快修复（medium）**：release 签名默认回退 debug；权限回调在旋转后丢失；时段配置并发保存丢配置；LRC 仅按 UTF-8 解码致中文乱码；队列播放“播放歌曲”与“统计歌曲”错位；冷启动全量重建目录；搜索空态把搜索框一起吞掉；歌手/专辑页记忆化失效等。
3. **排期修复（low）**：其余边界条件、线程竞态（多已标注“待确认”）、性能微优化与可维护性坏味道。

## 二、高危问题（high）

### `data/src/main/java/cn/com/dcsgo/mihx/data/repository/MusicRepository.kt:259-281` · bug

异步持久化没有任何异常处理，DB 写入失败会变成未捕获协程异常导致进程崩溃，且数据静默丢失。`persistScope = CoroutineScope(SupervisorJob() + persistDispatcher)`（第86-87行）未配置 CoroutineExceptionHandler；`persistSongs()`（第264-267行）与 `persistPlaylists()`（第277-279行）直接 `persistScope.launch { room.persistSongs(snapshot, ...) }`，没有 try/catch。SupervisorJob 下子协程的未捕获异常会交给默认处理器进而崩溃（例如 SQLiteFull / 唯一 uri 约束冲突 / 磁盘 IO）。更糟的是调用方（deleteSong / validateAndCleanupLocalFiles / refreshMetadata / addFolder）在入队落盘前就已改了内存并 notifySongsChanged，一旦落盘抛错，内存与磁盘不一致、重启后回退或丢数据。建议：在 launch 内 try/catch 记录并可重试/回滚，或为该 scope 注入 CoroutineExceptionHandler。

### `player/src/main/java/cn/com/dcsgo/mihx/player/EmotionAnalyzer.kt:68-161` · bug

并发解码导致内存翻倍 OOM。问题：analyze() 的整曲解码 decodeToPcm16kMono(uri)（L75 调用）在 synchronized(lock) 之外执行，锁只包住 L115-161 的推理；注释 L112-114 明确 WorkManager 的周期扫描与手动扫描是两个不同 unique 任务，可并发跑两个 Worker。证据：内存预算 memoryBudgetBytes 每次解码都按整机堆上限计算（L42、maxSamplesForSrc L590），两 Worker 并发时各自可分配接近上限的 ShortAccum（2B/样本）加重采样 FloatArray（4B/16k 样本，L460-471），峰值约 2×预算，超过堆上限即 OOM。影响：类 KDoc L29-33 已记录 OOM 会因 GC 归零拖垮 ExoPlayer 线程导致整进程崩溃；并发扫描会把这一风险放大。建议：把解码内存预算做成进程级共享（如全局信号量/单飞），或在 Worker 侧以 UniqueWork + 串行化把并发解码限制为 1。

## 三、中危问题（medium）

### data 数据层

- **`data/src/main/java/cn/com/dcsgo/mihx/data/repository/RoomMusicLibraryDataSource.kt:57-71`** · `performance`

  每次冷启动都无条件全量重建歌手/专辑目录并多次全表读取，启动 IO 偏重。`restore()`（冷启动必经路径 loadPersistedSongs→restoreFromRoom→restore）在歌曲读入后调用 `dao.syncLibraryCatalog(restoredSongs)`（第58行）：它会 `deleteAllSongArtistRefs()` + 重新 `insertSongArtistRefs` 全部关联、并 `upsertSongs` 回填 albumId；随后又 `songArtistRefs()`（第59行）与 `songAlbumIds()`（第65行）再各扫一遍全表。曲库上万首时每次启动都要重写数万行关联并多轮物化，全部落在「启动中…」关键路径上。建议：为目录维护版本号/脏标记，仅在内容变化时重建，跳过无变化的重建。

- **`data/src/main/java/cn/com/dcsgo/mihx/data/repository/TimeSlotConfigStore.kt:54-60`** · `bug`

  时段配置保存存在读改写竞态，并发保存会丢配置。`save()` 先在编辑事务外 `val existing = currentConfigs()`（第55行，即 flow.first() 读一次快照），再在 `store.edit {}` 内用**陈旧的** existing 计算 `existing.filter { it.id != config.id } + config`（第58行）。两个并发 save(A)/save(B) 读到同一 existing，后写覆盖先写 → 其中一条配置静默丢失。建议：把读取 existing 放进同一个 `store.edit { }` 事务内完成计算与写入。

- **`data/src/main/java/cn/com/dcsgo/mihx/data/util/LrcParser.kt:305-316`** · `bug`

  LRC 文本按固定 UTF-8 解码，GBK/GB18030 编码的中文歌词会整篇乱码（数据正确性）。`parseLrcFile` 用 `file.readText()`（第311行，Android 默认 UTF-8），`parseLrcUri` 用 `bytes.decodeToString()`（第246行，默认 UTF-8，遇非法字节序列替换为 U+FFFD）。中文用户大量 .lrc 实际是 GBK/GB2312 编码，解码后文字不可读（不崩溃但歌词不可用）。建议：检测 BOM / 先按 UTF-8 解码，若出现替换字符则回退 GB18030 重新解码。

### domain + core/model + tools 脚本

- **`core/model/src/main/java/cn/com/dcsgo/mihx/core/model/EmotionTags.kt:58-103`** · `bug`

  时段匹配/计票用的词条分布 emotionMatchRatiosOf（第 62-65 行）与 emotionVoteRatiosOf（第 97-102 行）都以 `group.headline`（组代表词）作为 Map key，而 TimeSlotConfig.tags 文档允许填「EmotionGroup 词表内的词」（每组 4 个词）且 MoodSlotResolver.validate 只校验非空/重叠、不限制必须是代表词。因此用户在时段里选择非代表词（如「快乐」「热血」「浩瀚」「静谧组以外的任意组内词」）时，MoodPoolStats.from 拿 ratios key（仅代表词）与 tags 比对永远不命中，播放过滤池也会为空 → 该时段选歌失效。建议要么校验 tags 只能取 headline，要么匹配时对组内所有词建立反查。待确认 UI 是否已限制仅可选代表词。

- **`domain/src/main/java/cn/com/dcsgo/mihx/domain/playback/PlaybackSessionCoordinator.kt:102-113`** · `bug`

  startQueuePlayback 用 `queue.songs.getOrNull(index)`（第 104 行）取用于 durationTracker.startPlayback 和 stateUpdate 的歌曲，但真正播放的是 planControllerQueue 返回的 ControllerQueuePlan。ControllerQueuePlanner.plan 会跳过不可播（uri==null）曲目并把 startIndex 调整到下一个可播项，SHUFFLE 下 songs 也是重排后的列表。当传入 index 指向不可播歌曲（或 plan 做了过滤/重排）时，实际 playQueue 播放的是 controllerQueue.songs[startIndex]，而跟踪/展示/统计的是 queue.songs[index] 另一首歌 → 播放时长统计、当前歌曲、同名版本列表均错位。另外第 106 行紧接 playQueue 后立即 controller.durationMs() 往往仍为 0，startPlayback 会以 0 时长起步。建议改成取 controllerQueue.songs.getOrNull(controllerQueue.startIndex) 作为 song。

### player 引擎 + core/ui + common + skin

- **`player/src/main/java/cn/com/dcsgo/mihx/player/EmotionAnalyzer.kt:206-320`** · `bug`

  MediaExtractor 存在异常路径资源泄漏。问题：decodeToPcm16kMono 在 L206 创建 MediaExtractor 后，只有 setDataSource 用 try/catch 包裹（L207-213）并在失败时 release；从 L214 到 L320 的主体未放入统一 try/finally。证据：L219 extractor.getTrackFormat(i)、L251-252 getInteger(KEY_SAMPLE_RATE/KEY_CHANNEL_COUNT) 都可能对异常/畸形容器抛异常（未捕获），一旦抛出会直接跳出本方法；L284 ffmpegDecoder.decode 若抛出 Error（如 OOM）也不会走到后面的 release。影响：这些路径上 extractor.release() 永远不执行，MediaExtractor 持有的 fd/mmap 原生资源泄漏，反复导入/分析畸形文件会累积耗尽文件描述符。建议：把 L214 之后的主体整体包进 try { ... } finally { extractor.release() }，各分支内改为 return 由 finally 统一释放（注意 MediaCodec 分支的 codec.release 也要对齐，避免双重释放）。

- **`player/src/main/java/cn/com/dcsgo/mihx/player/FfmpegPcmDecoder.kt:84-127`** · `bug`

  输入缓冲区容量可能不足导致整首解码失败（待确认）。问题：initialInputSize 在 KEY_MAX_INPUT_SIZE 缺失或不在 1..4MB 时回退为 DEFAULT_INPUT_SIZE=5760（L84-87），随后每帧 inBuf.ensureSpaceForWrite(initialInputSize) 并以该容量 readSampleData(target, 0)（L124-127）。证据：5760 是按 AAC 帧量级的经验值；FLAC/ALAC/AC3/TrueHD 等单帧/单包常大于 5760 字节，当容器未上报 KEY_MAX_INPUT_SIZE 时 target 容量不足以容纳整帧。MediaExtractor.readSampleData 在缓冲区过小时会抛 IllegalArgumentException，被 L191 catch(Exception) 吞掉后 decode 返回 null。影响：对 ALAC 这类 mediaCodecFallbackSafe=false 的格式（L232-237），情绪分析会直接标记为 DECODE_UNSUPPORTED_FORMAT；其他格式也会无谓回退。建议：读取前按 format 或首个 sampleSize 动态扩容，或至少把 DEFAULT_INPUT_SIZE 提升到覆盖常见无损帧，并对 readSampleData 的 buffer 不足做重试；请以实际导入样本复测确认。

### feature/playlist + player + home

- **`feature/home/src/main/java/cn/com/dcsgo/mihx/feature/home/PlayStatsScreen.kt:162-176`** · `bug`

  问题：搜索无结果时整个内容被空状态替换并提前 return，搜索框一并消失，用户无法清空关键词只能退出页面。证据：第162-176行 “if (sortedSongs.isEmpty()) { Box{Text(‘还没有本地歌曲’)}; return@Scaffold }”，而搜索输入框（184-202行）位于该分支之后的 Column 内；sortedSongs 已在第83-100行按 searchQuery 过滤，故只要搜索词无匹配即命中该分支。影响：播放统计页搜索体验缺陷——页面卡在假空态（曲库非空时文案也错误），且搜索框消失无法清除关键词。建议：空态判断区分‘曲库为空’与‘搜索无匹配’，把搜索框移到空态判断之外（或空态分支内仍保留搜索框/清除按钮）。

- **`feature/playlist/src/main/java/cn/com/dcsgo/mihx/feature/playlist/PlaylistScreen.kt:368-436`** · `performance`

  问题：ARTISTS/ALBUMS 分支的过滤结果未被使用，导致记忆化失效并在每次重组时生成新 List。证据：第368-386行用 remember 计算了 visibleArtists/visibleAlbums，但第397、406行 ArtistGridListView/ArtistListView 实际传入的是 “libraryArtists.filter{...}”，第417、427行 AlbumGridListView/AlbumListView 传入的是 “libraryAlbums.filter{...}”，均未引用 visibleArtists/visibleAlbums（仅 visiblePlaylists 在第389行被正确使用）。影响：曲库歌手/专辑页每次重组都重跑全量过滤并不断产生新的列表实例，破坏 LazyColumn/LazyVerticalGrid 的 item 复用与状态保持，滚动/重组性能下降；同时 visibleArtists/visibleAlbums 为死代码。建议：把各分支入参改为 visibleArtists/visibleAlbums（或删除未使用变量），保持与 visiblePlaylists 一致的记忆化。

### feature/user + settings + lyrics

- **`feature/user/src/main/java/cn/com/dcsgo/mihx/feature/user/MoodSlotEditDialog.kt:71-77`** · `bug`

  时段编辑弹层的 name/start/end/tags/excludedTags/pickingTime/errorMessage 全部使用 remember 而非 rememberSaveable。本应用支持屏幕方向切换（设置入口可改方向），旋转屏幕或进程重建（配置变更）会重建 Composition，尚未保存的编辑内容会全部丢失（名称、时间、已选词条回到默认/空）。建议改用 rememberSaveable（tags/excludedTags 用 List 或自定义 Saver）。同类问题：SettingsScreen.kt 第 285 行 CustomGoalDialog 的 text 也仅用 remember，旋转会丢失输入。

- **`feature/user/src/main/java/cn/com/dcsgo/mihx/feature/user/UserSections.kt:69-73`** · `bug`

  UserSections.parse 仅按逗号切分并过滤空白/未知项，未对重复 key 去重；而 UserScreen 直接 sectionOrder.forEach 生成 LazyColumn item，每个分区使用固定 key（如 "play_stats"）。当皮肤描述写成 "playStats,playStats" 这类重复项时，会生成两个相同 key 的 item，LazyColumn 在测量时会抛 IllegalArgumentException("Key ... was already used") 导致「我的」页崩溃。该文件注释声称『坏描述不让页面崩』但未覆盖重复项场景。建议在 parse 末尾追加 .distinct()，或用 UserScreen 在 forEach 前 distinct。

### app + 构建配置

- **`app/build.gradle.kts:54-74`** · `security`

  问题：release 构建的签名在缺少 keystore.properties 时默认回退到 debug 签名。证据：loadKeystoreProperties() 返回 null 时（第 58-73 行），requireReleaseSigning 默认为 false（第 56-57 行），此时 releaseSigningConfig 取 signingConfigs.getByName("debug")，仅打印一条 warn 日志。影响：本地/CI 直接执行 ./gradlew assembleRelease 会产出一个“看似正式、实为 debug 签名”的包；一旦被误发布，debug 签名私钥是公开通用的，任何第三方都能构造同签名的替换包，且与正式渠道签名不一致会导致升级失败。建议：CI/发布流水线强制 -PrequireReleaseSigning=true（否则 releaseSigningConfig 直接 fail），或将默认值改为 true；至少不要默认回退 debug。

- **`app/src/main/java/cn/com/dcsgo/mihx/app/permissions/PermissionCoordinator.kt:44-66`** · `bug`

  问题：权限请求的挂起回调保存在 `remember { mutableStateOf<RuntimePermissionRequest?>(null) }` 而非 rememberSaveable，Activity 重建后回调丢失。证据：第 44 行 pendingPermissionRequest 用 remember；第 52-66 行 permissionLauncher 回调里 `pendingRequest?.onGranted?.invoke()` 在 pendingRequest 为 null 时静默不执行，也不走 onDenied 分支。影响：系统权限弹窗是独立 Activity，用户在弹窗期间旋转屏幕或触发配置变更会使宿主 Activity 重建，pendingRequest 归零，即使系统实际已授权，onGranted 也不会被调用——表现为“开了播放通知控制/蓝牙监听后功能不生效”。建议：改用 rememberSaveable 无法直接存 lambda，可将“待执行动作”编码为可序列化标识（权限名+动作枚举）再在回调里重建执行，或在回调中依据权限名重新判定并分发。

## 四、低危问题（low）

### data 数据层（6 条）

- **`data/src/main/java/cn/com/dcsgo/mihx/data/local/dao/MelodyDao.kt:344-348`** · `bug`

  按 songId 批量删除/查询用 `IN (:songIds)`，超大列表可能触及 SQLite 绑定变量上限（待确认）。`deletePlayStatsForSongs`（第344-345行）、`deletePlaybackEventsForSongs`/`deleteQuickSkipSongsFor`/`deleteQuickSkipShortPlaysFor`/`deleteSongEmotionsFor`（第347、360、363、366行）以及 `playStatsIn`（第121行）都一次性绑定整个列表。当 `cleanupMissingSongAssociations`（MusicRepository 第1083-1090行）在整目录丢失后传入数万 id 时，理论上可能触发 'too many SQL variables'（minSdk 33 下阈值较大，实际触发概率低，待确认）。建议：按每 900~1000 个分批执行。

- **`data/src/main/java/cn/com/dcsgo/mihx/data/local/dao/MelodyDao.kt:447-455`** · `performance`

  `syncLibraryCatalog` 为回填 albumId 又执行一次 `songs()`（SELECT *）全表物化。传入参数已是 `List<Song>`，但第449行 `val songEntityById = songs().associateBy { it.id }` 把每首歌的全部列（uri / albumArtCacheUri / lrcUri 等）再读进内存，且该函数在每次 restore 与每次 persist 都会跑。建议：直接基于传入的 Song 构造回填实体，或改用只取 id+albumId 的轻量投影查询。

- **`data/src/main/java/cn/com/dcsgo/mihx/data/local/migration/SharedPreferencesLegacyJsonMigration.kt:38-59`** · `bug`

  旧 JSON→Room 迁移的多表写入未包在单一事务里。`migrateIfNeeded` 依次 upsert songs/overrides/playlists/refs/playStats/quickSkip/短播计数（第38-58行）之后才写 migrationState，中途崩溃只完成部分表写入。虽然 upsert 幂等、下次启动会重试，但中断期间曲库/歌单/统计会处于不一致中间态，且旧 prefs（play_stats/quick_skip）要到写标记后才删除，重试逻辑依赖这一点才不丢数据，较为脆弱。建议：将整段放进 `database.withTransaction {}` 或一个 @Transaction DAO 方法，与 migrationState 原子提交。

- **`data/src/main/java/cn/com/dcsgo/mihx/data/repository/EmotionFailureStore.kt:74-84`** · `performance`

  `clearAll` 在 filterKeys 的谓词里每次都重建 Set。第79行 `current.filterKeys { it in songIds.toSet() }` 中的 `songIds.toSet()` 位于 lambda 内，每遍历一个 key 就重建一次集合，整体退化到 O(n·m)。失败记录量级很小，属低效但非致命。建议：在 lambda 外先 `val removeSet = songIds.toSet()`，谓词里用 `it in removeSet`。

- **`data/src/main/java/cn/com/dcsgo/mihx/data/util/AlbumArtProvider.kt:74-79`** · `security`

  `fileOf()` 用 `File(cacheDir(ctx), segments[1])` 直接由 URI 路径段拼文件，未做 canonical 路径校验（对比 `legacyCacheFileOf` 做了 canonicalPath 比对，第87-94行）。`uri.pathSegments` 会解码 %2F，理论上 segments[1] 可含 `../`，若某处把外部可控 URI 当作 albumArtUri 传入（如被写坏/注入的 Room 记录），可越权映射到私有目录内任意文件。当前调用方基本是自家 FileProvider URI，风险低；建议同样用 `canonicalPath` 校验结果必须位于 cacheDir 之下。

- **`data/src/main/java/cn/com/dcsgo/mihx/data/util/AudioMetadataExtractor.kt:173-175`** · `performance`

  内嵌封面的大小上限是「先整块读入再判断」，无法约束峰值内存。`retriever.embeddedPicture`（第174行）会先把整张内嵌图读成 ByteArray，随后才 `takeIf { it.isNotEmpty() && it.size <= MAX_ART_BYTES }`；`AlbumArtExtractor.readEmbeddedArtBytes`（第146-155行）同样先取 `embeddedPicture` 再判 8MB。遇到超大/异常内嵌封面的音频，导入时可能瞬间分配数百 MB 触发 OOM（下游解码有 inJustDecodeBounds 保护，但原始字节已先分配）。建议：能拿到尺寸时先校验大小再读取，或改成受上限约束的流式读取。

### domain + core/model + tools 脚本（12 条）

- **`core/model/src/main/java/cn/com/dcsgo/mihx/core/model/PlayQueue.kt:268-280`** · `performance`

  withSongs 中 `currentPlayOrderIds(newSongs).filter { id -> newSongs.any { it.id == id } }`（第 278 行）是 O(n²)：currentPlayOrderIds(newSongs) 已按 newSongs 的 id 计数归一化，结果里每个 id 必然存在于 newSongs，这个 filter 恒为真、纯冗余。withSongs 被随机队列补充、探索补充、版本切换等频繁调用，大曲库下每次多付 n² 次比较。建议直接使用 currentPlayOrderIds(newSongs)。

- **`core/model/src/main/java/cn/com/dcsgo/mihx/core/model/Song.kt:90-94`** · `bug`

  parsedArtists 对空歌手（artist=""）的处理："".split('/') → [""] → map trim → filter isNotEmpty → 空列表 → ifEmpty { listOf(artist.trim()) } 得到 [""]，即空字符串歌手。LibraryCatalog.deriveArtists（LibraryCatalog.kt:12-29）会据此聚合出一个 name 为空串的歌手条目，UI 上出现空白歌手。建议 ifEmpty 时对空 artist 返回 emptyList()，或在 deriveArtists/deriveAlbums 过滤空名。

- **`core/model/src/main/java/cn/com/dcsgo/mihx/core/model/TimeSlotConfig.kt:26-41`** · `bug`

  crossesMidnight 注释写的是「end <= start 且非零长度」，但实现只判 `endMinutes <= startMinutes`，start==end 时也返回 true；此时 covers() 的 `m >= startMinutes || m < endMinutes` 对任意 minute 恒为真 → 覆盖全天。当前 MoodSlotResolver.validate 会以 ZERO_LENGTH 拒绝 start==end 的配置，故属于被校验挡住的潜在缺陷；若校验被绕过或未来允许零长度，将导致该时段全天生效。建议 crossesMidnight 增加 startMinutes != endMinutes 条件。待确认。

- **`docs/architecture/evidence-runtime-compile/simulate2.py:47-49`** · `maintainability`

  输出目录名由 `abs(hash(label)) % 10**6` 生成（第 48 行），而 Python 的 str hash 受 PYTHONHASHSEED 随机化影响，每次运行目录名不同，导致结果不可复现/难以定位残留产物；脚本同时硬编码 /tmp/feas 路径，仅适用于 Linux 实验环境。建议用固定 slug 或 hashlib 生成稳定目录名，并参数化工作根目录。

- **`docs/architecture/evidence-runtime-compile/vendor_faithful.py:52-61`** · `maintainability`

  实验脚本多处硬编码 /tmp/feas/* 路径且用 `open(d + "/DumpAPI.java", "w").write(DUMPER)`、`open(path, "w").write(src)` 等未指定 encoding 的写文件方式（第 56、124 行同模式），在 Windows/非 UTF-8 默认环境下可能编码不一致；subprocess 均用列表参数（无 shell 注入风险）、无明文密钥，安全风险低，但可移植性差。建议参数化根目录并显式 encoding="utf-8"。

- **`domain/src/main/java/cn/com/dcsgo/mihx/domain/playback/ControllerPlaybackStateSynchronizer.kt:83-89`** · `performance`

  sync() 只要 controllerSong 非空且 controllerDuration 非空，就无条件生成 DurationUpdate(song.id, duration)，不判断时长是否真的变化。播放位置回调（onPlaybackSnapshot）通常高频触发，若调用方每次据此落库/写 Room，会产生大量重复写与重组。建议仅在 controllerDuration 与 current.durationMs 不同（且 controllerDuration>0）时才发出 DurationUpdate。待确认调用方是否已去重。

- **`domain/src/main/java/cn/com/dcsgo/mihx/domain/playback/PlaybackCommandPlanner.kt:71-86`** · `bug`

  planNext 默认 refillThreshold = DEFAULT_REFILL_THRESHOLD = 5，即剩余≤5 首就补队列；而探索播放的 ExplorePlaybackPolicy.REFILL_THRESHOLD = 0（注释明确「剩余 0 首才补，剩余 1 首不补」）。两处阈值语义相反，若探索路径调用 planNext 时未显式传入 ExplorePlaybackPolicy.REFILL_THRESHOLD，会导致提前补歌、行为与文档不符。建议统一常量来源或明确调用处必须传参。待确认调用方是否显式传值。

- **`domain/src/main/java/cn/com/dcsgo/mihx/domain/playback/RandomQueuePlanner.kt:80-89`** · `performance`

  planRandomQueue 非均匀分支写的是 `shuffle(shuffle(availableSongs).take(neededSize))`（第 88 行），对同一份列表连续洗牌两次，第二次洗牌完全没有必要，属冗余 O(n) 开销且语义令人困惑（读代码者会怀疑有意图）。建议改为 `shuffle(availableSongs).take(neededSize)`。

- **`domain/src/main/java/cn/com/dcsgo/mihx/domain/repository/SongRepository.kt:20`** · `documentation`

  第 20 行注释存在乱码：「曲库里是否还有这首���（不产生任何分配）。」其中「歌」字被替换为 U+FFFD 替换符。属源码文件编码损坏，影响可读性/搜索，建议修正为「歌曲」。全范围仅此一处 mojibake。

- **`tools/anchor_opt.py:104-116`** · `bug`

  load_windows 用 `for i,(sid,cj) in enumerate(rows)` 的循环下标 i 作为每首歌的 song 索引（`np.full(n, i)`），但在 `if n < 2: continue` 跳过某些行后，被保留歌曲的 i 会大于 len(ids)-1，导致 sidx 中的最大值与 nsongs=len(ids) 不一致。score() 中 `flat = ws*len(anchors)+cs` 再 `np.bincount(flat, minlength=nsongs*len(anchors)).reshape(nsongs, len(anchors))`（第 202-206 行）会因 bincount 实际长度大于 nsongs*len 而 reshape 抛 ValueError（维度不匹配）。建议改为按保留歌曲连续编号（append 后用 len(ids)-1 作为 song 索引）。仅在存在 windowsAnalyzed>0 但 curve 少于 2 窗的异常行时触发。

- **`tools/emotion_sim.py:307-325`** · `maintainability`

  artist_icc（第 307 行起）使用 `collections.defaultdict`，但 `import collections`（第 325 行）却写在函数定义之后、模块末尾。当前靠「模块导入时自上而下先执行到第 325 行」才侥幸可用（运行期调用时已绑定），属易碎写法：一旦把该 import 删掉或移动，或在导入期提前调用就会 NameError。建议把 import 提到文件顶部与其他 import 归并。

- **`tools/emotion_sim.py:370-393`** · `performance`

  主循环里对每首 sid 用 `next(r["curveJson"] for r in rows if r["songId"] == sid)`（第 380、385 行重复出现）在 rows 上做线性扫描，整体 O(n²)；对大曲库（上千首）会明显变慢，且第 380 与 385 两处重复解析同一 curveJson。建议先把 rows 建成 {songId: curveJson} 字典再取值。

### player 引擎 + core/ui + common + skin（9 条）

- **`core/common/src/main/java/cn/com/dcsgo/mihx/core/common/AppLogger.kt:124-130`** · `maintainability`

  POSIX 路径脱敏正则过度匹配，破坏正常日志内容。问题：POSIX_PATH_RE = (?<![:/])/[^\s)]+（L130）会把任何「前面不是冒号或斜杠的 /xxx」都替换成 /<path-redacted>。证据：日志里常见的非路径内容如 reason=5/10、AUTO/REPEAT、W/A、以及中文里的斜杠分隔都会被误伤（因 [^\s)]+ 会吞掉整段直到空白/右括号）。影响：性能与排查日志（本文件正是为可观测性服务）的信息被破坏，且性能痕迹里 metadata 也会被同样误替换。建议：收紧为带协议/绝对路径特征的匹配（如以 /sdcard、/storage、/data、/mnt 起始的白名单前缀），或要求至少两个路径分隔段，避免误伤。

- **`core/ui/src/main/java/cn/com/dcsgo/mihx/ui/lyrics/LyricsView.kt:82-108`** · `performance`

  在组件顶层订阅播放位置，导致整棵歌词树随每次位置更新重组（待确认）。问题：currentTimeMs 通过 positionMs.collectAsStateWithLifecycle() 在 LyricsView 函数体顶层读取（L86），随后 currentLineIndex 计算（L98）也在同一层，使 LyricsView 整体成为每 ~200ms 一次的重组作用域；LazyColumn 的 itemsIndexed 内容 lambda 也随之重建。证据：注释 L84-85 声称只重组高亮内容，但读取点在函数顶层，实际触发整个 LyricsView 体重新执行（子项可被跳过，但列表 DSL 与逐项调用仍每次重建）。影响：长歌词/低端机上可能产生无谓重组与掉帧。建议：把 position 状态下沉到仅依赖 currentLineIndex 的派生状态（derivedStateOf 只保留变化的行索引），或把高亮计算移入独立的叶子 Composable。

- **`player/src/main/java/cn/com/dcsgo/mihx/player/BluetoothStateManager.kt:199-210`** · `bug`

  蓝牙关闭时未清理 A2DP/HFP 连接态（待确认）。问题：handleBluetoothStateChange 在 STATE_OFF 时只把 isBluetoothEnabled 置 false（L200-206），未同步清零 isA2dpConnected/isHfpConnected/connectedDeviceName/audioQuality。证据：这些字段只在 ACTION_ACL_DISCONNECTED（L227-238）或 updateA2dpState（L268-271）时清理；若关闭蓝牙时 ACL 断开广播未及时到达或不被派发，状态会残留为「已断开蓝牙但仍 isA2dpConnected=true」。影响：isBluetoothPlaying()（L339）会误报，蓝牙断连自动暂停逻辑（BluetoothPlaybackCoordinator）判断可能偏差。建议：STATE_OFF 分支显式重置全部连接相关字段。

- **`player/src/main/java/cn/com/dcsgo/mihx/player/EmotionAnalyzer.kt:153-161`** · `performance`

  在推理锁内调用 onProgress 回调（待确认）。问题：onProgress((windowDone/totalWindows)) 位于 synchronized(lock) 块内部（L154-158），而该锁用于串行化 TFLite Interpreter 的并发 invoke（见 L112-114 注释）。证据：虽然 try/catch 包住了回调异常，回调仍在锁内执行；注释要求回调必须轻量，但锁的持有时间仍取决于回调实现。影响：若调用方在 onProgress 里做了较重操作（更新 UI 状态之外的持久化、日志聚合等），会延长推理锁持有时间，抵消「解码在锁外、推理串行」的吞吐收益。建议：在锁内收集进度值、锁外触发回调，或明确将 onProgress 标注为必须极轻量并在调用处审计。

- **`player/src/main/java/cn/com/dcsgo/mihx/player/PlayDurationTracker.kt:125-129`** · `bug`

  updateDuration 与 stopPlayback 存在跨线程读改写竞态（待确认）。问题：updateDuration 先读 @Volatile currentSongId 判断相等，再写 currentSongDurationMs（L126-127），这两步非原子；stopPlayback 会在 IO 线程把 currentSongId 置 null、currentSongDurationMs 置 0（L166-168）。证据：若 updateDuration 在 L126 判定通过后、写入前，stopPlayback 并发把时长重置为 0，则 updateDuration 又把非零时长写回，形成「歌曲已停止（songId=null）但 duration 非零」的脏状态，影响后续结算/展示。影响有限（下次 startPlayback 会覆盖），但属可观测的不一致。建议：用同一把锁或以 AtomicReference<Pair<id,duration>> 原子替换。

- **`player/src/main/java/cn/com/dcsgo/mihx/player/PlaybackController.kt:185-195`** · `bug`

  startService 在后台调用存在 IllegalStateException 风险（待确认）。问题：startService() 直接 context.startService(Intent(...)) 且未做 try/catch。注释声称唯一调用链是 UI 冷启动前台环境；但若将来从非前台路径（后台拉起、BroadcastReceiver、JobService）触发，Android 12+ 对后台启动服务会抛 IllegalStateException（BackgroundServiceStartNotAllowedException）。影响：一旦调用点变化会导致崩溃。建议：改用 ContextCompat.startForegroundService 配合服务侧立即 startForeground，或至少捕获异常降级为 connect()。

- **`player/src/main/java/cn/com/dcsgo/mihx/player/PlaybackController.kt:300-306`** · `bug`

  runWhenConnected 快路径缺少异常保护，与慢路径不一致。问题：快路径（控制器已就绪，L302-306）直接 action(currentController) 并 return true，没有 try/catch；而慢路径 double-check 命中时的执行有 try/catch（L332-336）。证据：release() 在另一线程可将 controller 置 null 并 releaseFuture（L569-585），若快路径已读到旧的非空引用后再对已释放的 MediaController 调用 setMediaItems/play/seekTo 等，会抛 IllegalStateException；action 内部自身异常同样会向上传播。影响：播放控制大量从主线程发起，未捕获异常将直接崩溃进程。建议：快路径也按慢路径一样包 try/catch 并记录日志。

- **`player/src/main/java/cn/com/dcsgo/mihx/player/window/ControllerWindowSynchronizer.kt:9-19`** · `bug`

  共享可变状态 lastWindow 非线程安全（待确认）。问题：ControllerWindowSynchronizer 用普通可变量 lastWindow 缓存窗口（L9），planIfNeeded/planControllerQueue/invalidate 无任何同步（L11-41）。证据：若播放控制（主线程）与快照同步/后台回调在不同线程触发 planControllerQueue，可能出现读改写交错、读到半更新的窗口，或 invalidate 与 plan 竞态导致返回过期窗口。影响：并发场景下队列窗口错位（当前曲不在窗口内、startIndex 计算错误）。建议：确认调用线程是否单一为主线程；若可能跨线程，加锁或标注 @MainThread 并在构造处断言。

- **`player/src/main/java/cn/com/dcsgo/mihx/player/window/PlaybackWindowPlanner.kt:18-23`** · `performance`

  返回的窗口使用 subList 视图，持有整个底层队列（待确认）。问题：PlaybackWindowState.songs 直接取自 controllerQueue.songs.subList(start, endExclusive)（L19）。subList 是原列表的视图而非拷贝，会强引用整个 controllerQueue.songs 背后的数组。证据：若 controllerQueue.songs 是整条业务队列（可能上千首），窗口虽只展示 20+1+50 首，却把整表生命周期绑定到窗口状态上。影响：窗口对象被长期持有时会保留整表引用，增加内存驻留；且若底层列表后续被修改，视图可能抛 ConcurrentModificationException。建议：改为 .subList(...).toList() 生成独立快照。

### feature/playlist + player + home（5 条）

- **`feature/player/src/main/java/cn/com/dcsgo/mihx/feature/player/PlayerPlaybackFacade.kt:65-91`** · `bug`

  问题（待确认）：无限随机播放‘下一首’在队列尾部触发补队列时，refillInfinitePlayQueue() 经 PlayerRuntime 的 playbackBridgeFacade 用 scope.launch 异步执行（PlayerRuntime.kt 575-579行），随后立即调用 playNextInController()；补队列（含 rawPlayCounts 挂起查库）与切歌顺序不被保证，且补队列为挂起函数，存在与 handleMediaItemEnded 路径并发重入的可能（两次 refill 基于同一 infinitePlayedSongIds 快照，可能重复追加）。证据：本文件 67-90 行 playNext；PlayerRuntime 575-579 行 refill 包装。影响：尾部边界切歌时可能出现重复补歌/顺序错乱。建议：补队列完成后再切歌，或对 refill 加互斥/幂等保护。

- **`feature/player/src/main/java/cn/com/dcsgo/mihx/feature/player/PlayerRuntime.kt:1150-1163`** · `bug`

  问题（待确认）：NarrowFlowSync.update 以进入方法时读取的 previous 作为比较基线，而 uiState.update{} 的变换 lambda 在 CAS 竞争下可能重试；当存在 binder 线程并发写 uiState 时，previous 可能已过期，导致对 currentPositionMs/sleepTimerRemainingMs 的变更判断失准，可能把陈旧位置写回 positionMs 窄流（进度条回跳/闪烁）。证据：1150-1163行 “val previous = uiState.value; uiState.update{...next...}; if (next.currentPositionMs != previous.currentPositionMs) positionMs.value = ...” 。影响：仅在并发离散事件下可能发生；正常主线程串行路径不受影响，故标待确认。建议：在 update 成功后用真实 (old,new) 对比较，或把窄流同步移到能感知 CAS 重试的位置。

- **`feature/playlist/src/main/java/cn/com/dcsgo/mihx/feature/playlist/EmotionLibraryView.kt:91-116`** · `other`

  问题：情绪 Tab 多选模式缺少 BackHandler，返回键会直接退出整个曲库页而非取消多选。证据：第91行创建 selection，第182-184行提供多选开关，但全文件未引入/注册 BackHandler；与歌单详情/专辑/歌手等歌曲列表页不一致。影响：多选态下系统返回行为不一致、体验割裂。建议：增加 “BackHandler(enabled = selection.isSelectMode) { selection.exitSelectMode() }”。

- **`feature/playlist/src/main/java/cn/com/dcsgo/mihx/feature/playlist/LocalMusicManagementView.kt:96-109`** · `other`

  问题：本地音乐页进入多选模式后未注册 BackHandler，系统返回键会被 PlaylistScreen 的 “BackHandler(enabled = showLocalMusic)”（PlaylistScreen.kt 152-154行）接管，直接退出本地音乐视图回到曲库，而不是先取消多选。证据：本文件第96-109行使用 SongSelectionController 管理多选/搜索，但全文件无 BackHandler；对比 PlaylistDetailView(PlaylistScreen.kt 516行)/AlbumDetailScreen(127行)/ArtistDetailScreen(112行) 均注册了 “BackHandler(enabled=selection.isSelectMode){exitSelectMode()}”。影响：多选时返回键行为与其它列表页不一致，选中状态被丢弃。建议：增加 “BackHandler(enabled = selection.isSelectMode) { selection.exitSelectMode() }”，并注意与 showLocalMusic 的返回优先级。

- **`feature/playlist/src/main/java/cn/com/dcsgo/mihx/feature/playlist/PlaylistScreen.kt:166-172`** · `bug`

  问题（待确认）：打开歌曲详情时未先清空上一首的 songInfo，理论上若在 songInfo 已加载后又切到另一首，会短暂用新歌标题配旧歌元数据。证据：第166-172行 LaunchedEffect(songForInfo) 仅执行 “songInfo = loadSongInfoSafely(...)”，加载前未置 songInfo = null；对比 EmotionLibraryView 第364-368行、NowPlayingSurface 第65-70行均在加载前先重置。影响：详情弹窗可能出现标题/元数据错配的瞬时脏显示（当前 UI 需先关闭再打开不同歌曲，实际较难触发，故标待确认）。建议：加载前先 songInfo = null，与 EmotionLibraryView/NowPlayingSurface 实现保持一致。

### feature/user + settings + lyrics（7 条）

- **`feature/user/src/main/java/cn/com/dcsgo/mihx/feature/user/MoodSlotEditDialog.kt:308-312`** · `maintainability`

  rememberTimePickerState 硬编码 is24Hour = true（第311行），但同处注释与文档声称『存储统一分钟数，展示跟随系统；默认 24h 制』。系统为 12 小时制时仍强制以 24 小时制显示，与设计描述不一致，易误导。建议用 DateFormat.is24HourFormat(context) 或从 LocalConfiguration 读取实际设置。

- **`feature/user/src/main/java/cn/com/dcsgo/mihx/feature/user/MoodTimeSlotScreen.kt:318-322`** · `maintainability`

  MoodTimeSlotScreen 声明了 showToast: (String) -> Unit 参数并在 MoodTimeSlotRoute 中透传，但函数体内从未调用该 lambda，属死参数；调用方（app 层）仍需提供它。建议移除该参数或实际用于操作提示，减少接口误导。

- **`feature/user/src/main/java/cn/com/dcsgo/mihx/feature/user/PlaybackStatsComponents.kt:316`** · `performance`

  WeekBarChart 在组合体内每次重组都调用 LocalDate.now()（第316行）判断『今天』高亮。虽单次开销小，但在组合阶段做非幂等的时间读取，跨天不会自动刷新，且时间读取属于副作用式取值。建议用 remember/derivedStateOf 缓存当天日期，或由上层以可观察状态传入当天日期。

- **`feature/user/src/main/java/cn/com/dcsgo/mihx/feature/user/VersionComparisonScreen.kt:76-85`** · `bug`

  版本元数据经 loadSongInfoSafely 加载，失败时该函数内部吞掉异常并返回 null。FilePathCard 第 85-87 行对缺失项恒显示『路径加载中…』，无失败/重试提示，用户会一直等待；VersionManagementScreen 的信息弹窗也只在 songInfo 非空时显示（第207行 if infoSong!=null && currentSongInfo!=null），加载失败时点击『查看歌曲详情』无任何反应且无提示。建议增加加载失败态与重试入口。

- **`feature/user/src/main/java/cn/com/dcsgo/mihx/feature/user/VersionComparisonScreen.kt:87-102`** · `bug`

  referenceIndex 用 remember(comparison) 初始化（第102行），而 comparison 由 remember(songs, versionInfos) 计算；进入页面后 LaunchedEffect(songs) 异步加载各版本 SongInfo 回填 versionInfos，comparison 内容变化（如 bitRate/fileSize 单元格）→ 生成不相等的 comparison → remember(comparison) 重新初始化为 recommendedIndex。若用户在元数据加载完成前手动把非推荐版本设为基准，选择会被静默重置回推荐版本，造成对比基准跳动。建议把 referenceIndex 初始化与 comparison 解耦（仅在 songs 变化时重置），或用独立状态保留用户手动选择。

- **`feature/user/src/main/java/cn/com/dcsgo/mihx/feature/user/VersionManagementScreen.kt:138-155`** · `maintainability`

  第138-145行 `val displayGroups by remember(versionGroups, searchQuery) { derivedStateOf { ... } }` 把 derivedStateOf 包在 remember(keys) 里：keys 变化时重建 derivedStateOf，等价于每次重新计算，未起到 derivedStateOf 的『依赖追踪/延迟』作用，反而多一层间接；第148-155行 currentGroupIndex 也是同样写法。功能正确但属误导性写法，建议仅用 derivedStateOf（不加带依赖的 remember）或改用普通 remember。

- **`feature/user/src/main/java/cn/com/dcsgo/mihx/feature/user/VersionManagementScreen.kt:170-213`** · `bug`

  songInfo 仅在 LaunchedEffect(songForInfo) 成功时赋值，未在 songForInfo 变化/置空时先清空（第170-177行）；而 SongInfoDialog 的显示条件是 `infoSong != null && currentSongInfo != null`（第207行）。正常流程下弹窗关闭会把两者置 null，但该耦合依赖调用顺序，若后续改动去掉置空或出现旧值残留，将用『新歌曲对象 + 旧 SongInfo』渲染详情（待确认是否存在可复现路径）。建议在 LaunchedEffect 开头先 songInfo = null，或以 songId 校验 info 归属。

### app + 构建配置（9 条）

- **`app/src/main/AndroidManifest.xml:17-26`** · `security`

  问题：application 设置了 allowBackup="true"。证据：第 18 行 allowBackup="true"，配合 backup_rules.xml/data_extraction_rules.xml 已排除 melody.db、播放/续播瞬态与封面缓存，但 player_settings/mood_time_slot/emotion_failures 等 DataStore 会被云备份与设备迁移。影响：用户偏好与情绪失败记录（含 songId、失败原因）会随备份离开设备，若对隐私敏感的合规场景需评估；因曲库 DB 已排除，敏感度较低。待确认是否满足隐私合规要求。建议：评估是否需要将 emotion_failures 等含业务数据的 DataStore 也从云备份中排除（device-transfer 可保留），或在隐私政策中说明备份范围。

- **`app/src/main/java/cn/com/dcsgo/mihx/MelodyApplication.kt:55-64`** · `bug`

  问题：自定义未捕获异常处理器在默认 handler 为 null 时会吞掉异常、进程不退出。证据：installUncaughtExceptionHandler() 仅 `defaultHandler?.uncaughtException(...)`；若 Thread.getDefaultUncaughtExceptionHandler() 返回 null，finally 里不会重新抛出，异常被记录后丢失。影响：进程可能在异常后处于不一致状态继续运行，掩盖崩溃、增加后续疑难问题。待确认：Android 运行期通常由 ActivityThread 设置 KillApplicationHandler，此处多为非 null，但在极早期或某些运行环境可能为 null。建议：`val h = defaultHandler; if (h != null) h.uncaughtException(...) else throw throwable`（或调用 System.exit/Process.killProcess 兜底）。

- **`app/src/main/java/cn/com/dcsgo/mihx/app/AppNavHost.kt:110-182`** · `performance`

  问题：NowPlayingSurface 的 homeActions 用 remember 缓存，但 key 中包含易变的方法引用/lambda 参数，稳定性依赖调用方。证据：AppRoot 传入的 showToast=toastHost::showToast、onShowQueue={ showQueueSheet=true } 等在 AppRoot 每次重组可能产生新实例，使 remember 失效重建 Actions，削弱 @Stable 跳过重组的收益（NowPlayingSurface.kt:110-182）。影响：播放页在位置刷新等高频重组下，Route 边界可能仍无法跳过，造成多余重组。建议：在 AppRoot 用 remember/方法引用稳定化回调（如 rememberUpdatedState 或在稳定容器里持有），确保传入引用不变。

- **`app/src/main/java/cn/com/dcsgo/mihx/app/AppNavHost.kt:176-181`** · `bug`

  问题：错误提示用 LaunchedEffect(uiState.errorMessage) 触发，但连续两次相同错误文本不会重新触发。证据：第 176-181 行 `LaunchedEffect(uiState.errorMessage) { uiState.errorMessage?.let { toastHost.showToast(it); playerViewModel.clearError() } }`。影响：若先弹“未找到音乐文件”，用户再触发出完全相同文案的错误时，因 State 值未变化 LaunchedEffect 不会再次执行，用户看不到第二次反馈（clearError 会先置 null 再置同值，通常可解，但若两次错误在同一帧内连续置同值仍有漏出风险）。待确认。建议：改用带自增 id/时间戳的错误事件对象作为 key，或一次性事件 Channel/SharedFlow。

- **`app/src/main/java/cn/com/dcsgo/mihx/app/AppNavHost.kt:439-452`** · `performance`

  问题：播放统计快照在 produceState 中连续调用 load+refresh，无缓存时会重复查询两次 DB。证据：第 442-451 行先 `playerViewModel.loadPlaybackStatsSnapshot()` 再 `refreshPlaybackStatsSnapshot()`；loadPlaybackStatsSnapshot 内部为 `cachedStatsSnapshot ?: refreshPlaybackStatsSnapshot()`（PlayerViewModel.kt:298-299）。影响：首次无缓存时，load 已经触发了一次 DB 全量快照查询，紧接着的 refresh 又查一次，USER/播放统计/TOP 榜三处路由（第 696-707、725-731 行）重复该模式，切页时多余的一次 Room 查询。建议：判断缓存是否为空再决定是否 refresh，或提供单一 suspend API 返回是否命中缓存。

- **`app/src/main/java/cn/com/dcsgo/mihx/app/AppRoot.kt:125-127`** · `performance`

  问题：全库分组在组合线程同步执行。证据：`sharedLibrarySongs = remember(uiState.songs) { flatGroupedSongs(uiState, playerViewModel) }`，flatGroupedSongs 内部 playerViewModel.getGroupedSongs(...).flatten() 是同步 CPU 分组+排序（见 AppRouteStateMappers.kt:35-38）。影响：在 1100+ 首曲库首次组合或曲库变化（如导入）时，会在主线程同步完成 O(n log n) 计算，可能造成一帧卡顿/Jank。已由 remember 缓解重复计算，但首次与曲库变更仍为同步。建议：将分组结果放入 ViewModel 的 StateFlow（后台 Dispatchers.Default 计算后推送），UI 仅 collect，避免组合线程做重计算。

- **`app/src/main/java/cn/com/dcsgo/mihx/app/AppRoot.kt:235-252`** · `maintainability`

  问题：AppRoot 是 548 行的巨型 composable，且存在多层嵌套 CompositionLocalProvider 与缩进错位坏味道。证据：第 226-252 行连续三层 MusicplayerTheme→CompositionLocalProvider(LocalPlaybackPanelTokens)→CompositionLocalProvider(LocalEmotionCorrectionController)→Box，内层代码缩进与外层花括号不对齐（第 253 行 Box 起缩进阶梯错乱，末尾第 517-519 行连续三个 `}` 对齐错误）。影响：可读性差、易在改动时误改嵌套层级、状态与副作用（权限、Toast、抽屉、皮肤持久化）全部耦合在单一函数，后续维护/测试成本高。建议：按职责拆分（权限/皮肤持久化/抽屉编排/主题提供各抽成独立 composable 或 hook），并统一缩进。

- **`buildSrc/src/main/kotlin/cn/com/dcsgo/mihx/verify/ProductArchitectureVerification.kt:344-347`** · `maintainability`

  问题：架构门禁规则为近 780 行的单一函数，且存在依赖运算符优先级的易读错表达式。证据：rules() 从第 29 行一直延伸到第 755 行；第 344-347 行 `if (settingsScreen.exists() && !...contains("蓝牙播放监听") || settingsScreen.exists() && !...contains("申请蓝牙权限"))` 依赖 && 高于 || 才成立，语义等价于 exists && (!A || !B)，但阅读易误解。影响：规则体庞大、可读性与可维护性差，新增规则时容易引入优先级/短路错误，且缺分支测试（该条件未单测覆盖）。建议：按规则主题拆成多个私有函数；对第 344-347 行显式加括号 `settingsScreen.exists() && (!A || !B)` 并为该规则补测试。

- **`player/src/main/AndroidManifest.xml:5-12`** · `security`

  问题（补充确认，虽在 :player 模块但影响全局安全）：AppMediaSessionService 的 exported="false"。证据：player/src/main/AndroidManifest.xml 第 7 行 exported="false"，foregroundServiceType="mediaPlayback"。影响：从安全角度这是正确的（外部应用无法直接绑定/拉起服务，规避越权调用）；但 Media3 MediaSessionService 若需被车机/Android Auto 等外部 MediaBrowser 绑定，exported=false 会阻断这些外部媒体浏览入口（应用内 MediaController 通过同进程绑定不受影响）。待确认产品是否需要 Android Auto/外部车机浏览；若需要应改为 exported=true 并配合 intent-filter/权限约束。建议：保持当前设置并确认无外部媒体浏览需求即可；如需则开启导出并做访问约束。

## 五、安全面专项

security 类别共 4 条，结论：**未发现明文密钥、命令注入、严重越权**；需重点关注构建签名回退。

| 位置 | 严重度 | 摘要 |
|---|---|---|
| `app/build.gradle.kts:54-74` | 中危 | 问题：release 构建的签名在缺少 keystore.properties 时默认回退到 debug 签名 |
| `app/src/main/AndroidManifest.xml:17-26` | 低危 | 问题：application 设置了 allowBackup="true" |
| `data/src/main/java/cn/com/dcsgo/mihx/data/util/AlbumArtProvider.kt:74-79` | 低危 | `fileOf()` 用 `File(cacheDir(ctx), segments[1])` 直接由 URI 路径段拼文件，未做 canonical 路径校验（对比 `legac… |
| `player/src/main/AndroidManifest.xml:5-12` | 低危 | 问题（补充确认，虽在 :player 模块但影响全局安全）：AppMediaSessionService 的 exported="false" |

> 上表为安全主题索引；完整描述见上文对应 severity 章节中同一位置的条目。

补充：`player/AndroidManifest.xml` 中 `AppMediaSessionService exported="false"` 从安全角度是正确设置（防外部越权调用）；仅提示若将来需支持 Android Auto/外部车机 MediaBrowser 绑定需再评估导出策略。

## 六、覆盖范围与未审项

- **preview 结果**：总文件 713，可审（reviewable）476，排除（excluded）237。排除原因：openwiki 45（按用户要求）、二进制 37、不支持扩展名 40、默认路径 115。
- **代码文件**：`.kt` 310 / `.kts` 18 / `.java` 3 / `.py` 12，共约 343 个源码文件；均由 6 个子代理逐文件通读（连同测试与构建脚本，子代理累计审阅约 402 个文件）。
- **未逐条审查**：资源 XML 布局/values（74）、JSON 配置（20）、HTML 设计原型（13）、图片等二进制（37）——属非代码或低风险资产，按“代码审查”目标未逐条审。
- **跳过明细**：`feature/playlist+player+home` 跳过 29 个 `src/test` 单测、`player+core` 跳过 26 个 `src/test` 单测（非本次生产代码审查重点）；`feature/user` 的 3 个模块无手写 AndroidManifest.xml（仅 build 合并产物）。

### 各模块覆盖文件数

| 模块 | 审阅文件数 | 跳过 | findings |
|---|---|---|---|
| data 数据层 | 72 | 0 | 10 |
| domain + core/model + tools 脚本 | 114 | 0 | 14 |
| player 引擎 + core/ui + common + skin | 61 | 26 | 12 |
| feature/playlist + player + home | 58 | 29 | 7 |
| feature/user + settings + lyrics | 34 | 3 | 9 |
| app + 构建配置 | 63 | 0 | 11 |

## 附：说明

- 标注“待确认”的条目为需运行期/实机复测才能最终定性的项，报告中已逐条注明推断依据。
- 完整结构化问题清单（机器可读）：`tmp/review/all_findings.json`（临时目录，已随 `tmp/` 被 git 忽略，未入库）。
- 本报告仅为审查结论，未对任何源码进行修改。

