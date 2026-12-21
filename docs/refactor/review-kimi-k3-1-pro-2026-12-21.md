# 全项目代码审查报告

- 审查日期：2026-12-21
- 审查基线：`053ea45`（`main`）
- 审查角色：Android 应用开发 / 播放内核 / 数据一致性 / 构建与工具链
- 审查方式：全模块静态代码审查、跨模块调用链复核、现有测试审查、当前环境可执行验证
- 明确排除：`openwiki/` 及其全部文件
- 文档使用原则：其他文档只用于理解背景，所有结论以当前源码、配置和测试为准

## 1. 审查范围与结论摘要

本次覆盖 `app`、`core:model`、`core:common`、`core:skin`、`core:ui`、`domain`、`data`、`player`、六个 `feature` 模块、`benchmark`、`buildSrc`、Gradle/CI 配置及五个 Python 工具。仓库当前共有 315 个主源码 Kotlin 文件、116 个测试源码 Kotlin 文件、4 个 app AndroidTest 文件和 5 个 Python 工具文件；审查覆盖了这些模块的实现和测试，不以文档描述替代代码判断。

总体评价：项目已经具备较清晰的模块拆分，队列规划、随机策略、恢复协调、情绪计算等纯业务逻辑也有较多 JVM 测试；Media3、Room、DataStore、WorkManager、Compose 窄流等技术的使用方向基本合理。当前主要风险不在单点算法，而在跨层契约：

1. **播放期任务的所有权错误**：Service 可以活着，业务监听、睡眠定时、统计和自动补队列却随 Activity 级 ViewModel 销毁。
2. **持久化缺少统一事务/单写者**：Room 多表、Room 与 DataStore、文件与数据库之间存在可交错的部分提交。
3. **队列身份模型不一致**：队列允许重复歌曲，但同步、删除、恢复仍大量只使用 `songId`。
4. **异步结果被当成同步成功**：未连接、未落盘、仅入队或返回 `false` 时，UI 仍可能显示播放中或提示成功。
5. **UI 手工维护多份快照**：统计、秒切、情绪和时段随机池依赖分散的刷新时机，容易长期陈旧。
6. **离线模型工具与生产算法漂移**：Python 工具没有复现当前 v5 人声补偿，诊断和锚点优化可能偏离 App 实际行为。

优先级最高的四项是：

- 临时 SAF/Provider 异常会被当成文件缺失，进而删除持久化曲库及统计数据（R-01）。
- Activity 退出后 Service 虽可继续播放，但睡眠定时、统计、补队列等关键业务停止（R-02）。
- 播放事件与 lifetime 累计存在确定的双计、漏计和部分提交窗口（R-03）。
- legacy 播放状态在特定初始化顺序下会被提前清除，造成队列或无限播放历史丢失（R-04）。

严重度定义：

- **严重**：可造成持久数据丢失、核心播放能力大面积失效或不可逆统计污染。
- **高**：核心功能在合理用户路径下错误，或构建/模型链路可能产生错误制品。
- **中**：明确边界、并发、兼容性或状态一致性问题，通常需要特定操作时序触发。
- **低**：局部体验、可维护性、可访问性或防御性契约问题。

---

## 2. 严重问题

### R-01｜严重｜任意 SAF 打开异常都会被当成“文件缺失”，随后永久清理歌曲及关联数据

**证据**

- `data/src/main/java/cn/com/dcsgo/mihx/data/repository/SongFileOps.kt:18-25`
- `data/src/main/java/cn/com/dcsgo/mihx/data/repository/MusicRepository.kt:845-867`
- `data/src/main/java/cn/com/dcsgo/mihx/data/repository/MusicRepository.kt:1110-1121`

`fileExists()` 对 `SecurityException`、一般 I/O、Provider 暂时不可用以及空 descriptor 都返回 `false`。`validateAndCleanupLocalFiles()` 随后把这些歌曲加入 `missingIds`，从歌曲和歌单中删除，并清理播放统计、播放事件、秒切和情绪结果。

**影响**

一次临时授权、存储或 DocumentsProvider 故障即可造成应用内持久数据丢失。物理音频未必被删除，但历史统计和情绪数据不能靠重新扫描自动恢复；结果还把“校验失败”误报成“缺失数量”。

**建议**

将结果建模为 `Exists / Missing / CheckFailed`：只有明确的文件不存在证据才能进入删除路径；权限和一般 I/O 异常应跳过或中止本次清理。增加 `SecurityException`、`IOException`、Provider 异常和空 descriptor 的故障注入测试，并断言任何异常校验都不会删除数据。

### R-02｜严重｜后台播放仍由 Activity 级 ViewModel 承担业务事件，退出 Activity 后关键能力停止

**证据**

- `feature/player/src/main/java/cn/com/dcsgo/mihx/feature/player/PlayerLifecycleFacade.kt:23-30`
- `feature/player/src/main/java/cn/com/dcsgo/mihx/feature/player/PlayerRuntime.kt:1079-1084`
- `feature/player/src/main/java/cn/com/dcsgo/mihx/feature/player/PlayerSleepTimerCoordinator.kt:100-136`
- `player/src/main/java/cn/com/dcsgo/mihx/player/PlaybackController.kt:137-176`
- `player/src/main/java/cn/com/dcsgo/mihx/player/AppMediaSessionService.kt:105-133`

`PlayerViewModel.onCleared()` 会释放 MediaController、时长跟踪器、进度 ticker 和蓝牙监听；Service 自己的 `Player.Listener` 只记录日志。Service/ExoPlayer 可以继续播放，但业务事件并没有转移到服务侧。

**影响**

Activity 真正结束而播放继续时：

- 睡眠定时到点无人暂停，“播完最后一曲”状态也无法可靠完成；
- 无限随机和探索播放不再按原逻辑补歌、结算和投票；
- 跨歌曲的播放统计、秒切判定和周期快照保存停止；
- 蓝牙专属业务监听被释放。

标准通知按钮仍可工作，因此该问题容易被“后台还能播放”掩盖。

**建议**

建立 Service/应用级 `PlaybackSessionCoordinator`，拥有播放事件、时长统计、睡眠定时、自动补队列和播放期自动保存；ViewModel 只订阅状态并发送命令。不要简单删除 `release()`，否则会转而持有旧 ViewModel 并产生泄漏。

### R-03｜严重｜播放事件与 lifetime 累计无事务，首次初始化与新增播放交错会双计、漏计

**证据**

- `data/src/main/java/cn/com/dcsgo/mihx/data/repository/PlayStatsRepository.kt:122-147`
- `data/src/main/java/cn/com/dcsgo/mihx/data/repository/ListeningFootprintRepository.kt:74-121`
- `data/src/main/java/cn/com/dcsgo/mihx/data/local/dao/MelodyDao.kt:179-193`

正常路径先插入 `playback_events`，再独立查询和更新 `listening_lifetime`，没有同一个 Room 事务。两个确定的交错为：

1. 初始化读到 lifetime 为空并计算旧总和；另一播放插入新事件但仍看到 lifetime 为空而跳过增量；初始化随后写回旧总和，新事件永久漏计。
2. 新事件先插入；初始化求和已包含该事件并写入 lifetime；新播放随后看到 lifetime 已存在，再加一次，同一事件双计。

已有 lifetime 时，进程崩溃或取消发生在“插事件”和“加 lifetime”之间，也会永久少计。

**建议**

通过 `MelodyDatabase.withTransaction` 包裹事件写入、lifetime 初始化/增量和必要结算；`ensureInitializedAndSettle()` 也必须参与同一事务边界。补充初始化与播放写入全交错、写入中途取消和崩溃恢复测试。

### R-04｜严重｜legacy 播放状态迁移存在两条数据丢失路径

