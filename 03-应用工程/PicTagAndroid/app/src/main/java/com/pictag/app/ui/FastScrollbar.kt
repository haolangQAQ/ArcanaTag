package com.pictag.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.staggeredgrid.LazyStaggeredGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pictag.app.ui.theme.PicTagType
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Right-edge thumb-draggable fast scrollbar for grids and lists.
 * Appears automatically when scrolling or grabbing the right edge, fades out after 1.4s idle,
 * and shows a floating position bubble while dragging.
 */
@Composable
internal fun FastSideScrollbar(
    state: LazyStaggeredGridState,
    totalCount: Int,
    headerCount: Int = 0,
    minItemCount: Int = 12,
    topPadding: Dp = 8.dp,
    bottomPadding: Dp = 8.dp,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val firstVisible by remember(headerCount) {
        derivedStateOf {
            val itemIdx = state.layoutInfo.visibleItemsInfo
                .firstOrNull { it.index >= headerCount }
                ?.index ?: state.firstVisibleItemIndex
            (itemIdx - headerCount).coerceAtLeast(0)
        }
    }
    val visibleCount by remember(headerCount) {
        derivedStateOf {
            state.layoutInfo.visibleItemsInfo.count { it.index >= headerCount }
        }
    }
    FastScrollbarTrack(
        totalCount = totalCount,
        firstVisible = firstVisible,
        visibleCount = visibleCount,
        minItemCount = minItemCount,
        isScrollInProgress = state.isScrollInProgress,
        onJumpToItem = { targetIdx ->
            scope.launch { state.scrollToItem(targetIdx + headerCount) }
        },
        topPadding = topPadding,
        bottomPadding = bottomPadding,
        modifier = modifier,
    )
}

@Composable
internal fun FastSideScrollbar(
    state: LazyGridState,
    totalCount: Int,
    headerCount: Int = 0,
    minItemCount: Int = 12,
    topPadding: Dp = 8.dp,
    bottomPadding: Dp = 8.dp,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val firstVisible by remember(headerCount) {
        derivedStateOf {
            val itemIdx = state.layoutInfo.visibleItemsInfo
                .firstOrNull { it.index >= headerCount }
                ?.index ?: state.firstVisibleItemIndex
            (itemIdx - headerCount).coerceAtLeast(0)
        }
    }
    val visibleCount by remember(headerCount) {
        derivedStateOf {
            state.layoutInfo.visibleItemsInfo.count { it.index >= headerCount }
        }
    }
    FastScrollbarTrack(
        totalCount = totalCount,
        firstVisible = firstVisible,
        visibleCount = visibleCount,
        minItemCount = minItemCount,
        isScrollInProgress = state.isScrollInProgress,
        onJumpToItem = { targetIdx ->
            scope.launch { state.scrollToItem(targetIdx + headerCount) }
        },
        topPadding = topPadding,
        bottomPadding = bottomPadding,
        modifier = modifier,
    )
}

@Composable
internal fun FastSideScrollbar(
    state: LazyListState,
    totalCount: Int,
    headerCount: Int = 0,
    minItemCount: Int = 12,
    topPadding: Dp = 8.dp,
    bottomPadding: Dp = 8.dp,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val firstVisible by remember(headerCount) {
        derivedStateOf {
            val itemIdx = state.layoutInfo.visibleItemsInfo
                .firstOrNull { it.index >= headerCount }
                ?.index ?: state.firstVisibleItemIndex
            (itemIdx - headerCount).coerceAtLeast(0)
        }
    }
    val visibleCount by remember(headerCount) {
        derivedStateOf {
            state.layoutInfo.visibleItemsInfo.count { it.index >= headerCount }
        }
    }
    FastScrollbarTrack(
        totalCount = totalCount,
        firstVisible = firstVisible,
        visibleCount = visibleCount,
        minItemCount = minItemCount,
        isScrollInProgress = state.isScrollInProgress,
        onJumpToItem = { targetIdx ->
            scope.launch { state.scrollToItem(targetIdx + headerCount) }
        },
        topPadding = topPadding,
        bottomPadding = bottomPadding,
        modifier = modifier,
    )
}

