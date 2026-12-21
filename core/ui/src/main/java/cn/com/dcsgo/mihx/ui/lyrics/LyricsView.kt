package cn.com.dcsgo.mihx.ui.lyrics

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.TextDecrease
import androidx.compose.material.icons.filled.TextIncrease
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cn.com.dcsgo.mihx.core.model.Lyrics
import kotlinx.coroutines.flow.StateFlow

/**
 * 歌词展示组件
 *
 * 卡拉OK风格：当前行高亮大号、上下渐隐、自动居中滚动。
 * 点击歌词行可跳转到对应播放位置。
 * 点击空白区域返回封面视图。
 *
 * @param songTitle 歌曲标题
 * @param songArtist 歌曲艺术家
 * @param lyrics 歌词数据
 * @param positionMs 当前播放位置（毫秒）窄流，由本组件内部订阅
 * @param isPlaying 当前是否在播放
 * @param onBackClick 点击返回按钮的回调
 * @param onSeekTo 点击歌词行跳转播放位置的回调
 * @param songKey 歌曲标识：变化时复位歌词列表状态（切歌不沿用上一首的滚动位置）
 * @param isLoading 歌词是否正在加载：与"确实没有歌词"区分开
 */
@Composable
fun LyricsView(
    songTitle: String,
    songArtist: String,
    lyrics: Lyrics,
    positionMs: StateFlow<Long>,
    isPlaying: Boolean,
    onBackClick: () -> Unit,
    onSeekTo: ((Long) -> Unit)? = null,
    modifier: Modifier = Modifier,
    fontScale: Float = DEFAULT_FONT_SCALE,
    onFontScaleChange: (Float) -> Unit = {},
    songKey: String? = null,
    isLoading: Boolean = false,
) {
    // 切歌时复位列表状态：songKey 变化会重建 LazyListState，避免上一首歌的滚动
    // 位置泄漏到下一首（评审 2026-12-21 · R-76）；未传 songKey 时退化为按歌词内容复位。
    val listState = rememberSaveable(songKey ?: lyrics, saver = LazyListState.Saver) {
        LazyListState()
    }

    // 播放位置窄流：在本叶子节点订阅，随位置推进（200ms/次）只重组歌词高亮内容
    // （评审 2026-11-20 · M-11），而非整个歌词分支整体重组。
    val currentTimeMs by positionMs.collectAsStateWithLifecycle()

    // 系统返回键支持
    BackHandler { onBackClick() }

    // 是否有时间戳歌词（timeMs 不全为 0）：无时间戳时不高亮、不自动滚动、不可点击跳转
    val hasTimestamps = lyrics.hasTimestamps

    // 当前行索引：getCurrentLineIndex 内置 HIGHLIGHT_LEAD_MS 提前量——
    // 行开始唱时恰好滚动到位、高亮过渡完成，而非唱过 ~300ms 后才反应。
    // 无时间戳歌词恒为 -1：不高亮任何行，也不触发自动滚动（评审 2026-12-21 · R-44）。
    val currentLineIndex = lyrics.getCurrentLineIndex(currentTimeMs)

    // 当前行索引变化（或切歌）时，自动把当前行滚到视口中央
    //（用户正在手动滑动时不打断）
    LaunchedEffect(currentLineIndex, listState) {
        if (currentLineIndex < 0 || lyrics.lines.isEmpty()) return@LaunchedEffect
        if (listState.isScrollInProgress) return@LaunchedEffect

        // 顶部有一个 spacer 占位条目，歌词行索引 +1 才是 LazyColumn 的条目索引，
        // 否则首行会滚到 spacer 上（评审 2026-12-21 · R-45）。
        val targetIndex = lyricsScrollTargetIndex(currentLineIndex, LYRICS_TOP_SPACER_ITEM_COUNT)
        if (targetIndex < 0) return@LaunchedEffect

        // 目标行还没进入布局时，先滚到视口顶部，等它被测量后再按视口高度居中
        if (listState.layoutInfo.visibleItemsInfo.none { it.index == targetIndex }) {
            listState.animateScrollToItem(targetIndex, 0)
        }

        val layoutInfo = listState.layoutInfo
        val itemHeight = layoutInfo.visibleItemsInfo.firstOrNull { it.index == targetIndex }?.size ?: 0
        val centeringOffset = lyricsCenteringOffset(layoutInfo.viewportSize.height, itemHeight)
        if (centeringOffset < 0) {
            // Compose 的 scrollOffset 为正表示继续向上滚（目标行部分移出视口），
            // 为负表示目标行位于视口顶部之下——居中要用负偏移。
            listState.animateScrollToItem(targetIndex, centeringOffset)
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface)
    ) {
        if (lyrics.lines.isEmpty()) {
            // 加载中 / 无歌词状态
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) { onBackClick() },
                contentAlignment = Alignment.Center
            ) {
                if (isLoading) {
                    // 加载中：与"确实没有歌词"区分开（评审 2026-12-21 · R-76）
                    CircularProgressIndicator(
                        color = MaterialTheme.colorScheme.primary
                    )
                } else {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Icon(
                            imageVector = Icons.Default.MusicNote,
                            contentDescription = null,
                            modifier = Modifier.size(56.dp),
                            tint = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)
                        )
                        Spacer(modifier = Modifier.height(20.dp))
                        Text(
                            text = "暂无歌词",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "点击任意处返回",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)
                        )
                    }
                }
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .navigationBarsPadding()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(start = 8.dp, end = 24.dp, top = 8.dp, bottom = 8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(
                            onClick = onBackClick
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "返回"
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = songTitle.ifEmpty { "无标题" },
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface,
                                textAlign = TextAlign.Center,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = songArtist.ifEmpty { "未知艺术家" },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                                textAlign = TextAlign.Center,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        // 字号调节按钮
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(
                                onClick = { onFontScaleChange((fontScale - FONT_SCALE_STEP).coerceAtLeast(MIN_FONT_SCALE)) }
                            ) {
                                Icon(
                                    imageVector = Icons.Default.TextDecrease,
                                    contentDescription = "减小字号",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                            IconButton(
                                onClick = { onFontScaleChange(DEFAULT_FONT_SCALE) }
                            ) {
                                Text(
                                    text = "A",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.semantics { contentDescription = "恢复默认字号" }
                                )
                            }
                            IconButton(
                                onClick = { onFontScaleChange((fontScale + FONT_SCALE_STEP).coerceAtMost(MAX_FONT_SCALE)) }
                            ) {
                                Icon(
                                    imageVector = Icons.Default.TextIncrease,
                                    contentDescription = "加大字号",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }
                }

                // 歌词列表区域
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) { onBackClick() }
                ) {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(20.dp)
                    ) {
                        // 顶部间距：让第一行歌词可以从屏幕中下方开始
                        item(key = "lyrics_top_spacer") { Spacer(modifier = Modifier.height(80.dp)) }

                        itemsIndexed(
                            items = lyrics.lines,
                            key = { index, line -> "${line.timeMs}_$index" }
                        ) { index, line ->
                            LyricLineItem(
                                text = line.text,
                                isCurrentLine = index == currentLineIndex,
                                isPastLine = index < currentLineIndex,
                                isNearCurrent = hasTimestamps && (index == currentLineIndex - 1),
                                fontScale = fontScale,
                                onClick = {
                                    if (hasTimestamps && onSeekTo != null && line.timeMs > 0) {
                                        onSeekTo(line.timeMs)
                                    }
                                }
                            )
                        }

                        // 底部间距
                        item(key = "lyrics_bottom_spacer") { Spacer(modifier = Modifier.height(300.dp)) }
                    }

                    // 顶部渐隐遮罩
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(60.dp)
                            .align(Alignment.TopCenter)
                            .background(
                                brush = Brush.verticalGradient(
                                    colors = listOf(
                                        MaterialTheme.colorScheme.surface,
                                        Color.Transparent
                                    )
                                )
                            )
                    )

                    // 底部渐隐遮罩
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(120.dp)
                            .align(Alignment.BottomCenter)
                            .background(
                                brush = Brush.verticalGradient(
                                    colors = listOf(
                                        Color.Transparent,
                                        MaterialTheme.colorScheme.surface
                                    )
                                )
                            )
                    )
                }
            }
        }
    }
}