**证据**

- `player/src/main/java/cn/com/dcsgo/mihx/player/PlaybackStateStore.kt:107-149`
- `player/src/main/java/cn/com/dcsgo/mihx/player/PlaybackStateStore.kt:201-213`
- `player/src/main/java/cn/com/dcsgo/mihx/player/PlaybackStateStore.kt:307-315`

路径 A：DataStore 尚无队列、legacy 有队列时，若先发生“空队列 + currentSongId”保存，代码只检查 DataStore 的 `existingQueueJson`，写入空队列后清除 legacy，原队列可能退化为单曲。

路径 B：服务快照先于完整恢复执行时，只搬入 legacy 队列，不迁移 `IS_INFINITE_PLAY` 和 `INFINITE_PLAYED_IDS`，随后仍清除 legacy，无限播放标记和已播历史丢失。

**建议**

在同一 DataStore 事务中读取并迁移 legacy 队列、无限播放标记、已播 ID、当前歌曲和位置；只有所有键都确认迁移后才清理 legacy。补充“快照先于恢复”“空保存先于恢复”及并发写入顺序测试。

---

## 3. 高优先级问题

### R-05｜高｜启动设置读取异常会跳过整个播放器初始化

- **证据**：`feature/player/src/main/java/cn/com/dcsgo/mihx/feature/player/PlayerRuntime.kt:595-631`。
- **问题**：任一设置 `first()` 或 `sleepTimerCoordinator.restore()` 抛出非取消异常，都发生在 `startupFacade.start()` 之前，外层没有降级处理。
- **影响**：服务启动、MediaController 连接、曲库加载和快照恢复全部被跳过；默认 `viewModelScope` 下还可能导致进程终止，初始 `isLoading` 也没有失败兜底。
- **建议**：非关键设置分别读取并回退默认值，`CancellationException` 继续抛出；无论设置是否成功都继续基本启动，完全失败时展示可重试错误态。

### R-06｜高｜启动恢复结果可覆盖用户刚选择的新队列

- **证据**：`feature/player/src/main/java/cn/com/dcsgo/mihx/feature/player/PlayerPersistenceGraph.kt:162-195`；`feature/player/src/main/java/cn/com/dcsgo/mihx/feature/player/PlayerPersistenceFacade.kt:95-130`。
- **问题**：恢复读取和 controller 连接期间，用户已可点歌；恢复结果到达后无条件覆盖 `playQueue`、无限/探索状态，live-session 分支还可能写回旧 `currentSong`。
- **影响**：controller 播放新歌，UI 和后续队列操作却基于旧快照，随后还可能把错误状态持久化。
- **建议**：引入会话代际；恢复开始时记录代际，用户点歌、替换或清空队列会推进代际，应用恢复前丢弃过期结果。live-session 当前歌曲始终以最新 controller 状态为准。

### R-07｜高｜MediaController 初次连接失败后没有生产重连路径

- **证据**：`player/src/main/java/cn/com/dcsgo/mihx/player/PlaybackController.kt:202-263`、`player/src/main/java/cn/com/dcsgo/mihx/player/PlaybackController.kt:619-630`；`feature/player/src/main/java/cn/com/dcsgo/mihx/feature/player/PlayerRuntime.kt:583-589`。
- **问题**：失败回调只清空 pending actions 并提示错误；之后播放操作只会再次排队，没有再次 `connect()` 的路径。
- **影响**：暂时性绑定失败在本次 Runtime 生命周期内不可恢复，“请稍后重试”实际无效，恢复队列也可能永久等待。
- **建议**：暴露明确连接状态和用户重试入口；重试建立新 future，并采用有界退避。失败后不要继续向没有消费者的 pending 队列积压动作。

### R-08｜高｜队列命令仅排队或失败，仍立即记为播放并增加统计

- **证据**：`domain/src/main/java/cn/com/dcsgo/mihx/domain/playback/PlaybackSessionCoordinator.kt:102-114`；`player/src/main/java/cn/com/dcsgo/mihx/player/PlaybackController.kt:305-349`、`410-426`；`player/src/main/java/cn/com/dcsgo/mihx/player/PlayDurationTracker.kt:102-120`。
- **问题**：`startQueuePlayback()` 丢弃 `controller.playQueue()` 的执行结果，无论已执行、等待连接还是快速路径失败，都启动 tracker 并返回 `isPlaying=true`。
- **影响**：没有声音也会显示播放中，原始播放次数增加，等待连接时间被计入播放时长，最终可能生成虚假播放会话和探索投票。
- **建议**：让命令返回 `EXECUTED / QUEUED / FAILED`；只有真实起播回调后才启动 tracker 和播放态，终止性失败必须回滚乐观状态。`playSingle()` 已透传 Boolean，可作为修复参照。

### R-09｜高｜`REPEAT_MODE_OFF` 单曲自然结束缺少可靠结算，且破坏“播完最后一曲”

- **证据**：`player/src/main/java/cn/com/dcsgo/mihx/player/PlaybackController.kt:93-103`、`173-176`、`480-490`；`player/src/main/java/cn/com/dcsgo/mihx/player/PlayerFactory.kt:96`。
- **问题**：尾曲结算依赖 `PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM`，但播放器设置 `pauseAtEndOfMediaItems=false`；`STATE_ENDED` 只调用 `onPlaybackEnded()`，没有调用承载单曲结算的 `onMediaItemEnded`。
- **影响**：有效播放、秒切和播放事件可能延迟到以后切歌或释放才处理；重播沿用旧会话，睡眠定时收不到自然结束事件。
- **建议**：在 `STATE_ENDED + REPEAT_MODE_OFF + 无下一项` 路径执行一次结算，再通知播放结束；用事件序号或会话 ID 保证 exactly-once，避免与其他尾曲分支重复。

### R-10｜高｜删除歌曲运行在 Composition 协程中，配置变更可把流程取消在中段

- **证据**：`app/src/main/java/cn/com/dcsgo/mihx/app/AppRoot.kt:89-90`、`172-180`；`data/src/main/java/cn/com/dcsgo/mihx/data/repository/MusicRepository.kt:765-805`；`feature/player/src/main/java/cn/com/dcsgo/mihx/feature/player/PlayerSongDeletionFacade.kt:12-21`。
- **问题**：`rememberCoroutineScope()` 启动删除；文件和仓库内存已改变后，旋转或退出可取消关联清理、通知及播放队列回调。
- **影响**：物理文件、Room、内存曲库、关联统计和播放队列可能部分一致；旧 Runtime 仍可能显示或播放已删除歌曲。
- **建议**：业务删除放入 ViewModel/仓库级作用域；文件一旦删除，后续提交与通知进入明确不可取消的收尾区段。数据库关联清理使用事务，UI 只消费生命周期感知结果。

### R-11｜高｜文件校验和去重移除曲库记录后，没有协调播放队列

- **证据**：`feature/player/src/main/java/cn/com/dcsgo/mihx/feature/player/PlayerRuntime.kt:809-889`；`data/src/main/java/cn/com/dcsgo/mihx/data/repository/MusicRepository.kt:845-866`、`947-973`；`feature/player/src/main/java/cn/com/dcsgo/mihx/feature/player/PlayerLibraryFacade.kt:58-84`。
- **问题**：Runtime 保存 `removedSongIds`，歌曲变化回调只刷新曲库/歌单，不处理 `playQueue`、当前歌曲、controller 和无限播放历史。
- **影响**：失效 ID 仍可被播放和持久化，形成幽灵队列项。
- **建议**：所有删歌来源统一进入批量删除协调器，同步业务队列、当前项、controller、统计关联和快照；去重当前项可映射到保留 ID，或执行明确删除策略。