@Composable
private fun FastScrollbarTrack(
    totalCount: Int,
    firstVisible: Int,
    visibleCount: Int,
    minItemCount: Int,
    isScrollInProgress: Boolean,
    onJumpToItem: (Int) -> Unit,
    topPadding: Dp,
    bottomPadding: Dp,
    modifier: Modifier = Modifier,
) {
    if (totalCount < minItemCount || (visibleCount > 0 && totalCount <= visibleCount)) return

    val haptics = LocalHapticFeedback.current
    val density = LocalDensity.current
    var visible by remember { mutableStateOf(false) }
    var dragging by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(0f) }
    var dragTargetIdx by remember { mutableIntStateOf(0) }

    // 静止 1.5s 后自动淡出，绝不常驻遮挡图片主体。
    LaunchedEffect(isScrollInProgress, dragging) {
        if (isScrollInProgress || dragging) {
            visible = true
        } else {
            delay(1500L)
            visible = false
        }
    }

    val trackAlpha by animateFloatAsState(
        targetValue = if (visible) 1f else 0f,
        animationSpec = tween(220),
        label = "fastScrollAlpha",
    )
    // 静止 8dp / 拖动 12dp：再粗一档（用户反馈 6dp 仍然偏细）；触控热区保持 32dp 不变。
    val thumbWidth by animateDpAsState(
        targetValue = if (dragging) 12.dp else 8.dp,
        animationSpec = tween(130),
        label = "fastScrollWidth",
    )

    val maxFirst = (totalCount - visibleCount.coerceAtLeast(1)).coerceAtLeast(1)
    val scrollFraction = (firstVisible.toFloat() / maxFirst.toFloat()).coerceIn(0f, 1f)
    val activeFraction = if (dragging) dragFraction else scrollFraction

    BoxWithConstraints(
        modifier = modifier
            .fillMaxHeight()
            .padding(top = topPadding, bottom = bottomPadding)
            .width(32.dp),
    ) {
        val ratio = visibleCount.coerceAtLeast(1).toFloat() / totalCount.toFloat()
        // 视觉滑块 48~64dp 高：比"细如发丝"的老版本更容易被拇指看到。
        val thumbHeight = (maxHeight * ratio).coerceIn(48.dp, 64.dp)
        val thumbHeightPx = with(density) { thumbHeight.toPx() }
        val trackHeightPx = with(density) { maxHeight.toPx() }
        val maxThumbOffsetPx = (trackHeightPx - thumbHeightPx).coerceAtLeast(1f)
        val thumbOffsetPx = (activeFraction * maxThumbOffsetPx).roundToInt()

        val currentVisible by rememberUpdatedState(visible)
        val currentOnJump by rememberUpdatedState(onJumpToItem)
        val currentThumbHeightPx by rememberUpdatedState(thumbHeightPx)
        val currentMaxThumbOffsetPx by rememberUpdatedState(maxThumbOffsetPx)

        fun fractionFromY(y: Float): Float =
            ((y - currentThumbHeightPx * 0.5f) / currentMaxThumbOffsetPx).coerceIn(0f, 1f)

        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(totalCount) {
                    val slop = viewConfiguration.touchSlop
                    awaitEachGesture {
                        val wasVisibleAtDown = currentVisible
                        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        var isVerticalDrag = false
                        var dxAcc = 0f
                        var dyAcc = 0f
                        var lastStep = -1

                        fun applyFraction(y: Float) {
                            val f = fractionFromY(y)
                            dragFraction = f
                            val targetIdx = (f * (totalCount - 1)).roundToInt().coerceIn(0, totalCount - 1)
                            dragTargetIdx = targetIdx
                            currentOnJump(targetIdx)
                            val step = (f * 50f).roundToInt()
                            if (step != lastStep) {
                                if (lastStep >= 0) {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                }
                                lastStep = step
                            }
                        }

                        try {
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                if (!change.pressed) {
                                    if (!isVerticalDrag && wasVisibleAtDown) {
                                        applyFraction(change.position.y)
                                        change.consume()
                                    }
                                    break
                                }
                                val delta = change.positionChange()
                                dxAcc += delta.x
                                dyAcc += delta.y
                                if (!isVerticalDrag) {
                                    if (abs(dyAcc) > slop && abs(dyAcc) >= abs(dxAcc)) {
                                        isVerticalDrag = true
                                        dragging = true
                                        visible = true
                                        applyFraction(change.position.y)
                                        change.consume()
                                    } else if (abs(dxAcc) > slop * 1.4f && abs(dxAcc) > abs(dyAcc)) {
                                        break
                                    }
                                } else {
                                    applyFraction(change.position.y)
                                    change.consume()
                                }
                            }
                        } finally {
                            if (isVerticalDrag) {
                                dragging = false
                            }
                        }
                    }
                },
        ) {
            if (trackAlpha > 0.01f) {
                // 极淡的轨道：让用户一眼看出"这里有一条可拖的条"，但不抢画面。
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(end = 15.dp)
                        .width(2.dp)
                        .fillMaxHeight()
                        .clip(CircleShape)
                        .background(
                            MaterialTheme.colorScheme.onSurface.copy(alpha = 0.10f * trackAlpha),
                        ),
                )
                // 胶囊滑块：静止 6dp / 拖动 10dp，半透明高对比度。
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(end = 8.dp)
                        .offset { IntOffset(0, thumbOffsetPx) }
                        .width(thumbWidth)
                        .height(thumbHeight)
                        .clip(CircleShape)
                        .background(
                            if (dragging) {
                                MaterialTheme.colorScheme.primary.copy(alpha = 0.96f * trackAlpha)
                            } else {
                                MaterialTheme.colorScheme.onSurface.copy(alpha = 0.62f * trackAlpha)
                            },
                        )
                        .border(
                            width = 0.9.dp,
                            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.55f * trackAlpha),
                            shape = CircleShape,
                        ),
                )
            }
        }

        AnimatedVisibility(
            visible = dragging,
            enter = fadeIn(tween(110)),
            exit = fadeOut(tween(150)),
            modifier = Modifier
                .align(Alignment.TopEnd)
                .offset {
                    val centerOffset = thumbOffsetPx + ((thumbHeightPx - 36f * density.density) * 0.5f).roundToInt()
                    IntOffset((-38f * density.density).roundToInt(), centerOffset.coerceAtLeast(0))
                },
        ) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.inverseSurface.copy(alpha = 0.92f),
                border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)),
            ) {
                Text(
                    text = "${dragTargetIdx + 1} / $totalCount",
                    style = PicTagType.monoNumber.copy(fontSize = 11.sp),
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.inverseOnSurface,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                )
            }
        }
    }
}
