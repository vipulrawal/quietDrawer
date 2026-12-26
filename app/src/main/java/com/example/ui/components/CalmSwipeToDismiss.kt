package com.example.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

enum class CalmSwipeDirection {
    StartToEnd,
    EndToStart,
}

/**
 * Scroll-safe horizontal swipe-to-dismiss container tuned for comfortable one-handed scrolling.
 *
 * Compared to Material 3's default [androidx.compose.material3.SwipeToDismissBox], this prevents
 * accidental diagonal swipes while scrolling vertically by enforcing:
 * 1. A strict horizontal angle lock (`|dx| > |dy| * horizontalDominanceRatio`), immediately
 *    yielding diagonal thumb arcs to the parent [androidx.compose.foundation.lazy.LazyColumn].
 * 2. A deliberate horizontal start threshold (`touchSlop * startSlopMultiplier`).
 * 3. A generous positional commit threshold (default `55%` of row width) and high velocity
 *    requirement (no ultra-sensitive flick dismissals after tiny horizontal nudges).
 * 4. A subtle haptic tick right when crossing the commit threshold so users feel the exact
 *    commit point before releasing.
 */
@Composable
fun CalmSwipeToDismiss(
    modifier: Modifier = Modifier,
    enableStartToEnd: Boolean = true,
    enableEndToStart: Boolean = true,
    positionalThresholdFraction: Float = 0.42f,
    velocityCommitMinFraction: Float = 0.24f,
    horizontalDominanceRatio: Float = 1.55f,
    startSlopMultiplier: Float = 1.25f,
    resetKey: Any? = Unit,
    onDismiss: (CalmSwipeDirection) -> Unit,
    backgroundContent: @Composable BoxScope.(direction: CalmSwipeDirection?, progress: Float, committed: Boolean) -> Unit,
    content: @Composable () -> Unit,
) {
    val density = LocalDensity.current
    val viewConfig = LocalViewConfiguration.current
    val haptics = LocalHapticFeedback.current
    val coroutineScope = rememberCoroutineScope()

    val velocityThresholdPx = remember(density) { with(density) { 900.dp.toPx() } }
    val touchSlop = viewConfig.touchSlop
    val horizontalStartSlop = touchSlop * startSlopMultiplier

    val latestEnableStartToEnd by rememberUpdatedState(enableStartToEnd)
    val latestEnableEndToStart by rememberUpdatedState(enableEndToStart)
    val latestOnDismiss by rememberUpdatedState(onDismiss)
    val latestThresholdFraction by rememberUpdatedState(positionalThresholdFraction)
    val latestVelocityMinFraction by rememberUpdatedState(velocityCommitMinFraction)

    var widthPx by remember { mutableIntStateOf(0) }
    val offsetX = remember { Animatable(0f) }

    // Ensure recycled rows or Undo-restored items always sit cleanly at 0f
    LaunchedEffect(resetKey, enableStartToEnd, enableEndToStart) {
        if (offsetX.value != 0f) {
            offsetX.snapTo(0f)
        }
    }

    val currentOffset = offsetX.value
    val activeDirection = when {
        currentOffset > 0.5f -> CalmSwipeDirection.StartToEnd
        currentOffset < -0.5f -> CalmSwipeDirection.EndToStart
        else -> null
    }
    val progress = if (widthPx > 0) {
        (abs(currentOffset) / (widthPx * positionalThresholdFraction)).coerceIn(0f, 1f)
    } else {
        0f
    }
    val isCommitted = widthPx > 0 && abs(currentOffset) >= widthPx * positionalThresholdFraction

    Box(
        modifier = modifier
            .fillMaxWidth()
            .onSizeChanged { widthPx = it.width }
            .pointerInput(enableStartToEnd, enableEndToStart, touchSlop) {
                if (!enableStartToEnd && !enableEndToStart) return@pointerInput

                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val pointerId = down.id
                    var totalDx = 0f
                    var totalDy = 0f
                    var isHorizontalDrag = false
                    var crossedThresholdHaptic = false
                    val velocityTracker = VelocityTracker()
                    velocityTracker.addPosition(down.uptimeMillis, down.position)

                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Main)
                        val change = event.changes.firstOrNull { it.id == pointerId } ?: break

                        if (!change.pressed) {
                            // Pointer released
                            if (isHorizontalDrag && widthPx > 0) {
                                val currentX = offsetX.value
                                val absX = abs(currentX)
                                val fraction = absX / widthPx.toFloat()
                                val velocityX = velocityTracker.calculateVelocity().x

                                val movingRight = currentX > 0f
                                val canCommitDirection = if (movingRight) {
                                    latestEnableStartToEnd
                                } else {
                                    latestEnableEndToStart
                                }

                                val velocityMatchesDirection =
                                    (movingRight && velocityX > velocityThresholdPx) ||
                                        (!movingRight && velocityX < -velocityThresholdPx)

                                val shouldCommit = canCommitDirection && (
                                    fraction >= latestThresholdFraction ||
                                        (fraction >= latestVelocityMinFraction && velocityMatchesDirection)
                                    )

                                if (shouldCommit) {
                                    val direction = if (movingRight) {
                                        CalmSwipeDirection.StartToEnd
                                    } else {
                                        CalmSwipeDirection.EndToStart
                                    }
                                    val targetExitX = if (movingRight) widthPx.toFloat() else -widthPx.toFloat()
                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    coroutineScope.launch {
                                        offsetX.animateTo(
                                            targetValue = targetExitX,
                                            animationSpec = tween(durationMillis = 160),
                                        )
                                        latestOnDismiss(direction)
                                        // Safety reset in case the caller keeps the item in composition (e.g. Undo / bar)
                                        offsetX.snapTo(0f)
                                    }
                                } else {
                                    coroutineScope.launch {
                                        offsetX.animateTo(
                                            targetValue = 0f,
                                            animationSpec = spring(
                                                dampingRatio = Spring.DampingRatioNoBouncy,
                                                stiffness = Spring.StiffnessMediumLow,
                                            ),
                                        )
                                    }
                                }
                            }
                            break
                        }

                        val delta = change.positionChange()
                        velocityTracker.addPosition(change.uptimeMillis, change.position)

                        if (!isHorizontalDrag) {
                            if (change.isConsumed) break
                            totalDx += delta.x
                            totalDy += delta.y

                            val absDx = abs(totalDx)
                            val absDy = abs(totalDy)

                            // Yield immediately to LazyColumn when gesture trends vertical or diagonal
                            if (absDy > touchSlop && absDx <= absDy * horizontalDominanceRatio) {
                                break
                            }

                            // Only lock onto swipe if movement is clearly horizontal beyond start slop
                            if (absDx > horizontalStartSlop && absDx > absDy * horizontalDominanceRatio) {
                                val wantsRight = totalDx > 0f
                                val allowed = (wantsRight && latestEnableStartToEnd) ||
                                    (!wantsRight && latestEnableEndToStart)
                                if (!allowed) {
                                    break
                                }
                                isHorizontalDrag = true
                                change.consume()
                                val initialOffset = clampSwipeOffset(
                                    target = totalDx,
                                    enableStartToEnd = latestEnableStartToEnd,
                                    enableEndToStart = latestEnableEndToStart,
                                )
                                coroutineScope.launch { offsetX.snapTo(initialOffset) }
                            }
                        } else {
                            change.consume()
                            val nextOffset = clampSwipeOffset(
                                target = offsetX.value + delta.x,
                                enableStartToEnd = latestEnableStartToEnd,
                                enableEndToStart = latestEnableEndToStart,
                            )
                            val commitPx = widthPx * latestThresholdFraction
                            if (commitPx > 0f) {
                                val nowCrossed = abs(nextOffset) >= commitPx
                                if (nowCrossed && !crossedThresholdHaptic) {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    crossedThresholdHaptic = true
                                } else if (!nowCrossed && crossedThresholdHaptic) {
                                    crossedThresholdHaptic = false
                                }
                            }
                            coroutineScope.launch { offsetX.snapTo(nextOffset) }
                        }
                    }

                    // If gesture was cancelled mid-swipe, gently settle back to 0f
                    if (isHorizontalDrag && offsetX.value != 0f) {
                        coroutineScope.launch {
                            if (!offsetX.isRunning) {
                                offsetX.animateTo(
                                    targetValue = 0f,
                                    animationSpec = spring(
                                        dampingRatio = Spring.DampingRatioNoBouncy,
                                        stiffness = Spring.StiffnessMediumLow,
                                    ),
                                )
                            }
                        }
                    }
                }
            },
    ) {
        if (activeDirection != null) {
            Box(modifier = Modifier.matchParentSize()) {
                backgroundContent(activeDirection, progress, isCommitted)
            }
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .offset { IntOffset(x = offsetX.value.roundToInt(), y = 0) },
        ) {
            content()
        }
    }
}

private fun clampSwipeOffset(
    target: Float,
    enableStartToEnd: Boolean,
    enableEndToStart: Boolean,
): Float {
    val minX = if (enableEndToStart) -Float.MAX_VALUE else 0f
    val maxX = if (enableStartToEnd) Float.MAX_VALUE else 0f
    return target.coerceIn(minX, maxX)
}