### R-12｜高｜队列允许重复歌曲，但跨层身份仍只依赖 songId

- **证据**：`core/model/src/main/java/cn/com/dcsgo/mihx/core/model/PlayQueue.kt:105-114`、`215-220`；`domain/src/main/java/cn/com/dcsgo/mihx/domain/playback/ControllerPlaybackStateSynchronizer.kt:104-122`；`player/src/main/java/cn/com/dcsgo/mihx/player/PlaybackStateStore.kt:317-327`；`feature/player/src/main/java/cn/com/dcsgo/mihx/feature/player/PlayerSongDeletionFacade.kt:18-21`。
- **问题**：同 ID 副本切换时同步器保留旧索引或使用 `indexOfFirst()`；恢复快照也只保存歌曲 ID；物理删歌只移除第一个同 ID 副本。
- **影响**：当前项高亮、删除、插下一首和恢复索引可指向错误副本；删歌后仍保留指向已删除文件的队列项，甚至可能立即再次选择剩余副本。
- **建议**：引入稳定的 `queueItemId`，song ID 只表示曲库身份；controller 快照携带队列项实例或 occurrence，物理删歌使用“一次移除该 ID 所有副本”的专用规划。

### R-13｜高｜对当前歌曲执行单曲“下一首播放”会改变当前歌曲

- **证据**：`core/model/src/main/java/cn/com/dcsgo/mihx/core/model/PlayQueue.kt:126-167`；`feature/player/src/main/java/cn/com/dcsgo/mihx/feature/player/PlayerQueueFacade.kt:99-137`。
- **复现逻辑**：队列 `[A,B]`、当前 A，对 A 调用 `addSongAsNext(A)`：删除 A 后索引 0 已指向 B，再把 A 插到 B 后，返回 `[B,A]`、`currentIndex=0`。
- **影响**：业务当前歌曲、controller 当前项和队列索引分裂；全量重建时可能从 B 开始并复用 A 的进度。
- **建议**：目标就是当前歌曲时直接无操作，与批量版本保留当前锚点的语义一致；补充精确回归测试。

### R-14｜高｜歌单持久顺序被二次版本分组破坏，拖拽会把错误顺序写回

- **证据**：`app/src/main/java/cn/com/dcsgo/mihx/app/AppRouteStateMappers.kt:72-75`；`feature/playlist/src/main/java/cn/com/dcsgo/mihx/feature/playlist/PlaylistScreen.kt:489-495`、`523-536`。
- **问题**：歌单 `[A1,B,A2]` 会先按版本组展平成 `[A1,A2,B]`，不再保持持久顺序。
- **影响**：展示、点歌上下文、“从尾播放”均与保存顺序不符；用户拖拽一次会把重排后的顺序永久写回。
- **建议**：歌单详情直接采用 `getSongsByPlaylist()` 的持久顺序，版本分组只用于明确需要分组的页面；补交错版本组和拖拽持久化测试。

### R-15｜高｜Python 工具没有应用 v5 人声补偿，离线结论不代表 App 实际行为

- **证据**：`core/model/src/main/java/cn/com/dcsgo/mihx/core/model/VocalCalibration.kt:51-69`；`tools/emotion_diag.py:154-186`、`318-324`；`tools/anchor_opt.py:92-116`；`tools/anchor_fit.py:75-100`；`tools/emotion_sim.py:360-415`。
- **问题**：App 对 `vocalScore <= 0.010` 的歌曲在投票前给 valence 加 `0.091`；Python 查询未读取 `vocalScore`，直接使用原始曲线和当前 v5 锚点。
- **影响**：器乐组的最近锚点、top1、稳定率、用户纠正识别和优化目标都可能与 App 不同；错误诊断还可能反向污染生产锚点。
- **建议**：所有离线入口统一复现生产补偿，区分原始输出与补偿后投票口径；添加 Kotlin/Python 共用 golden fixtures，覆盖 null、阈值等值、器乐、人声和混合模型版本。

### R-16｜高（构建供应链）｜AAPT2 可执行构建组件被依赖验证规则整体豁免

- **证据**：`gradle/verification-metadata.xml:6-10`，同时元数据包含实际 AGP AAPT2 组件。
- **问题**：`<trust file="aapt2-.*[.]jar" regex="true" .../>` 不只匹配 IDE sources，也匹配 AGP 使用的平台 AAPT2 JAR；已有 SHA-256 条目不能抵消显式信任豁免。
- **影响**：同名但被替换的构建工具可绕过项目自己的完整性校验，影响 debug/release 构建供应链。
- **建议**：删除通配信任，分别维护 Linux/Windows/macOS AAPT2 产物的 SHA-256；IDE 专用豁免必须限制到明确用途和坐标。

---

## 4. 中优先级问题

### 4.1 播放服务、状态机与并发

