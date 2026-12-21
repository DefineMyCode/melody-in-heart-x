package cn.com.dcsgo.mihx.feature.player

import cn.com.dcsgo.mihx.core.model.PlayMode
import cn.com.dcsgo.mihx.core.model.PlayQueue
import cn.com.dcsgo.mihx.core.model.Song
import cn.com.dcsgo.mihx.core.model.WordPreference
import cn.com.dcsgo.mihx.core.model.WordPreferenceKind
import cn.com.dcsgo.mihx.core.model.emotionTagsOf
import cn.com.dcsgo.mihx.domain.playback.ExplorePlaybackPolicy
import cn.com.dcsgo.mihx.domain.playback.MoodSlotPolicy
import cn.com.dcsgo.mihx.domain.playback.MoodSlotResolver
import cn.com.dcsgo.mihx.domain.playback.RandomQueuePlanner
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock


/**
 * 情境化随心播放的判定结果（设计文档 §4.2/§4.3）：
 * [tags] 为 null 表示增强未生效；非 null 时随机只从带这些词条的歌曲中选。
 * [slotName] 用于 toast 归因。
 */
data class MoodSlotState(
    val slotName: String,
    val tags: Set<String>,
    /** 该时段排除的情绪词条：命中这些词条的歌曲不进入随机池 */
    val excludedTags: Set<String> = emptySet(),
)

