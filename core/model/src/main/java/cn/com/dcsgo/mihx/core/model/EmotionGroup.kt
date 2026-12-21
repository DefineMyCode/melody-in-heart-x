package cn.com.dcsgo.mihx.core.model

/**
 * 情绪词表: 10 组 × 4 中文词, 每组锚定一个 V-A 坐标.
 *
 * 分层双轨——底层 V-A 连续坐标可排序可插值, 表层中文词可运营可读.
 * 词表只做"映射展示层", 绝不做分类训练目标.
 * 组代表词(words[0])用于自动分析展示; 用户手动标记可选组内任意词.
 *
 * [auto]=false 的组退出自动投票, 仅手动标记可用:
 * 鬼畜/沙雕是文化梗(故意做坏/重复剪切), 声学上无法与正经燃/快乐区分;
 * 且其锚点位于 V-A 图中心, YAMNet 偏暖的"中庸"窗会被整片吸走造成误标.
 *
 * ## 锚点表为什么变过(2026-10-25)
 *
 * 锚点属于**坐标系**, 坐标系定义一变, 锚点就必须跟着重标定.
 * 2026-10-25 落地了 [EmotionAnalyzer] 的两项改造:
 *   A  arousal 改成真实响度包络(RMS→dB→固定映射), 不再是 VA 头的输出
 *   B  valence 做了零点/斜率标定 v'=(v-0.25)/0.85
 * 这两项把 V-A 平面的定义改了, 旧锚点整体脱节——最典型的是「神圣」:
 * 它的旧锚点 (+0.20,+0.50) 恰好落在新云最密的位置, 于是退化成万能桶,
 * 独占 23.9% 的窗口, 而它本该只占 ~15%.
 *
 * 新锚点由 [tools/anchor_opt.py] 在**全库 1095 首真机真值**上受约束优化得到
 * (语义极值硬约束: 燃=最高能量/静谧=最低能量/窒息=最负面/元气与治愈并列最高正面;
 * 占比约束: 每组 3%~22%、燃≥8%、神圣≤18%; 外加最小间距 0.25、边界 0.95),
 * 并用 [tools/anchor_fit.py] 的真指标复核. 详见
 * docs/architecture/EMOTION_VA_UPGRADE.md §10.
 *
 * 锚点**只影响投票**, 不影响已存曲线 —— 所以重标定不需要重扫全库.
 *
 * ## v5：人声成分补偿后的锚点表（2026-10-25）
 *
 * v5 坐标系给器乐组（vocalScore 低）的 valence 加了**读时补偿**
 * （见 [VocalCalibration]）—— valence 有一部分在测「有没有人唱」。
 * 数据右移 0.091, 锚点必须跟着重标, 否则「元气」会独占 25.8% 的窗口退化成万能桶。
 *
 * 本表由 [tools/anchor_opt.py] 在**补偿后的**全库 1095 首真值上标定
 * （窗口 81002 个, 优势 0.773, 各组占比 3.6%~19.0%, 均在 §11.2 的硬约束内）。
 *
 * 两处**不是**优化器直接给的, 是人工按语义回退的:
 *  - 元气: 优化器给 arousal +0.129 —— 那会让「元气/快乐/轻快」跟「治愈」一样没有能量,
 *    违背语义; 回退到 +0.240（神圣 0.332 / 燃 0.604 的能量序才成立:
 *    震撼/史诗 > 轻快/俏皮）。
 *  - 治愈: 优化器给 valence +0.697（占比 3.4%, 贴着硬约束下限）——
 *    「治愈」被挤没了; 回退到 +0.390, 占比回到 9.4%。
 *
 * 详见 docs/architecture/EMOTION_VA_UPGRADE.md §16。
 */