| 编号 | 位置与问题 | 影响及最小修复方向 |
|---|---|---|
| R-17 | `player/src/main/java/cn/com/dcsgo/mihx/player/AppMediaSessionService.kt:60-69`、`141-156`：`onDestroy` 最终快照只提交到进程级协程。 | 服务销毁后进程可回收，最后位置和来源不一定落盘。常规保存保持异步，销毁路径增加可等待、有超时的 flush；不能仅靠 application scope 承诺退出落盘。 |
| R-18 | 同上 `72-75`、`147-155`：`onTaskRemoved` 保存快照同时 `recordCurrentSource()` 清除来源。 | 划任务后服务仍播放，后续歌曲不再更新歌单续播。拆分“保存位置”和“结束来源”，只在确定停止或 `onDestroy` 时 finalize。 |
| R-19 | `player/src/main/java/cn/com/dcsgo/mihx/player/PlaybackController.kt:137-161`；`feature/player/src/main/java/cn/com/dcsgo/mihx/feature/player/PlayerMediaEventFacade.kt:34-68`：手动 SEEK 与自然 AUTO 都进入歌曲结束。 | “播完最后一曲”等待期间手动切歌会立即暂停新歌。将 transition reason 传到 facade，只对自然结束/真正耗尽收尾。 |
| R-20 | `feature/player/src/main/java/cn/com/dcsgo/mihx/feature/player/PlayerSleepTimerCoordinator.kt:56-89`；`feature/player/src/main/java/cn/com/dcsgo/mihx/feature/player/PlayerRuntime.kt:1043-1050`：睡眠 start/cancel 可在两次设置写入间交错。 | 旧 start 可在 cancel 后恢复未来时间和 ticker，磁盘/UI/ticker 相反。串行化操作、首次挂起前使旧请求失效，设置原子写入。 |
| R-21 | `player/src/main/java/cn/com/dcsgo/mihx/player/PlayDurationTracker.kt:102-120`、`143-146`、`247-260`：播放时长使用 `System.currentTimeMillis()`。 | 系统时间前跳会计入巨大时长，后跳会漏计并影响有效播放和探索投票。间隔累计使用 `SystemClock.elapsedRealtime()`，日历字段继续使用墙上时钟。 |
| R-22 | `player/src/main/java/cn/com/dcsgo/mihx/player/PlayDurationTracker.kt:135-175`、`247-264`、`299-310`：暂停、停止、开始 seek 没有先累计最后一个 tick。 | 短会话可结算为 0，多次暂停累计误差。所有状态边界先执行线程安全 `accumulateUntil(now)`，再改变标志或清零。 |
| R-23 | `player/src/main/java/cn/com/dcsgo/mihx/player/BluetoothStateManager.kt:132-138`、`242-253`；`player/src/main/java/cn/com/dcsgo/mihx/player/BluetoothPlaybackCoordinator.kt:20-30`：任意 ACL 断开都清空 A2DP/HFP。 | 手表等无关设备断开可误暂停耳机音乐。按设备/profile 更新并重新查询 connectedDevices，不能清空全部状态。 |
| R-24 | `player/src/main/java/cn/com/dcsgo/mihx/player/BluetoothStateManager.kt:149-152`、`359-381`：`release()` 未复位 `receiverRegistered`，还清空回调。 | 同一实例关闭后无法再启用监控。release 幂等复位注册标志，重新 initialize 时重建 profile 和回调接线。 |
| R-25 | `player/src/main/java/cn/com/dcsgo/mihx/player/PlaybackController.kt:137-160`、`678-687`：两首窗口从索引 1 上一首到 0 被判为回绕。 | 无限播放会错误补队列并跳歌，而不是执行上一首。把导航方向纳入判定，修正目前固化错误预期的 wrap 测试。 |
| R-26 | `feature/player/src/main/java/cn/com/dcsgo/mihx/feature/player/PlayerPersistenceGraph.kt:49-69`、`118-147`：FIFO 仅存在于单个 graph。 | 旧 Runtime 排空写入可覆盖新 Runtime 恢复/保存。改为应用级共享单写者，或以快照代际拒绝旧写入。 |
| R-27 | `feature/player/src/main/java/cn/com/dcsgo/mihx/feature/player/PlayerRuntime.kt:576-580`；`feature/player/src/main/java/cn/com/dcsgo/mihx/feature/player/PlayerRandomQueueFacade.kt:257-337`：手动下一首与 Media3 回调可重叠补队列。 | 两者基于同一旧队列规划，后完成者可能覆盖先完成者。使用 single-flight/Mutex/actor，查询后重读最新状态并按代际提交。 |
| R-28 | `feature/player/src/main/java/cn/com/dcsgo/mihx/feature/player/PlayerSessionFacade.kt:97-104`；`feature/player/src/main/java/cn/com/dcsgo/mihx/feature/player/PlayerPlaybackSessionGraph.kt:48-52`：seek 后校正 `false→true` 不重启 ticker。 | UI 虽恢复播放态，进度和自动保存仍可能冻结。复用正常播放状态跃变处理，并同步 tracker。 |
| R-29 | `feature/home/src/main/java/cn/com/dcsgo/mihx/feature/home/HomeScreen.kt:395-420`；`player/src/main/java/cn/com/dcsgo/mihx/player/PlayDurationTracker.kt:253-260`、`299-310`：拖动中组件销毁无取消出口。 | ViewModel/tracker 仍存活但长期处于 seeking，歌曲播放却不计时。增加“不 seek 的取消拖动”API，在 `onDispose` 复位。 |
| R-30 | `feature/player/src/main/java/cn/com/dcsgo/mihx/feature/player/PlayerRandomQueueFacade.kt:261-299`：情绪池等于全库且历史覆盖全部时，历史不能重置，fallback 又要求池严格小于全库。 | 特定边界可能无法补出候选。情绪池等于 base pool 时采用普通无限随机的历史重置策略。 |

### 4.2 数据、迁移与文件处理

| 编号 | 位置与问题 | 影响及最小修复方向 |
|---|---|---|
| R-31 | `app/src/main/java/cn/com/dcsgo/mihx/app/AppRouteActionMappers.kt:36-38`、`110-112`、`124-126`、`143-145`：起播后才读取 `currentSong` 结算旧歌单来源。 | 新歌 B 被写成旧歌单 A 的续播位置，正确旧歌 A1 被覆盖。播放前捕获旧 ID，最好把“切队列 + 结算旧来源”合并成原子业务动作。 |
| R-32 | `data/src/main/java/cn/com/dcsgo/mihx/data/repository/SongEmotionsRepository.kt:231-238`：清除校准的“清空—读取—删行”非事务。 | 扫描新结果或新校准可在读取后写入，再被旧清除操作删除。整个操作使用 `withTransaction`，删除采用带当前状态条件的原子 SQL。 |
| R-33 | `data/src/main/java/cn/com/dcsgo/mihx/data/repository/RoomMusicLibraryDataSource.kt:57-94`；`data/src/main/java/cn/com/dcsgo/mihx/data/local/dao/MelodyDao.kt:417-493`：歌曲替换与歌手/专辑目录同步分属不同事务。 | 后者失败后目录长期陈旧，现有重启修复只覆盖特定全空情况。将歌曲、目录和保留清理纳入同一数据库事务。 |
| R-34 | `data/src/main/java/cn/com/dcsgo/mihx/data/repository/MusicRepository.kt:487-613`：导入多个 async 逐首改内存，只有全部成功才统一持久化。 | 单文件异常或取消会留下内存/Room 不一致和半首歌单。使用 supervisorScope 收集逐文件错误，明确“提交成功部分”或“整体回滚”，finally 统一收尾。 |
| R-35 | `MusicRepository.kt:800-802`、`1110-1121`；`data/src/main/java/cn/com/dcsgo/mihx/data/repository/EmotionFailureStore.kt:74-90`：删歌不清情绪失败 DataStore。 | 最高 ID 删除后重启可能复用 ID，新歌继承旧失败次数并被自动扫描排除。删除/校验/去重统一清理失败记录，启动清理孤儿项，并持久化单调 ID 高水位。 |
| R-36 | `data/src/main/java/cn/com/dcsgo/mihx/data/local/migration/MelodyMigrations.kt:205-225`；`core/model/src/main/java/cn/com/dcsgo/mihx/core/model/VocalCalibration.kt:51-56`：14→15 无条件把 v4 标成 v5。 | `vocalScore=null` 的旧曲线不补偿却使用 v5 锚点，补扫前词条/置信度不匹配。只迁移 vocalScore 非空行，空值行保留 v4 并等待补扫。 |
| R-37 | `data/src/main/java/cn/com/dcsgo/mihx/data/util/EmbeddedLyricsParser.kt:325-357`：SYLT 按“时间戳→文本”解析，且忽略时间单位。 | ID3v2.3 规范顺序是“文本→终止符→时间戳”；`0x01` 还是 MPEG 帧而非毫秒。规范文件会乱序、截断或时间错误；现有测试夹具共享错误契约。按规范重写并使用独立真实夹具。 |
| R-38 | `data/src/main/java/cn/com/dcsgo/mihx/data/repository/SongFileOps.kt:28-54`；`MusicRepository.kt:1015-1076`：空旧指纹在元数据未变化时提前返回，未写回当前指纹。 | 老库每次 Quick 校验都重复昂贵提取。将“初始化基线”和“文件变化”分开，指纹计算与持久化不能放在 `!changed` 早退之后。 |
| R-39 | `data/src/main/java/cn/com/dcsgo/mihx/data/util/AlbumArtExtractor.kt:185-189`、`243-265`、`329-335`：不检查 JPEG compress 结果，rename 失败后直接 copy 覆盖最终文件。 | 读者可看到半截缓存，进程中断后损坏文件被 `exists()` 长期命中。检查 compress，失败清理临时文件，不在回退路径直接覆盖正式缓存；异常路径统一 recycle Bitmap。 |
| R-40 | `data/src/main/java/cn/com/dcsgo/mihx/data/repository/WordPreferencesRepository.kt:36-60`：一次多词投票逐词执行独立语句。 | 取消/故障会只留下部分词条票，偏好产生偏差。一次歌曲结果的全部写入放入同一 Room 事务，保留 SQL 原子增量。 |
| R-41 | `data/src/main/java/cn/com/dcsgo/mihx/data/repository/MusicRepository.kt:265-295`：异步持久化失败只记录日志，没有 dirty、重试或 UI 错误状态。 | 内存已改而磁盘未改，重启后操作消失。关键写操作提供 suspend/Result；至少保留可重试快照并暴露保存失败状态。 |
| R-42 | `data/src/main/java/cn/com/dcsgo/mihx/data/repository/MusicRepository.kt:641-703`；`RoomMusicLibraryDataSource.kt:96-108`：歌单成员 API 不校验歌曲存在、重复 ID 或 reorder 排列约束。 | 内存计数与 Room 主键去重结果可不同，重启后歌单变化。仓储边界校验存在性、唯一性，reorder 输入必须是当前成员的完整排列。 |
| R-43 | `data/src/main/java/cn/com/dcsgo/mihx/data/util/SongPathResolver.kt:53-95`：SAF documentId 映射未限制 provider authority，也未 canonical 约束存储根。 | 第三方 Provider 的相似 ID 可能被误判为本机路径，导致错误去重/快扫。只对外部存储 Provider 映射，canonical 后验证根目录，URI 解码不要用表单 URLDecoder。 |