class PlayerRandomQueueFacade(
    private val state: () -> PlayerUiState,
    private val updateState: ((PlayerUiState) -> PlayerUiState) -> Unit,
    private val setPlayQueue: (List<Song>, Int, PlayMode, Boolean) -> Unit,
    private val syncPlayerQueue: (PlayQueue) -> Unit,
    private val remainingMediaItems: () -> Int,
    private val playFromQueue: (PlayQueue, Int) -> Unit,
    private val rawPlayCounts: suspend (List<Int>) -> Map<Int, Int> = { emptyMap() },
    private val log: (String) -> Unit,
    /** 补队列单飞锁（R-27）：保证同一时刻只有一条补队列路径在规划与提交。 */
    private val refillMutex: Mutex = Mutex(),
    /** 会话标记（无限/探索播放）变更后立即排队落盘，避免用户随即杀进程时状态丢失。 */
    private val savePlaybackState: () -> Unit = {},
    private val planner: RandomQueuePlanner = RandomQueuePlanner(),
    // 情境化随心播放（一期）：每次随机时即时判定当前生效时段。
    // null = 未生效（开关关 / 无配置 / 无命中时段），随机行为与现状完全一致。
    private val moodSlotResolver: MoodSlotResolver = MoodSlotResolver(),
    private val moodSlotConfigs: () -> List<cn.com.dcsgo.mihx.core.model.TimeSlotConfig> = { emptyList() },
    private val moodSlotEnabled: suspend () -> Boolean = { false },
    /**

     * 歌曲的情绪词条。
     *
     * 评审 2026-10-27 · M-4：类型从 `List<String>` 改为 `Set<String>`——调用方
     * 只做成员判定（`in`），用 List 会被迫每次 `toList()` 分配一份新列表。
     * `Set` 允许直接透传缓存里的 `Map.keys` 视图，**零分配**。
     */
    private val moodEmotionTagsOf: (Song) -> Set<String> = { emptySet() },
    /**
     * 时段匹配用的**词条占比**（词 -> 在整曲里占的比例）。
     *
     * 匹配改成按占比卡门槛（[MoodSlotPolicy.MATCH_MIN_RATIO]）后，池子里
     * 才有「模型真的觉得这首歌是这个情绪」的歌 —— 纯 OR 判定下
     * 「emo 时刻」池 182 首里只有 30% 是有把握的。
     *
     * 默认实现从 [moodEmotionTagsOf] 派生（每个词按 1.0 算），
     * 行为与改造前的纯 OR 判定**完全一致** —— 没注入占比时不会悄悄变严。
     */
    private val moodEmotionTagRatiosOf: (Song) -> Map<String, Float> = { song ->
        moodEmotionTagsOf(song).associateWith { 1f }
    },
    // 探索播放（2026-10-20）：模式开关 + 情绪词条收听偏好（计票制）
    private val exploreModeEnabled: suspend () -> Boolean = { false },
    private val wordPreferenceOf: (String) -> WordPreference = {
        WordPreference(word = it, likeVotes = 0, dislikeVotes = 0)
    },
    // 当前时刻（当日分钟数）；注入以便单测脱离真实时钟
    private val nowMinuteOfDay: () -> Int = {
        java.util.Calendar.getInstance().let { calendar ->
            calendar.get(java.util.Calendar.HOUR_OF_DAY) * 60 + calendar.get(java.util.Calendar.MINUTE)
        }
    },
) {
    private val recentPlayedSongIds: MutableSet<Int> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /** 当前是否处于探索播放模式（设置里选了「探索模式」） */
    internal suspend fun exploreActive(): Boolean = exploreModeEnabled()

    /** 暴露当前生效的情境时段（供归因；与 playRandomQueue 内部判定同源） */
    internal suspend fun currentMoodSlot(): MoodSlotState? = activeMoodSlot()

    /** 当前生效的情境时段；null = 增强未生效 */
    private suspend fun activeMoodSlot(): MoodSlotState? {
        if (!moodSlotEnabled()) return null
        val hit = moodSlotResolver.hitSlot(moodSlotConfigs(), nowMinuteOfDay()) ?: return null
        return MoodSlotState(
            slotName = hit.name,
            tags = hit.tags.toSet(),
            excludedTags = hit.excludedTags.toSet(),
        )
    }

    /**
     * 先剔除命中该时段排除情绪词条的歌曲。
     *
     * 排除判定用**详情页展示门槛**（[MoodSlotPolicy.EXCLUDE_MIN_RATIO] = 15%）：
     * 用户在详情页看到「躁」，这首歌就不该被随心播放出来。
     * 包含词条仍用 [MoodSlotPolicy.MATCH_MIN_RATIO] = 35%，两者语义不同：
     * 包含是“这首歌主要是什么情绪”，排除是“只要带这个情绪就别放”。
     */
    private fun filterOutExcludedMoodTags(
        songs: List<Song>,
        mood: MoodSlotState,
    ): List<Song> {
        if (mood.excludedTags.isEmpty()) return songs
        val filtered = songs.filterNot { song ->
            moodEmotionTagRatiosOf(song).any { (word, ratio) ->
                word in mood.excludedTags && ratio >= MoodSlotPolicy.EXCLUDE_MIN_RATIO
            }
        }
        val removed = songs.size - filtered.size
        if (removed > 0) {
            log("moodSlot: excluded $removed songs by tags=${mood.excludedTags}")
        }
        return filtered
    }

    /**
     * 按生效时段的情绪词条过滤候选池（§4.2）。
     * 过滤发生在 planner 入口：分层抢占（低播放优先）与最近播放淘汰零改动复用。
     * 词条组合 0 首时返回 null → 调用方回退全库随机（§4.3 降级）。
     *
     * 命中判定带**占比门槛**（[MoodSlotPolicy.MATCH_MIN_RATIO]）：
     * 词条在整曲里占的比例低于门槛就不算命中。
     * 用户手动标记的词没有占比（null → 视作 1.0）—— 那是用户自己的判断，
     * 比模型的更可信，理应算强匹配。
     */
    private fun filterByMoodTags(
        songs: List<Song>,
        mood: MoodSlotState,
    ): List<Song>? {
        val filtered = songs.filter { song ->
            moodEmotionTagRatiosOf(song).any { (word, ratio) ->
                word in mood.tags && ratio >= MoodSlotPolicy.MATCH_MIN_RATIO
            }
        }
        if (filtered.isEmpty()) {
            log("moodSlot: no songs for tags=${mood.tags}, fall back to full library after exclusions (${songs.size} songs)")
            return null
        }
        if (filtered.size < MoodSlotPolicy.POOL_WARN_THRESHOLD) {
            log("moodSlot: small pool (${filtered.size}) for tags=${mood.tags}, will loop")
        }
        return filtered
    }

    /**
     * 生成随机队列并开始顺序播放（M-5：suspend，rawPlayCounts 挂起查库，调用方负责调度）。
     * 探索播放（2026-10-20）：探索模式下从全库随机 [ExplorePlaybackPolicy.INITIAL_BATCH_SIZE]=10 首，
     * 并置 isExplorePlay（无限随机播放被禁用、队列剩 1 首时按喜欢/不喜欢词条补 5 首）。
     * @return true 表示已生成队列并开始播放；false 表示库中无可播放歌曲，未开始播放。
     */
    suspend fun playRandomQueue(): Boolean {
        val current = state()
        val explore = exploreModeEnabled()
        val mood = if (explore) null else activeMoodSlot()
        val baseSongs = mood?.let { filterOutExcludedMoodTags(current.songs, it) } ?: current.songs
        val candidates = mood?.let { filterByMoodTags(baseSongs, it) } ?: baseSongs
        // 探索播放：固定生成 10 首；非探索沿用 planner 默认批量（生产 20 首）
        val plan = if (explore) {
            planner.planRandomQueue(
                songs = candidates,
                recentSongIds = recentPlayedSongIds,
                uniformRandomEnabled = current.globalUniformRandomEnabled,
                playCounts = rawPlayCounts(candidates.map { it.id }),
                batchSize = ExplorePlaybackPolicy.INITIAL_BATCH_SIZE,
            )
        } else {
            planner.planRandomQueue(
                songs = candidates,
                recentSongIds = recentPlayedSongIds,
                uniformRandomEnabled = current.globalUniformRandomEnabled,
                playCounts = rawPlayCounts(candidates.map { it.id }),
            )
        } ?: return false

        // 先写会话标记，再替换队列：setPlayQueue 内部（applyPlan）会触发一次持久化保存，
        // 若此时 isExplorePlay 还没置位，落盘的就是 false——用户随播后立刻杀进程，
        // 重启会错误显示「无限随机播放」而不是「探索播放中」。
        updateState {
            it.copy(
                isInfinitePlay = false,
                infinitePlayedSongIds = emptySet(),
                isExplorePlay = explore,
            )
        }
        // exitInfinitePlay=false：不要把刚置位的探索会话标记在 applyPlan 里清掉。
        setPlayQueue(plan.songs, 0, PlayMode.SEQUENTIAL, false)
        recentPlayedSongIds.clear()
        recentPlayedSongIds.addAll(plan.recentSongIds)
        if (plan.resetHistory) {
            log("playRandomQueue: reset recent history")
        }

        log(
            "playRandomQueue: songs=${plan.songs.size}, recent=${recentPlayedSongIds.size}, " +
                "mood=${mood?.slotName}, explore=$explore"
        )
        return true
    }

    /**
     * 开启无限随机播放。
     * @return true 表示已开启；false 表示库中无可播放歌曲，未开启。
     */
    suspend fun startInfinitePlay(): Boolean {
        val current = state()
        // 探索播放（2026-10-20）：仅当「探索会话」进行中（播放探索队列）时无限随机被禁用；
        // 用户手动点歌退出探索后（isExplorePlay=false），即使设置仍是探索模式也可开启无限随机。
        if (current.isExplorePlay) {
            log("startInfinitePlay: blocked by explore session")
            return false
        }
        val plan = planner.planInfiniteStart(
            allSongs = current.songs,
            queue = current.playQueue,
        ) ?: return false

        updateState {
            it.copy(
                isInfinitePlay = true,
                infinitePlayedSongIds = plan.playedSongIds,
            )
        }
        // 会话标记立即落盘：用户开启后随即杀进程也能在重启后恢复「无限随机播放中」。
        savePlaybackState()
        log("startInfinitePlay: keep current queue, covered=${plan.playedSongIds.size}")

        // 开启时若已处于队列尾部（剩余不足补队列阈值），立即补队列。
        // 否则当前歌曲 A 仍是窗口最后一首：自然结束或系统媒体键（耳机/锁屏/通知栏）切下一首时，
        // Media3 会因 REPEAT_MODE_ALL 回绕到旧窗口第一首 B，而新歌曲补在 B 之后，
        // 导致用户重播旧窗口而不是继续播放新补充的歌曲（播放页下一首按钮是切歌前先补队列，不受影响）。
        if (remainingMediaItems() <= PlayerMediaEventFacade.DEFAULT_REFILL_THRESHOLD) {
            refillInfinitePlayQueue(startedSongId = current.currentSong?.id)
            log("startInfinitePlay: refilled at queue tail")
        }
        return true
    }

    fun stopInfinitePlay() {
        updateState { it.copy(isInfinitePlay = false, infinitePlayedSongIds = emptySet()) }
        savePlaybackState()
        log("stopInfinitePlay")
    }

    /**
     * 无限播放补队列：向队尾追加尚未覆盖的可播放歌曲。
     *
     * @param startedSongId    用于把业务队列当前项校正到实际播放项
     * @param advanceAfterWrap 窗口尾部回绕后调用：把当前歌曲跳到第一首新补充的歌曲并从 0 开始播放。
     *                         否则保持当前歌曲不变，仅扩展队列（播放页下一首按钮的切歌前补队列路径）。
     */
    suspend fun refillInfinitePlayQueue(startedSongId: Int? = null, advanceAfterWrap: Boolean = false) {
        // 单飞（R-27）：手动「下一首」与 Media3 回调可能同时触发补队列。
        // 不串行化时两者基于同一份旧快照规划，后完成者会把先完成者的结果覆盖掉。
        refillMutex.withLock {
            refillInfinitePlayQueueLocked(startedSongId, advanceAfterWrap)
        }
    }

    /** 补队列主体；已在 [refillMutex] 内串行执行，因此可以直接读最新状态并提交。 */
    private suspend fun refillInfinitePlayQueueLocked(startedSongId: Int?, advanceAfterWrap: Boolean) {
        val current = state()
        if (!current.isInfinitePlay) return

        val plannedFromQueue = current.playQueue
        val mood = activeMoodSlot()
        val baseSongs = mood?.let { filterOutExcludedMoodTags(current.songs, it) } ?: current.songs
        val moodPool = mood?.let { filterByMoodTags(baseSongs, it) }
        val primaryPool = moodPool ?: baseSongs
        val queue = current.playQueue.withCurrentSongId(startedSongId)

        // 先补当前时段的情绪池；剩余不足一批时只补剩余，不提前清空历史重复补歌。
        var plan = planner.planInfiniteRefill(
            allSongs = primaryPool,
            queue = queue,
            playedSongIds = current.infinitePlayedSongIds,
            uniformRandomEnabled = current.globalUniformRandomEnabled,
            playCounts = rawPlayCounts(primaryPool.map { it.id }),
            // 普通无限随机（或情绪池为空已回退全库）保持原有的全库循环；
            // 仅严格情绪池在剩余不足一批时只补剩余，等它耗尽后再降级。
            // 情绪池与全库等大时（词条覆盖了整库），历史重置语义等同普通无限随机（R-30）：
            // 否则历史覆盖全部后既不能重置、也无法降级补歌，队列会彻底补不出来。
            allowHistoryReset = moodPool == null || moodPool.size == baseSongs.size,
        )
        var usedFallback = false

        // 情绪池播完后降级到「全库 − 排除情绪词条」：
        // 未分析歌曲没有词条，不会被排除，可以进入兜底池，保证无限随机不中断。
        if ((plan == null || plan.addedSongs.isEmpty()) &&
            moodPool != null &&
            moodPool.size < baseSongs.size
        ) {
            usedFallback = true
            log(
                "refillInfinitePlayQueue: mood pool exhausted (${moodPool.size}), " +
                    "fall back to non-excluded library (${baseSongs.size})"
            )
            plan = planner.planInfiniteRefill(
                allSongs = baseSongs,
                queue = queue,
                playedSongIds = current.infinitePlayedSongIds,
                uniformRandomEnabled = current.globalUniformRandomEnabled,
                playCounts = rawPlayCounts(baseSongs.map { it.id }),
                allowHistoryReset = true,
            )
        }

        // 规划期间队列可能被替换（手动切歌、删歌、另一条补队路径）：
        // 此时旧计划作废，交给最新状态重新规划，避免后完成者覆盖先完成者（R-27）。
        if (state().playQueue != plannedFromQueue) {
            log("refillInfinitePlayQueue: queue changed while planning, discard stale plan")
            return
        }

        if (plan == null || plan.addedSongs.isEmpty()) {
            // 确实没有新歌可补：自然回绕时回到业务队列第 1 首，
            // 而不是停在 Media3 控制器窗口的起点（业务队列第 20 首）。
            if (advanceAfterWrap) {
                val headQueue = queue.withCurrentIndex(0)
                updateState { it.copy(playQueue = headQueue) }
                playFromQueue(headQueue, 0)
                log("refillInfinitePlayQueue: no new songs, jump to queue head")
            } else {
                log("refillInfinitePlayQueue: no new songs")
            }
            return
        }
        if (plan.resetHistory) {
            log("refillInfinitePlayQueue: reset played history")
        }

        if (advanceAfterWrap) {
            // 回绕后跳到第一首新补充的歌曲：追加位于原队列末尾之后，把当前项指到那里并从 0 开始播放。
            val firstNewIndex = queue.songs.size
            val newQueue = plan.queue.withCurrentIndex(firstNewIndex)
            updateState {
                it.copy(
                    playQueue = newQueue,
                    infinitePlayedSongIds = plan.playedSongIds,
                )
            }
            playFromQueue(newQueue, firstNewIndex)
        } else {
            updateState {
                it.copy(
                    playQueue = plan.queue,
                    infinitePlayedSongIds = plan.playedSongIds,
                )
            }
            syncPlayerQueue(plan.queue)
        }
        log("refillInfinitePlayQueue: added=${plan.addedSongs.size} fallback=$usedFallback")
    }

    /**
     * 探索播放补队列（2026-10-20）：当前歌曲是倒数第二首、播完后调用。
     * 候选池按情绪词条收听偏好筛选：优先「含 ≥1 喜欢词且不含不喜欢词」；
     * 池空回退「仅排除不喜欢词」；再空回退全库。每次补 [ExplorePlaybackPolicy.REFILL_COUNT]=5 首。
     *
     * @param startedSongId 刚切到的新歌曲 ID：切歌后业务队列 currentIndex 尚未随控制器同步，
     *                      用它校正后再追加/同步，否则会回拉到旧歌重新播放（2026-10-20 修复）。
     */
    suspend fun refillExplorePlayQueue(startedSongId: Int? = null) {
        val current = state()
        if (!current.isExplorePlay) return

        val pool = buildExploreRefillPool(
            songs = current.songs,
            excludeIds = current.playQueue.songs.map { it.id }.toSet(),
        )
        val queue = current.playQueue.withCurrentSongId(startedSongId)
        val plan = planner.planExploreRefill(
            allSongs = pool,
            queue = queue,
            count = ExplorePlaybackPolicy.REFILL_COUNT,
        ) ?: return
        if (plan.addedSongs.isEmpty()) {
            log("refillExplorePlayQueue: no more songs outside queue")
            return
        }

        updateState { it.copy(playQueue = plan.queue) }
        syncPlayerQueue(plan.queue)
        log("refillExplorePlayQueue: added=${plan.addedSongs.size} (queue=${queue.songs.size} -> ${plan.queue.songs.size})")
    }

    /** 退出探索播放会话（切换模式 / 关闭探索时由调用方调用） */
    fun stopExplorePlay() {
        updateState { it.copy(isExplorePlay = false) }
        savePlaybackState()
        log("stopExplorePlay")
    }

    /**
     * 构建探索播放的补充候选池（按喜欢/不喜欢词条分层降级）：
     * 1. 含 ≥1 喜欢词 且 不含不喜欢词；
     * 2. 仅不含不喜欢词；
     * 3. 全库。
     * 词条来自歌曲情绪展示词条（用户校准优先）+ 计票归属（票多者胜）。
     *
     * **降级判据是「池子够不够补满 [ExplorePlaybackPolicy.REFILL_COUNT] 首」，
     * 不是「池子非空」**（2026-10-25 修复）。
     *
     * 原来的「非空即用」会自锁：用户一路点下一首 → 每首歌都投「不喜欢」票 →
     * 很快所有词条都成了 DISLIKE → 「仅不含不喜欢词」的池只剩**没有情绪分析**
     * 的那几首（超 20 分钟、分析失败的歌没有词条，自然不含任何不喜欢词）→
     * 池子非空但只有 3 首 < 5 首 → 只补 3 首 → 再切歌时这 3 首已在队列里 →
     * 「no more songs outside queue」→ 永远不再补充。
     *
     * 现在保证：只要全库还剩 ≥REFILL_COUNT 首不在队列里，就一定能补满。
     *
     * @param excludeIds 已在播放队列里的歌（补歌不能重复补它们）
     */
    private fun buildExploreRefillPool(songs: List<Song>, excludeIds: Set<Int>): List<Song> {
        // 评审 2026-10-27 · M-4：词条**只派生一次**。
        // 原实现对全库做 3 遍派生（flatMap 一遍 + 两个 filter 各一遍），
        // 每遍都重新取一次词条；取词条本身虽已走缓存，但每次仍要新建一份 List。
        // 探索播放每约 5 首触发一次补歌 → 每次 3 × 全库次分配。
        // 现在一次派生、全程复用：tagsBySong 的值直接是缓存里的 key 视图，零分配。
        val tagsBySong = songs.associate { it.id to moodEmotionTagsOf(it) }

        val likedWords = mutableSetOf<String>()
        val dislikedWords = mutableSetOf<String>()
        val neutralWords = mutableSetOf<String>()
        tagsBySong.values.flatten().distinct().forEach { word ->
            when (wordPreferenceOf(word).kind) {
                WordPreferenceKind.LIKE -> likedWords += word
                WordPreferenceKind.DISLIKE -> dislikedWords += word
                WordPreferenceKind.NEUTRAL -> neutralWords += word
            }
        }
        log(
            "explore refill: liked=[${likedWords.sorted().joinToString(",")}] " +
                "disliked=[${dislikedWords.sorted().joinToString(",")}] neutral=[${neutralWords.sorted().joinToString(",")}]"
        )
        val candidates = songs.filter { it.id !in excludeIds }
        val need = ExplorePlaybackPolicy.REFILL_COUNT
        if (likedWords.isEmpty() && dislikedWords.isEmpty()) {
            log("explore refill: no like/dislike words learned yet, use full library")
            return candidates
        }

        val likedAndNoDislike = candidates.filter { song ->
            val tags = tagsBySong[song.id].orEmpty()
            tags.any { it in likedWords } && tags.none { it in dislikedWords }
        }
        if (likedAndNoDislike.size >= need) {
            log("explore refill: pool=${likedAndNoDislike.size} (liked & no-dislike)")
            return likedAndNoDislike
        }

        val noDislike = candidates.filter { song ->
            tagsBySong[song.id].orEmpty().none { it in dislikedWords }
        }
        if (noDislike.size >= need) {
            log("explore refill: pool=${noDislike.size} (no-dislike only, no liked match)")
            return noDislike
        }

        log(
            "explore refill: preferred pools too small " +
                "(liked&no-dislike=${likedAndNoDislike.size}, no-dislike=${noDislike.size}, " +
                "need=$need) -> fall back to full library (${candidates.size})"
        )
        return candidates
    }

    private fun PlayQueue.withCurrentSongId(songId: Int?): PlayQueue {
        if (songId == null) return this
        val index = songs.indexOfFirst { it.id == songId }
        return if (index >= 0 && index != currentIndex) {
            copy(currentIndex = index)
        } else {
            this
        }
    }
}