/**
 * 单行歌词组件
 *
 * 当前行：大号、加粗、主题色、全不透明
 * 前一行：稍微大一点、半透明（过渡效果）
 * 过去行：小号、低透明度
 * 未来行：小号、中等透明度
 */
@Composable
private fun LyricLineItem(
    text: String,
    isCurrentLine: Boolean,
    isPastLine: Boolean,
    isNearCurrent: Boolean = false,
    fontScale: Float = DEFAULT_FONT_SCALE,
    onClick: (() -> Unit)? = null
) {
    // 不透明度动画（设计三态：当前行全不透明、已唱 text2 清晰、未唱 text2 弱化）
    val alpha by animateFloatAsState(
        targetValue = when {
            isCurrentLine -> 1f
            isPastLine -> 0.85f
            else -> 0.45f
        },
        animationSpec = tween(durationMillis = 400),
        label = "lyric_alpha"
    )

    // 字号动画（乘以缩放倍率；当前行 20sp 对齐设计 Lyric Active）
    val fontSize by animateFloatAsState(
        targetValue = when {
            isCurrentLine -> 20f * fontScale
            isNearCurrent -> 17f * fontScale
            else -> 15f * fontScale
        },
        animationSpec = tween(durationMillis = 400),
        label = "lyric_size"
    )

    // 字重：当前行 ExtraBold(800)，其余 Normal
    val fontWeight = if (isCurrentLine) FontWeight.ExtraBold else FontWeight.Normal

    // 颜色：当前行强调色（accent），已唱/未唱统一次级文字色（text2），靠透明度区分强弱
    val textColor = if (isCurrentLine) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }

    Text(
        text = text,
        modifier = Modifier
            .fillMaxWidth(0.85f)
            .alpha(alpha)
            .then(
                if (onClick != null) {
                    Modifier.clickable { onClick() }
                } else {
                    Modifier
                }
            ),
        style = MaterialTheme.typography.bodyLarge.copy(
            fontSize = fontSize.sp,
            fontWeight = fontWeight,
            lineHeight = (fontSize * 1.6f).sp
        ),
        color = textColor,
        textAlign = TextAlign.Center,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis
    )
}