### 4.3 UI、统计与业务反馈

| 编号 | 位置与问题 | 影响及最小修复方向 |
|---|---|---|
| R-44 | `core/ui/src/main/java/cn/com/dcsgo/mihx/ui/lyrics/LyricsView.kt:91-107`；`core/model/src/main/java/cn/com/dcsgo/mihx/core/model/LyricLine.kt:44-57`：无时间戳歌词仍计算当前行。 | 所有 `timeMs=0` 行最终高亮最后一行并触发滚动。无时间戳时 currentIndex=-1，禁用过去行和自动滚动。 |
| R-45 | `LyricsView.kt:101-107`、`247-268`：自动滚动忽略顶部 spacer。 | LazyColumn 目标始终偏一项，第一行滚到 spacer；`scrollOffset=0` 也不是注释所称居中。索引使用 `currentLineIndex+1`，居中按视口计算。 |
| R-46 | `feature/playlist/src/main/java/cn/com/dcsgo/mihx/feature/playlist/SongSelectionController.kt:104-112`；`PlaylistScreen.kt:497-501`、`788-815`；`LocalMusicManagementView.kt:109-125`、`417-429`：多选计数基于全部 selectedIds，操作基于过滤后 selectedSongs。 | 搜索后显示已选 N 首，实际只操作子集甚至无响应。明确是否跨搜索保留选择，并让计数、按钮和实际操作使用同一数据源。 |
| R-47 | `player/src/main/java/cn/com/dcsgo/mihx/player/PlayDurationTracker.kt:195-220`；`feature/player/src/main/java/cn/com/dcsgo/mihx/feature/player/PlayerRuntime.kt:214-224`、`634-645`：自动秒切增删不刷新 StateFlow。 | 秒切页直到重启或其他刷新才更新。仓库改为可观察 Flow，或通过回调通知 Runtime 刷新。 |
| R-48 | `feature/player/src/main/java/cn/com/dcsgo/mihx/feature/player/PlayerLibraryFacade.kt:64-84`；`app/src/main/java/cn/com/dcsgo/mihx/app/AppNavHost.kt:704-714`、`864-904`：播放排序、统计页和榜单使用一次性/手工刷新快照。 | 页面内播放后计数、榜单和排序长期陈旧。改为 Room 可观察统计源，或按统计版本和前台恢复重查。 |
| R-49 | `feature/user/src/main/java/cn/com/dcsgo/mihx/feature/user/ListeningFootprintScreen.kt:80-98`；`AppNavHost.kt:722-737`：读取失败后 footprint 永远 null，loading 又等于 null。 | 永久加载，无错误/重试，空分支连返回头也不渲染。统一 Loading/Content/Error，头部不依赖成功数据。 |
| R-50 | `feature/player/src/main/java/cn/com/dcsgo/mihx/feature/player/PlayerRuntime.kt:809-889`；`feature/user/src/main/java/cn/com/dcsgo/mihx/feature/user/FileCheckScreen.kt:110-118`、`323-341`：校验/去重失败只写日志，旧结果保留。 | 用户把上次结果当成本次结果，确认框已关闭且无错误反馈。显式建模进行中、结果和错误，旧结果标注时间并允许重试。 |
| R-51 | `feature/user/src/main/java/cn/com/dcsgo/mihx/feature/user/ListeningFootprintScreen.kt:98-107`；`AppNavHost.kt:704-714`；`PlaybackStatsComponents.kt:316-323`：页面跨午夜/周/月不刷新日期和统计。 | “今天”、周范围和最大月份停留旧值。使用可注入统一时钟，在 STARTED 检测日期变化并重查。 |
| R-52 | `domain/src/main/java/cn/com/dcsgo/mihx/domain/playback/SongVersionComparer.kt:20-21`、`88-107`、`223-229`：无损判断主要依赖扩展名。 | ALAC 封装 `.m4a` 被误判有损，影响徽标和版本推荐。编码已知时以 `AudioQualityTier.isLossless(audioCodec)` 为准，仅未知时回退扩展名。 |
| R-53 | `app/src/main/java/cn/com/dcsgo/mihx/app/AppRoot.kt:150-166`；`feature/player/src/main/java/cn/com/dcsgo/mihx/feature/player/PlayerImportFacade.kt:25-43`；`MusicRepository.kt:451-457`、`520-533`：导入失败、全重复、空目录、无权限都压成 0。 | 异常后还会收到第二条“未找到音乐”提示，重复导入也被误报。改为密封结果，异常与普通计数回调只走一个通道；onResult 移到 catch 外且仅调用一次。 |
| R-54 | `feature/player/src/main/java/cn/com/dcsgo/mihx/feature/player/PlayerRuntime.kt:1052-1076`；`app/src/main/java/cn/com/dcsgo/mihx/app/AppNavHost.kt:923-926`、`1037-1057`；`feature/user/src/main/java/cn/com/dcsgo/mihx/feature/user/VersionManagementRoute.kt:51-58`：异步设置/同步及 Boolean 结果未等待或被忽略。 | DataStore/Room 失败仍显示成功，重启后恢复旧值。统一 suspend Result/领域结果，成功后再提交 UI 和 Toast，失败回滚并提示。 |
| R-55 | `feature/playlist/src/main/java/cn/com/dcsgo/mihx/feature/playlist/PlaylistRoute.kt:107-110`；`core/ui/src/main/java/cn/com/dcsgo/mihx/ui/components/AddToPlaylistDialogs.kt:291-305`：内联创建可复用同名旧歌单，添加返回 false 仍提示成功。 | 用户意外修改旧歌单并获得错误反馈。创建前拒绝重名，透传真实 Boolean/新增数量。 |
| R-56 | `app/src/main/res/xml/data_extraction_rules.xml:11-29`；`EmotionFailureStore.kt:24-29`、`47-60`：设备迁移保留 songId 绑定的失败记录，却排除曲库数据库。 | 新设备重新分配 ID 后，新歌可继承旧失败状态。device-transfer 同样排除该 DataStore，并为已迁移数据增加孤儿清理。 |
| R-57 | `feature/user/src/main/java/cn/com/dcsgo/mihx/feature/user/MoodSlotEditDialog.kt:104-113`：随机池统计 key 不含异步加载的 tagCounts/librarySize。 | 弹窗保留初始零值或旧值。把统计版本纳入 key，成功加载后递增 revision。 |
| R-58 | `feature/user/src/main/java/cn/com/dcsgo/mihx/feature/user/VersionComparisonScreen.kt:202-208`；`VersionComparisonActionBar.kt:53-60`：对比组不含当前歌曲时仍可调全局进度。 | 用户在 Y 的 A/B 页面误调正在播放的 X。仅当前歌曲属于本组时启用滑杆，否则隐藏或明确标注。 |
| R-59 | `feature/user/src/main/java/cn/com/dcsgo/mihx/feature/user/VersionManagementScreen.kt:116-129`；`AppNavHost.kt:776-781`、`837-843`：页面按采样率排序，播放队列却按曲库顺序构造。 | 上一首/下一首与可见列表不一致。直接传当前展示顺序的版本列表。 |