enum class EmotionGroup(
    val words: List<String>,
    /** 锚定 valence (-1..1) */
    val anchorV: Float,
    /** 锚定 arousal (-1..1) */
    val anchorA: Float,
    /** 是否参与自动曲线投票(手动标记不受限) */
    val auto: Boolean = true,
) {
    BRIGHT(listOf("元气", "快乐", "轻快", "俏皮"), 0.590f, 0.240f),
    RAGE(listOf("燃", "热血", "战斗", "力量"), 0.045f, 0.604f),
    EPIC(listOf("神圣", "浩瀚", "震撼", "史诗"), 0.013f, 0.332f),
    WITTY(listOf("鬼畜", "沙雕", "戏谑", "荒诞"), 0.2f, 0.3f, auto = false),
    LOVE(listOf("治愈", "心动", "缱绻", "深情"), 0.390f, 0.080f),
    STILL(listOf("静谧", "空灵", "禅", "专注"), 0.213f, -0.610f),
    SAD(listOf("emo", "伤感", "遗憾", "雨季"), -0.827f, -0.449f),
    ANXIOUS(listOf("躁", "焦虑", "压迫", "狂躁"), -0.928f, 0.453f),
    CHILL(listOf("放松", "慵懒", "午后", "微醺"), 0.279f, -0.302f),
    ABYSS(listOf("窒息", "孤独", "深渊"), -0.941f, 0.055f),
    ;

    /** 组代表词(自动分析展示用) */
    val headline: String get() = words.first()

    companion object {
        /**
         * 参与「最近锚点」投票的自动组（[auto] == true）。
         *
         * 评审 2026-10-27 · M-11：投票循环的循环不变量，**只算一次**。
         * 原实现每个曲线窗口都 `entries.filter { it.auto }` 分配一个新 List。
         */
        private val AUTO_GROUPS: List<EmotionGroup> by lazy { entries.filter { it.auto } }

        /** 所有词 → 组 的反查表(懒加载, 词不重复). */
        private val wordIndex: Map<String, EmotionGroup> by lazy {
            entries.flatMap { g -> g.words.map { it to g } }.toMap()
        }

        fun groupOf(word: String): EmotionGroup? = wordIndex[word]

        /** 最多标记/自动展示的词数 */
        const val MAX_TAGS = 4

        /**
         * 展示词条的占比门槛: 低于此值的组不进展示.
         *
         * 15% 的含义: 一个组要占到全曲 15% 以上的窗口才算"这首歌有这个情绪",
         * 否则只是某一小段碰巧落在附近.
         */
        const val MIN_RATIO = 0.15f

        /**
         * 当前情绪模型标识。
         *
         * 格式: "<坐标系标签>@<内容指纹>"。两部分各司其职:
         *  - 标签是坐标系的**语义身份**(人可读), 锚点表按它选(见 [anchorsFor]);
         *  - 指纹是**内容身份**(模型资产 + 坐标参数), 重扫判定比它
         *    (见 app 的 EmotionScanWorker)。
         *
         * 取值来自生成物 [EmotionModelSpec], 源头是
         * core/model/emotion_model_spec.properties —— 换模型资产却忘了改那份清单,
         * **构建会直接失败**, 不会再出现"老数据静默留存、永远不重扫"。
         *
         * 放在 :core:model 是因为它零依赖, 不能反向依赖 :player;
         * :player 的 [cn.com.dcsgo.mihx.player.EmotionAnalyzer.MODEL_VERSION]
         * 直接引用本常量, 避免两处漂移。
         */
        const val CURRENT_MODEL_VERSION = EmotionModelSpec.MODEL_VERSION

        /** 当前坐标系标签(版本串里 '@' 之前的部分) */
        const val CURRENT_MODEL_LABEL = EmotionModelSpec.LABEL

        /**
         * 这套锚点表是按**哪一组坐标定义参数**标定的。
         *
         * 刻意写成硬编码字面量(而不是引用 [EmotionModelSpec.PARAMS_FINGERPRINT]):
         * 只有硬编码才能当"标定时点的凭据"。改了
         * emotion_model_spec.properties 里的 A/B 参数而没重标定锚点表时,
         * EmotionGroupAnchorTest 会拿它跟当前参数指纹比对并失败 ——
         * 把"改了坐标系却沿用旧锚点"从静默错误变成响亮的构建失败。
         *
         * 每次重标定锚点表, 把这里更新成新的参数指纹。
         */
        const val ANCHORS_CALIBRATED_FOR = "b8a45a93bcdb93d3329094b4b1b3df87"

        /** 旧坐标系(改造前 v3 及更早)的版本标签 */
        const val LEGACY_MODEL_LABEL = "yamnet-va-v3"

        /**
         * v4 坐标系(全局标定、无人声补偿)的版本标签 —— 留档用。
         *
         * v4 的曲线在 MIGRATION_14_15 里被换成了 v5 标签（补偿是读时派生的,
         * 曲线没变, 零重扫）, 所以正常情况下库里不该再有 v4 行。
         * 但迁移可能没跑到/被打断, 所以这张表必须留着 —— 老行用错锚点投票
         * 会比"用错坐标系"更隐蔽（§11.7 实测 47.1% 的歌会变成「治愈」）。
         */
        const val V4_MODEL_LABEL = "yamnet-va-v4-rms"

        /**
         * v4 时代的**完整**版本串（留档）。
         *
         * 12→13 迁移当时给「当前资产产出的行」补的指纹就是它 —— 迁移必须写
         * **它当时的事实**，不能写"今天的当前版本"。否则从 v12 直升 v15 的用户，
         * 那些行会被标成它们没经历过的坐标系，14→15 的 `LIKE 'yamnet-va-v4-rms%'`
         * 就再也匹配不上它们（老行永远停在旧坐标系）。
         */
        const val V4_MODEL_VERSION = "yamnet-va-v4-rms@b18e43ff"

        /** 版本串里标签与指纹的分隔符 */
        const val FINGERPRINT_SEPARATOR = '@'

        /**
         * 改造前(v3 及更早)的锚点表 —— 那些曲线在**旧坐标系**里。
         *
         * A(arousal→RMS 响度) + B(valence 标定) 换了坐标系定义, 旧曲线必须
         * 配旧锚点投票。配错的后果是实测出来的: 旧曲线的 valence 系统性正偏
         * +0.264, 用新锚点投票会被当成"正面" —— 全库 1095 首里 **47.1% 变成
         * 「治愈」**, 负面词条(emo/躁/窒息)几乎消失。
         *
         * 重扫是后台渐进式的(每 6 小时 40 首、需充电), 混合坐标系会存在数天,
         * 所以必须按曲线自己的坐标系选锚点, 不能一刀切。
         */
        private val LEGACY_ANCHORS: Map<EmotionGroup, Pair<Float, Float>> = mapOf(
            BRIGHT to (0.6f to 0.4f),
            RAGE to (0.3f to 0.85f),
            EPIC to (0.2f to 0.5f),
            WITTY to (0.2f to 0.3f),
            LOVE to (0.6f to -0.1f),
            STILL to (0.3f to -0.55f),
            SAD to (-0.5f to -0.4f),
            ANXIOUS to (-0.4f to 0.6f),
            CHILL to (0.4f to -0.3f),
            ABYSS to (-0.7f to -0.2f),
        )

        /** 当前坐标系(v5)的锚点表 = 枚举自带的 anchorV/anchorA. */
        private val CURRENT_ANCHORS: Map<EmotionGroup, Pair<Float, Float>> by lazy {
            entries.associateWith { it.anchorV to it.anchorA }
        }

        /**
         * v4 坐标系(全局标定、无人声补偿)的锚点表 —— 留档。
         *
         * v4 是 v5 的**前一版**：valence 只做过全局零点/斜率标定, 没有剥掉
         * 「有没有人唱」那层成分。留着它是为了迁移万一没跑到时, 老曲线
         * 还能按它自己的坐标系投票, 而不是被当成 v5 处理。
         */
        private val V4_ANCHORS: Map<EmotionGroup, Pair<Float, Float>> = mapOf(
            BRIGHT to (0.486f to 0.492f),
            RAGE to (0.009f to 0.607f),
            EPIC to (0.228f to 0.277f),
            WITTY to (0.2f to 0.3f),
            LOVE to (0.431f to -0.124f),
            STILL to (0.078f to -0.733f),
            SAD to (-0.744f to -0.432f),
            ANXIOUS to (-0.769f to 0.590f),
            CHILL to (0.012f to -0.310f),
            ABYSS to (-0.774f to -0.104f),
        )

        /**
         * 按曲线所属坐标系取锚点表。
         *
         * 匹配的是版本串里**标签**部分(('@' 之前), 指纹不参与选表 ——
         * 指纹只回答"这条曲线是这版权本产出的吗", 不回答"它属于哪套坐标系"。
         * 这样换模型资产(指纹变)与换坐标系语义(标签变)是两件独立的事:
         * 前者只需重扫, 后者还要换锚点表。
         *
         * 只有 [CURRENT_MODEL_LABEL] 标定的坐标系在当前坐标系里; 更早的
         * modelVersion 一律用旧锚点.
         */
        fun anchorsFor(modelVersion: String): Map<EmotionGroup, Pair<Float, Float>> {
            val label = modelVersion.substringBefore(FINGERPRINT_SEPARATOR)
            return when (label) {
                CURRENT_MODEL_LABEL -> CURRENT_ANCHORS
                V4_MODEL_LABEL -> V4_ANCHORS
                LEGACY_MODEL_LABEL -> LEGACY_ANCHORS
                // 未登记的标签按旧坐标系处理: 旧曲线占绝大多数, 用错表的代价
                // 实测是 47.1% 的歌变成「治愈」(docs/architecture/EMOTION_VA_UPGRADE.md §11.7)。
                else -> LEGACY_ANCHORS
            }
        }

        /**
         * 用户手动点该用哪套锚点表。
         *
         * - 有曲线: 必须与曲线**同坐标系**, 否则手动点在 V-A 图上与曲线错位
         * - 无曲线(未分析 / "user-only" 空曲线行): 未来的曲线一定由当前模型产出,
         *   用当前锚点, 将来重扫时继承下来才是对的
         */
        fun anchorsForManualPoint(
            emotion: SongEmotion?,
        ): Map<EmotionGroup, Pair<Float, Float>> =
            if (emotion != null && emotion.windowsAnalyzed > 0) {
                anchorsFor(emotion.modelVersion)
            } else {
                CURRENT_ANCHORS
            }

        /**
         * 逐窗曲线 → 各组的**完整**投票比例（不过滤、不截断）.
         *
         * 这是 [categoriesFor] 的底座, 也是**置信度**的来源 ——
         * 最高票组的占比就是"模型对『这是什么情绪』有多大把握"
         * (见 [confidenceOf]). 以前这个量在 [categoriesFor] 里算出来
         * 就被 minRatio 过滤掉了, 等于白算.
         *
         * 排序契约: 占比降序, 并列按组声明序([EmotionGroup.ordinal])升序
         * —— 与 [categoriesFor] 完全一致(同一个底座, 不可能分叉).
         *
         * [anchors] 必须与曲线所属坐标系匹配 —— 用 [anchorsFor] 按 modelVersion 取.
         */
        fun voteRatios(
            curve: List<Pair<Float, Float>>,
            anchors: Map<EmotionGroup, Pair<Float, Float>>,
        ): List<Pair<EmotionGroup, Float>> {
            if (curve.isEmpty()) return emptyList()
            // 评审 2026-10-27 · M-11：把**循环不变量**提到循环外。
            // 原实现每个窗口都做一次 `entries.filter { it.auto }`（每窗分配一个新 List）
            // 与 9 次 `anchors.getValue(g)`（每窗每候选一次 map 查找）——
            // 96 窗的曲线 = 96 次 List 分配 + 864 次哈希查找；
            // 而情绪展示区一次组合要跑 3~4 遍投票（见 SongEmotionSection）。
            // 现在候选组与锚点只解析一次，循环内零分配。
            val candidates = AUTO_GROUPS.map { it to anchors.getValue(it) }
            if (candidates.isEmpty()) return emptyList()
            val votes = HashMap<EmotionGroup, Int>(candidates.size)
            var total = 0
            for ((v, a) in curve) {
                if (kotlin.math.abs(v) < SongEmotion.LOW_CONF &&
                    kotlin.math.abs(a) < SongEmotion.LOW_CONF
                ) continue
                total++
                var nearest: EmotionGroup? = null
                var bestDist = Float.MAX_VALUE
                for ((g, p) in candidates) {
                    val dv = v - p.first
                    val da = a - p.second
                    val dist = dv * dv + da * da
                    if (dist < bestDist) {
                        bestDist = dist
                        nearest = g
                    }
                }
                val winner = nearest ?: continue
                votes[winner] = (votes[winner] ?: 0) + 1
            }
            if (total == 0) return emptyList()
            return votes.entries
                .map { (g, n) -> g to n.toFloat() / total }
                .sortedWith(
                    compareByDescending<Pair<EmotionGroup, Float>> { it.second }
                        .thenBy { it.first.ordinal },
                )
        }

        /**
         * 逐窗曲线 → 组投票: 每窗找最近锚点组, 按占比排序取 top-n.
         * 近零窗弃权. 返回组+占比, 展示用 headline.
         *
         * [anchors] 必须与曲线所属坐标系匹配 —— 用 [anchorsFor] 按 modelVersion 取.
         *
         * **并列必须按组声明序兜底**(不能只靠 sortedByDescending):
         * 票数是整数, 并列很常见 —— 全库 1095 首里 92 首(8.4%)的展示集合
         * 存在比例并列, 其中 17 首的 top1 也并列(并列会决定标题词).
         * 而 [votes] 是 HashMap, 它的迭代序取决于枚举的 identity hash,
         * 契约上**不保证**跨进程一致 —— 同一首歌的词条先后可能随 App 重启而变.
         * 用户能看见顺序, 顺序就不能是"碰运气"的.
         * 所以: 先按占比降序, 再按 [EmotionGroup.ordinal](组声明序)升序.
         *
         * 组声明序**不随锚点表变**, 因此重标定锚点、切换坐标系都不会影响
         * 并列时的先后 —— 与"锚点必须按坐标系分表"的原则一致.
         */
        fun categoriesFor(
            curve: List<Pair<Float, Float>>,
            anchors: Map<EmotionGroup, Pair<Float, Float>>,
            topN: Int = MAX_TAGS,
            minRatio: Float = MIN_RATIO,
        ): List<Pair<EmotionGroup, Float>> =
            categoriesFrom(voteRatios(curve, anchors), topN, minRatio)

        /**
         * 从**已算好的投票**派生展示分类（评审 2026-10-27 · M-11）。
         *
         * 与 [categoriesFor] 同义，区别是不再重新投票——调用方若已有一份投票
         * （如 [emotionDisplayOf]），直接复用，避免同一条曲线被反复投票。
         */
        fun categoriesFrom(
            votes: List<Pair<EmotionGroup, Float>>,
            topN: Int = MAX_TAGS,
            minRatio: Float = MIN_RATIO,
        ): List<Pair<EmotionGroup, Float>> =
            votes
                .filter { it.second >= minRatio }
                .take(topN)

        /**
         * 模型对这首的**把握程度**: 最高票组的占比（0~1）.
         *
         * 值越大 = 越多窗口落在同一个情绪组 = 模型越确定.
         * 值越小 = 票摊在多个组之间 = 模型自己也没把握.
         *
         * 无有效窗(全近零)返回 0f —— 没有任何结论, 等于最没把握.
         */
        fun confidenceOf(
            curve: List<Pair<Float, Float>>,
            anchors: Map<EmotionGroup, Pair<Float, Float>>,
        ): Float = voteRatios(curve, anchors).firstOrNull()?.second ?: 0f

        /**
         * 自动分析展示词(组代表词列表).
         *
         * [modelVersion] 决定用哪套锚点 —— 曲线和锚点必须同坐标系.
         */
        fun headlineTagsFor(
            curve: List<Pair<Float, Float>>,
            modelVersion: String,
        ): List<String> =
            categoriesFor(curve, anchorsFor(modelVersion)).map { it.first.headline }

        /**
         * 用户勾选词 → 平均坐标(组锚点均值).
         *
         * [anchors] 要与该歌曲线的坐标系一致, 这样用户点与曲线画在同一张 V-A 图上.
         */
        fun avgOfWords(
            words: List<String>,
            anchors: Map<EmotionGroup, Pair<Float, Float>> = CURRENT_ANCHORS,
        ): Pair<Float, Float>? {
            val groups = words.mapNotNull { groupOf(it) }.distinct()
            if (groups.isEmpty()) return null
            return groups.map { anchors.getValue(it).first }.average().toFloat() to
                groups.map { anchors.getValue(it).second }.average().toFloat()
        }
    }
}