/**
 * 计算歌词自动滚动的目标条目索引。
 *
 * LazyColumn 顶部有一个 spacer 占位条目，歌词行索引必须加上占位条目数才是真正的
 * 条目索引，否则首行会滚到 spacer 上（评审 2026-12-21 · R-45）。
 *
 * @param currentLineIndex 当前歌词行索引；小于 0（无时间戳歌词）时不滚动
 * @param spacerItemCount 列表顶部的占位条目数
 * @return 目标条目索引；不需要滚动时返回 -1
 */
internal fun lyricsScrollTargetIndex(currentLineIndex: Int, spacerItemCount: Int): Int {
    if (currentLineIndex < 0) return -1
    return currentLineIndex + spacerItemCount
}

/**
 * 计算把当前歌词行放到视口中央所需的滚动偏移。
 *
 * 目标行顶部距视口顶部应为 (viewportHeight - itemHeight) / 2；Compose 的 scrollOffset
 * 为正表示继续向上滚（目标行部分移出视口），为负表示目标行位于视口顶部之下，
 * 因此这里返回负值。
 *
 * @param viewportHeightPx 视口高度（像素）
 * @param itemHeightPx 目标行高度（像素），未知时传 0
 * @return 传给 animateScrollToItem 的偏移量（<= 0）
 */
internal fun lyricsCenteringOffset(viewportHeightPx: Int, itemHeightPx: Int): Int {
    val topGap = (viewportHeightPx - itemHeightPx) / 2
    return -topGap.coerceAtLeast(0)
}

/** LazyColumn 顶部的占位条目（spacer）数量：歌词行索引需加上它才是条目索引。 */
private const val LYRICS_TOP_SPACER_ITEM_COUNT = 1

private const val DEFAULT_FONT_SCALE = 1f
private const val MIN_FONT_SCALE = 0.7f
private const val MAX_FONT_SCALE = 1.8f
private const val FONT_SCALE_STEP = 0.1f