### 4.4 发布与 Python 工具链

| 编号 | 位置与问题 | 影响及最小修复方向 |
|---|---|---|
| R-60 | `.github/workflows/release.yml:53-62`、`109-128`；`app/build.gradle.kts:29-35`：release tag 不校验应用 versionName/versionCode。 | 可发布名称与 manifest 不一致的 APK，漏升 versionCode 还会破坏升级链。构建前后校验 tag/versionName，并独立读取最终 APK manifest 断言。 |
| R-61 | `.github/workflows/release.yml:27-31`、`64-69`、`137-148`：check/build 未共同固定不可变提交，上传使用 `--clobber`。 | tag 移动可使检查与构建提交不同，同 tag APK 可被覆盖。解析唯一 commit SHA 供两个 job 使用，增加 release concurrency，默认拒绝覆盖资产并发布 SHA-256/provenance。 |
| R-62 | `.github/workflows/release.yml:121-125`：验签管道无 pipefail，且不核对预期证书身份。 | apksigner 失败可能被 head 成功掩盖，错误但有效的证书也能通过。去掉管道或 `set -euo pipefail`，自动比较证书 SHA-256，并固定 build-tools。 |
| R-63 | `tools/emotion_diag.py:287-296`；`tools/anchor_opt.py:92-103`；`tools/anchor_fit.py:75-100`：诊断工具普通读写连接 SQLite 并执行 WAL checkpoint，路径不存在还会创建新库。 | 指向原库会修改输入，错误路径产生二次异常，checkpoint 失败被吞。启动验证文件，默认 `mode=ro`，checkpoint 只对显式工作副本，I/O 错误明确失败。 |
| R-64 | `tools/emotion_diag.py:343-349`、`638-645`：逐窗相关性误用 song_v/song_a；`--model` 未应用到 ICC 查询。 | 逐窗与歌级指标来自同一数组，指定模型时 ICC 混入其他模型。逐窗改用 all_v/all_a，后续所有查询复用相同过滤。 |
| R-65 | `tools/emotion_diag.py:373`、`398-427`、`606-659`；`tools/emotion_sim.py:70-73`、`384-393`、`439`：零/负 bootstrap、单艺人、全弃权、常量分布和缓存空数组缺边界处理。 | 除零、负数组、NaN 或中途崩溃，部分 JSON 看似成功却含无效数。统一参数/数组验证，不可计算时明确返回，JSON 禁止 NaN/Infinity。 |
| R-66 | `tools/anchor_fit.py:273`、`345`、`394-401`；`tools/emotion_sim.py:333`、`573-616`：`--max-shift`、`--markdown` 等参数无效或组合后静默不生成输出。 | 操作者误以为指定约束已生效或报告已生成。实现或删除参数，不兼容组合立即报错，指定 `--out` 时成功退出必须保证产物存在。 |
| R-67 | `tools/emotion_sim.py:47-67`：FFmpeg 解码无超时、输出上限和流式处理，stderr 被丢弃。 | 损坏/超长输入可无限等待或造成高内存峰值。增加 timeout、采样时长/字节上限，优先流式读取并保留精简错误原因。 |
| R-68 | `tools/emotion_mirror.py:174-200`：缺 v4 锚点，模型匹配使用未转义的前缀 LIKE。 | 混合版本库会把 v4 回退到 v3，未来同前缀标签可能混用。注册 v4 标签/锚点，精确匹配或转义 LIKE，并做 v3/v4/v5 golden 测试。 |
| R-69 | `core/model/build.gradle.kts:58-73`、`98-104`、`132-147`：规格生成缺少数值不变量校验，模型身份只取哈希前 32 位；Python 交叉校验可因生成文件/常量缺失而跳过。 | 非法规格可生成合法 Kotlin、随后于运行时除零；哈希碰撞可能漏重扫，部分解析也可能被误判为校验通过。构建期验证有限数和范围，使用至少 128 位身份，要求全部常量/枚举完整匹配。 |

---

## 5. 低优先级问题与防御性契约

| 编号 | 位置 | 问题与建议 |
|---|---|---|
| R-70 | `feature/player/src/main/java/cn/com/dcsgo/mihx/feature/player/PlayerRuntime.kt:600-616`、`1074-1077`；`player/src/main/java/cn/com/dcsgo/mihx/player/AppMediaSessionService.kt:87-100` | `playbackNotificationEnabled` 被持久化和读取，但没有消费者，不能真正控制通知。若只是权限入口则删除死状态并改提示；若需要开关则接入通知生命周期。 |
| R-71 | `feature/player/src/main/java/cn/com/dcsgo/mihx/feature/player/PlayerLibraryFacade.kt:58-62`；`feature/player/src/main/java/cn/com/dcsgo/mihx/feature/player/PlayerLifecycleFacade.kt:23-30`；`data/src/main/java/cn/com/dcsgo/mihx/data/repository/MusicRepository.kt:100-121` | 单例仓库的 songsChanged listener 未注销，会有界保留最近一个旧 Runtime 并继续调用它。优先收集 SharedFlow，由 viewModelScope 自动取消，或对称注销。 |
| R-72 | `app/src/main/java/cn/com/dcsgo/mihx/app/emotion/EmotionViewModel.kt:96-153`、`198-205`；`app/src/main/java/cn/com/dcsgo/mihx/app/mood/MoodTimeSlotViewModel.kt:118-148` | 情绪列表和时段随机池预览不随曲库/后台分析及时刷新。直接观察歌曲和情绪版本，去抖刷新并用代际避免旧查询覆盖新结果。 |
| R-73 | `app/src/main/java/cn/com/dcsgo/mihx/app/permissions/PermissionCoordinator.kt:56-94`；`app/src/main/java/cn/com/dcsgo/mihx/app/AppNavHost.kt:1048-1058` | 权限 ViewModel 跨旋转保存旧成功闭包，Toast 写入已销毁 ToastHost。ViewModel 只保存请求类型，结果通过 rememberUpdatedState 调用最新动作。 |
| R-74 | `app/src/main/java/cn/com/dcsgo/mihx/PersistableOpenDocumentTree.kt:19-27`；`data/src/main/java/cn/com/dcsgo/mihx/data/repository/MusicRepository.kt:444-454` | 强制持久化 READ+WRITE，且未使用返回 Intent 实际 flags；只读 Provider 可能整个导入失败。READ 为最低要求，WRITE 可选，删除时另行检查 canWrite。 |
| R-75 | `app/src/main/java/cn/com/dcsgo/mihx/app/AppRoot.kt:104-120`；`feature/playlist/src/main/java/cn/com/dcsgo/mihx/feature/playlist/SongSelectionController.kt:115-118`；多个搜索、排序、版本和设置页面 | 多选、搜索、未提交输入、sheet 和内部页使用普通 remember，配置变更后丢失。制定持久/瞬态清单，未提交输入、用户选择和浮层导航使用 rememberSaveable/SavedState。 |
| R-76 | `feature/lyrics/src/main/java/cn/com/dcsgo/mihx/feature/lyrics/LyricsRoute.kt:43-47`；`core/ui/src/main/java/cn/com/dcsgo/mihx/ui/lyrics/LyricsView.kt:82`、`249-264` | 加载 key 不含 lrcUri，加载中与真空歌词均为 EMPTY；切歌沿用列表状态；0ms 行不能 seek。加载 key 包含 uri+lrcUri，显式 Loading，歌曲变化复位列表，点击条件按 hasTimestamps/onSeekTo。 |
| R-77 | `core/common/src/main/java/cn/com/dcsgo/mihx/core/common/ArtworkUriAccess.kt:81-94` | URI 在授权前加入去重缓存，失败后本进程不再重试，且无法表达按 package 部分成功。按 `(URI,targetPackage)` 记录成功授权，失败允许重试。 |
| R-78 | `core/ui/src/main/java/cn/com/dcsgo/mihx/ui/components/LocateHighlight.kt:62-77` | 快速切换定位目标会取消旧动画但不复位旧项，高亮可冻结。非目标分支 `snapTo(0f)`，并补连续定位测试。 |
| R-79 | `core/ui/src/main/java/cn/com/dcsgo/mihx/ui/components/SongEmotionSection.kt:94-142`、`291-319` | 短曲线/user-only 分支在创建校准弹窗前提前返回，共享详情中无法标记或修改。短曲线只隐藏图形，不隐藏校准入口。 |
| R-80 | `feature/playlist/src/main/java/cn/com/dcsgo/mihx/feature/playlist/StorageStatsScreen.kt:255-274`；`data/src/main/java/cn/com/dcsgo/mihx/data/repository/MediaStorageStatsRepositoryImpl.kt:35-63` | 页面宣称只统计仍存在文件，实际直接信任库内旧大小，失效记录仍计入。要么返回存在性并过滤，要么修改页面口径。 |
| R-81 | `feature/home/src/main/java/cn/com/dcsgo/mihx/feature/home/PlayStatsScreen.kt:240`、`335-342`；`feature/player/src/main/java/cn/com/dcsgo/mihx/feature/player/PlayQueueSheet.kt:79-92`；多个 Tab/Chip/Switch/小图标 clickable | 暂停后仍显示“正在播放”语义；部分控件缺 selected/Role，18/22/40dp 点击区不足，热力图信息主要靠颜色。拆分当前项与播放态，补语义/Role/toggleable，交互容器至少 48dp，热力图提供完整文字语义。 |
| R-82 | `data/src/main/java/cn/com/dcsgo/mihx/data/repository/PlayerSettingsRepository.kt:104-110`、`203-213` | 设置读写边界不限制字号、非有限 Float 和目标分钟，损坏存储或其他调用方可传入非法值。读写两侧统一归一化并限制产品范围。 |
| R-83 | `app/src/main/java/cn/com/dcsgo/mihx/app/shell/SkinShellResolver.kt:103-108`；`feature/user/src/main/java/cn/com/dcsgo/mihx/feature/user/UserScreen.kt:90` | 空或全无效的 `pages.me` 配置会让“我的”页完全空白，与空列表回落默认的契约相反。resolver 统一 `ifEmpty { DEFAULT_ORDER }`。 |
| R-84 | `feature/player/src/main/java/cn/com/dcsgo/mihx/feature/player/PlayerRuntime.kt:222-225`、`595-631` | `runCatching` 可能吞掉 CancellationException，启动协程在清理后仍继续初始化蓝牙。取消异常单独重抛，资源初始化前检查 scope 活跃状态。 |

---

## 6. 跨模块设计缺陷与重构方向

### 6.1 建立三层生命周期边界，而不是继续增加 facade

当前 Service、ViewModel、Composition 和独立 persistScope 都持有播放相关任务，R-02、R-10、R-17、R-20、R-26 是同一根因的不同表现。

建议明确：

- **Service/应用级会话层**：真实播放事件、时长统计、睡眠定时、自动补队列、播放期自动保存、controller 连接状态。
- **ViewModel**：页面业务命令、UI 状态投影、配置变更后仍需存在的用户任务。
- **Composition**：动画、按压、菜单纯 UI 状态；不得拥有删歌、导入、设置写入等业务事务。
- **持久化层**：应用级单写者或带代际的写入协调，不允许每个 Runtime 自建 FIFO 后互相覆盖。

这次重构不宜继续只拆 `PlayerRuntime` 文件；如果不改变所有权，facade 数量增加不会消除生命周期问题。

### 6.2 队列项实例身份应成为基础模型

`PlayQueue.addSongs()` 明确允许重复歌曲，因此 `songId` 不能同时承担曲库身份和队列项身份。建议引入：

```text
QueueItem(
    instanceId: Long/String, // 队列内稳定且唯一
    songId: Int,             // 曲库关联
)
```

controller 队列、窗口规划、快照、当前项同步、删除和插下一首全部使用 instanceId；对外统计和情绪仍使用 songId。短期不能全量改造时，至少传 occurrence 和业务队列索引，并修复物理删歌清理所有副本。

### 6.3 统一异步命令结果与 UI 成功反馈

当前 `Unit`、同步 Boolean、异步 fire-and-forget 混用，导致 R-07/R-08/R-53/R-54/R-55。建议统一领域结果：

```text
PlaybackCommandResult = Executed | Queued | Failed(reason)
ImportResult = Success(added, duplicates, scanned) | Empty | PermissionFailed | Failed
MutationResult = Success | NotFound | AlreadyExists | PersistenceFailed | Cancelled
```

Toast 只消费真实结果，不在调用后立即显示成功。`isPlaying`、统计 tracker 由真实播放器状态驱动，不由“命令已调用”驱动。

### 6.4 数据库优先使用可观察单一数据源

统计、秒切、歌曲排序、情绪行、时段池分别维护手工快照，刷新时机自然漂移。优先让 Room DAO 返回 Flow，并通过 `combine` 生成页面状态；对重查询采用版本号 + 去抖 + 代际，而不是在多个 Route 各自 `produceState(Unit)`。

所有异步页面统一 `Loading / Content / Empty / Error`，不能把 null 同时解释为加载中和空数据，也不能把异常默认成全零统计。

### 6.5 明确跨存储 Saga，不追求虚假的“一个事务”

物理文件、Room、DataStore 无法放在同一 ACID 事务中。删除、导入等流程应明确步骤和补偿：

1. 读取并验证输入；
2. 执行不可撤销文件操作；
3. 在不可取消收尾中提交 Room 事务；
4. 清理 DataStore/内存/播放队列；
5. 无论成功失败都发送一致的状态通知；
6. 持久化失败保留可重试 dirty 状态。

Room 内部多表写入仍必须使用 `withTransaction`，不能用文件与 DataStore 难事务化为理由放弃数据库内部原子性。

### 6.6 模型生产与离线工具共享契约

建议用版本化 golden fixtures 固定：原始曲线、vocalScore、模型版本、补偿后曲线、锚点选择、topN、置信度和弃权结果。Kotlin 与 Python 在 CI 消费同一 fixtures，防止生产模型升级后工具静默漂移。

---

## 7. 测试体系审查

### 7.1 已有优点

- `feature/player` 对随机队列、播放命令、恢复、队列规划等有大量 JVM 测试，很多测试执行真实 domain 逻辑，不是完全依赖 mock 自证。
- `core:model` 对情绪锚点、补偿、置信度、词条占比和排序有较多纯函数测试。
- DataStore 设置和歌单续播有实际文件存储测试。
- Room 原子自增、部分情绪仓储和迁移测试使用真实数据库；迁移使用导出 schema 和 `MigrationTestHelper`。
- MediaController 连接实现已有 stale future 身份检查、pending 容量上限和主线程回调，说明部分并发边界已有针对性设计。

### 7.2 关键缺口

1. **没有真实 Service/MediaSession 生命周期测试**：缺 Activity 销毁但 Service 继续播放时，连续切歌、补队列、睡眠定时、统计、onTaskRemoved/onDestroy 的端到端覆盖。
2. **恢复与连接测试未覆盖真实失败**：名为连接失败放行的测试未走真实 `onControllerUnavailable`，没有失败→重试→重连成功及恢复只应用一次的验证。
3. **统计无事务交错测试**：lifetime 测试是顺序执行，没有初始化与播放并发、写中途取消、年度冻结交错。
4. **文件校验无异常分类测试**：没有断言 SecurityException/I/O/Provider 故障不得删除任何行。
5. **迁移链不完整**：全链主要覆盖早期版本，没有 v1→v21 完整组合回归；14→15 缺 `vocalScore=null` 的关键行为测试。
6. **SYLT 测试夹具本身不符合规范**：与实现共享错误字段顺序和时间单位，通过也不能证明兼容性。
7. **部分 RoomTest 实际使用 fake DAO**：能验证内存逻辑，不能证明 SQL、事务、唯一约束和并发。
8. **队列缺重复实例边界**：当前歌曲插下一首、同 ID 副本切换/删除/恢复、文件校验和去重后的 controller 协调均缺直接覆盖。
9. **Compose 行为覆盖不足**：无时间戳歌词、spacer 滚动、快速定位、配置重建、拖动中销毁、可访问性等均缺关键测试。
10. **Python 无测试和 CI 门禁**：修改脚本可语法错误、数值漂移或 CLI 失效而 Gradle 全绿。
11. **Android UI 测试只编译不执行**：`pr-check.yml:111-115` 只运行 `assembleDebugAndroidTest`，没有设备执行 Compose 测试。
12. **release 缺运行时验证**：PR 不做 release smoke，发布只构建/验签，没有安装、冷启动、R8 后播放和真实 TFLite/FFmpeg 分析验证。

### 7.3 测试自身需要修正的 oracle

- `feature/player/src/test/java/cn/com/dcsgo/mihx/feature/player/PlayerPersistenceGraphTest.kt:142-157`：名称声称连接失败，实际手动走 ready。
- `player/src/test/java/cn/com/dcsgo/mihx/player/MediaItemWrapDetectionTest.kt:40-45`：把两首窗口“上一首”误判固定为预期。
- `data/src/test/java/cn/com/dcsgo/mihx/data/util/EmbeddedLyricsParserTest.kt:142-163`：SYLT 夹具使用错误顺序和单位。
- `feature/player/src/test/java/cn/com/dcsgo/mihx/feature/player/PlayerImportFacadeTest.kt:134-142`：当前断言固化失败也回调 0 的行为，未覆盖 AppRoot 二次提示。
- `feature/player/src/test/java/cn/com/dcsgo/mihx/feature/player/PlayerPlaylistFacadeTest.kt:29-34`、`72-75`：fake 歌单顺序与生产 PlaylistManager 契约相反。
- `player/src/test/java/cn/com/dcsgo/mihx/player/PlayDurationTrackerTest.kt:51-60` 和 `feature/player/.../PlayerSleepTimerCoordinatorTest.kt:120-142`：使用真实 delay/系统时间，繁忙 CI 易抖动，建议注入时钟和虚拟调度。

---

## 8. 本次实际验证结果

### 8.1 已成功执行

```bash
python3 -B tools/emotion_mirror.py
```

结果：成功输出当前模型 `yamnet-va-v5-vocal@edbf6fe5`、参数指纹 `b8a45a93`、10 个情绪组，与当前规格一致。

```bash
python3 -B -c 'import ast,pathlib; ...'
```

结果：5 个 `tools/*.py` 全部通过 AST 语法解析。

同时核对了源码规模和审查基线：315 个主源码 Kotlin 文件、116 个测试 Kotlin 文件，HEAD 为 `053ea45`。

### 8.2 未能执行及原因

尝试：

```bash
./gradlew --version
```

环境返回：

```text
ERROR: JAVA_HOME is not set and no 'java' command could be found in your PATH.
```

当前机器没有可用 Java/JDK，因此本次**不能声称 Gradle 单测、Lint、Spotless、架构检查或 APK 构建已通过**。也未连接 Android 设备/模拟器，未执行 instrumentation、Macrobenchmark、真实 Media3、蓝牙、SAF、FFmpeg/TFLite 设备路径。

本报告中的“触发路径”来自代码控制流和数据流复核；除明确给出的纯逻辑复现外，不表示所有问题已在真实设备动态复现。条件性 Provider、签名和供应链问题均按风险描述，没有伪称已发生安全事件。

### 8.3 具备 JDK 后建议首先执行

```bash
./gradlew check :app:assembleDebugAndroidTest :buildSrc:test --no-daemon --stacktrace
```

再补设备验证：

```bash
./gradlew :app:connectedDebugAndroidTest
./gradlew :benchmark:connectedCheck
```

修复后应优先新增并通过以下回归场景：

1. SAF 权限/I/O 异常不得删除任何曲库、统计或情绪记录。
2. Activity 销毁、Service 继续播放，睡眠定时、切歌统计和自动补队列仍工作。
3. lifetime 初始化与播放结算全交错下不双计、不漏计。
4. legacy“快照先于恢复”“空保存先于恢复”不丢队列和无限历史。
5. 恢复读取期间用户点歌，旧恢复不得覆盖新会话。
6. controller 首次失败、第二次成功；pending/failed 起播不写统计、不显示假播放。
7. repeat-off 单曲自然结束 exactly-once 结算，睡眠定时正确收尾。
8. 删除在文件删除后发生配置变更，最终文件、Room、DataStore、内存和队列一致。
9. 当前歌曲插下一首无操作；同 ID 副本切换、删除和恢复均定位正确实例。
10. 规范顺序 SYLT、无时间戳歌词、顶部 spacer 滚动分别有独立夹具/UI 测试。
11. Kotlin/Python 共用 v3/v4/v5 与人声补偿 golden fixtures。
12. release tag、APK manifest、证书指纹和不可变 commit 全部自动校验。

---

## 9. 建议整改顺序

### 第一阶段：先阻断数据损失与核心播放错误

处理 R-01～R-14，重点是：

- 文件校验异常分类；
- 播放任务迁移到 Service/应用级会话层；
- 播放事件/lifetime 与 legacy 迁移事务；
- 启动降级、恢复代际、controller 重连和真实起播结果；
- 删除协调与队列项实例身份。

这一阶段不要同时做大范围 UI 重写，否则难以用回归测试隔离风险。

### 第二阶段：统一事务、异步结果和状态源

处理 R-17～R-59：

- 应用级持久化单写者；
- 删除/导入 Saga；
- 统一命令 Result；
- Room Flow + Loading/Content/Error；
- 睡眠、蓝牙、计时和歌词兼容边界。

### 第三阶段：固定发布与模型工具契约

处理 R-15～R-16、R-60～R-69：

- 去除 AAPT2 验证豁免；
- 发布版本、commit、证书和资产不可变校验；
- Python 只读数据库、参数边界、指标修正；
- 跨语言 golden fixtures 和 Python CI。

### 第四阶段：局部体验与防御性契约

处理 R-70～R-84，并补配置重建、可访问性、触摸目标和错误反馈测试。

---

## 10. 总结

项目不是“缺少拆分”或“完全没有测试”，相反，纯业务逻辑和测试基础已有较好积累。当前最需要解决的是**拆分之后跨层所有权和契约没有同步收敛**：Service 与 ViewModel 的生命周期不一致，队列与 controller 的身份不一致，内存与持久化的提交边界不一致，UI 与异步命令的成功语义不一致，生产模型与离线工具的计算口径不一致。

如果只做局部 if/else 修补，类似问题仍会在其他入口重现。建议以“数据安全 + 播放会话所有权 + 队列实例身份 + 单写者/事务 + 统一结果模型”为主线重构，并用上述高风险交错场景作为每一阶段的验收门禁。
