package io.github.somecomputerguy.obsremote.ui

import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import io.github.somecomputerguy.obsremote.R
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val HOLD_TICK_MS = 16L

internal fun moveScene(list: List<String>, from: Int, to: Int): List<String> {
    if (list.isEmpty()) return emptyList()
    val safeFrom = from.coerceIn(0, list.lastIndex)
    val safeTo = to.coerceIn(0, list.lastIndex)
    if (safeFrom == safeTo) return list.toList()
    val copy = list.toMutableList()
    val item = copy.removeAt(safeFrom)
    copy.add(safeTo, item)
    return copy
}

internal fun clampDragRemainder(accumulated: Float, rowHeight: Float): Float =
    if (rowHeight <= 0f) 0f else accumulated.coerceIn(-rowHeight / 2f, rowHeight / 2f)

internal fun canCommitHold(
    secondFingerDown: Boolean,
    withinSlop: Boolean,
    scrollInProgress: Boolean,
    dragging: Boolean,
    alreadyCommitted: Boolean,
): Boolean = !secondFingerDown && withinSlop && !scrollInProgress && !dragging && !alreadyCommitted

@Composable
fun SceneList(
    scenes: List<String>,
    programScene: String?,
    enabled: Boolean,
    onSceneClick: (String) -> Unit,
    onOrderChanged: (List<String>) -> Unit,
    modifier: Modifier = Modifier,
    emptyText: String = "",
    holdDelayMs: Int = 500,
) {
    if (scenes.isEmpty()) {
        Box(modifier, contentAlignment = Alignment.Center) {
            Text(emptyText, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }
    val scenesState by rememberUpdatedState(scenes)
    val latestOnOrderChanged by rememberUpdatedState(onOrderChanged)
    val heights = remember { mutableStateMapOf<String, Int>() }
    var draggingName by remember { mutableStateOf<String?>(null) }
    var draggingDy by remember { mutableFloatStateOf(0f) }
    // Working order updated synchronously on each drag event: scenesState only refreshes on
    // recomposition, so a fast drag crossing two thresholds rebuilds from the same stale
    // snapshot and loses a step unless steps accumulate here first.
    var dragOrder by remember { mutableStateOf<List<String>?>(null) }
    LaunchedEffect(scenes) {
        if (draggingName != null && draggingName !in scenes) {
            draggingName = null
            draggingDy = 0f
            dragOrder = null
        }
    }
    val listState = rememberLazyListState()

    LazyColumn(state = listState, modifier = modifier) {
        item {
            val holdHintText = stringResource(R.string.scene_list_hold_hint)
            val tapHintText = stringResource(R.string.scene_list_tap_hint)
            Text(
                if (holdDelayMs > 0) holdHintText else tapHintText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }
        itemsIndexed(scenes, key = { _, name -> name }) { index, name ->
            val isProgram = name == programScene
            val isDragging = draggingName == name
            val liveText = stringResource(R.string.live)
            val holdHint = stringResource(R.string.scene_hold_hint)
            val tapHint = stringResource(R.string.scene_list_tap_hint)
            val notConnectedText = stringResource(R.string.not_connected)
            val switchLabel = stringResource(R.string.scene_switch_action)
            val moveUpLabel = stringResource(R.string.scene_move_up)
            val moveDownLabel = stringResource(R.string.scene_move_down)
            var holdProgress by remember(name) { mutableFloatStateOf(0f) }
            val haptic = LocalHapticFeedback.current
            val gestureScope = rememberCoroutineScope()
            val latestOnSceneClick by rememberUpdatedState(onSceneClick)
            val focusSource = remember { MutableInteractionSource() }
            val rowFocused by focusSource.collectIsFocusedAsState()

            val accessibilityActions = buildList {
                if (index > 0) {
                    add(CustomAccessibilityAction(moveUpLabel) {
                        val current = scenesState
                        val currentIndex = current.indexOf(name)
                        if (currentIndex > 0) {
                            onOrderChanged(moveScene(current, currentIndex, currentIndex - 1))
                            true
                        } else {
                            false
                        }
                    })
                }
                if (index < scenes.lastIndex) {
                    add(CustomAccessibilityAction(moveDownLabel) {
                        val current = scenesState
                        val currentIndex = current.indexOf(name)
                        if (currentIndex in 0 until current.lastIndex) {
                            onOrderChanged(moveScene(current, currentIndex, currentIndex + 1))
                            true
                        } else {
                            false
                        }
                    })
                }
            }

            Box(
                modifier = Modifier
                    .then(if (isDragging) Modifier else Modifier.animateItem())
                    .fillMaxWidth()
                    .background(
                        if (isProgram) MaterialTheme.colorScheme.primaryContainer
                        else MaterialTheme.colorScheme.surface,
                    )
                    .onSizeChanged { heights[name] = it.height }
                    .zIndex(if (isDragging) 1f else 0f)
                    .graphicsLayer { translationY = if (isDragging) draggingDy else 0f },
            ) {
                if (holdProgress > 0f && !isProgram) {
                    Box(
                        Modifier
                            .matchParentSize()
                            .fillMaxWidth(holdProgress)
                            .fillMaxHeight()
                            .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f)),
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 56.dp),
                ) {
                    Box(
                        Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .focusable(enabled = !isProgram && enabled, interactionSource = focusSource)
                            .onKeyEvent { event ->
                                if (!isProgram && enabled && event.type == KeyEventType.KeyDown &&
                                    (event.key == Key.Enter || event.key == Key.NumPadEnter || event.key == Key.Spacebar)
                                ) {
                                    onSceneClick(name)
                                    true
                                } else false
                            }
                            .border(if (rowFocused) 2.dp else 0.dp, MaterialTheme.colorScheme.primary)
                            .pointerInput(name, enabled, isProgram, holdDelayMs) {
                                if (!enabled || isProgram) return@pointerInput
                                val holdMs = holdDelayMs.toLong().coerceIn(0L, 1000L)
                                val slopLimit = viewConfiguration.touchSlop
                                awaitEachGesture {
                                    val down = awaitPointerEvent().changes.firstOrNull()
                                        ?: return@awaitEachGesture
                                    val startMs = down.uptimeMillis
                                    val startPos = down.position
                                    var committed = false

                                    fun commit() {
                                        holdProgress = 1f
                                        committed = true
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        latestOnSceneClick(name)
                                    }

                                    var lastChange = down
                                    var secondFingerSeen = false
                                    var gestureInvalid = false
                                    var holdTimer: Job? = null
                                    if (holdMs > 0L) {
                                        holdTimer = gestureScope.launch {
                                            while (true) {
                                                delay(HOLD_TICK_MS)
                                                if (gestureInvalid || committed) break
                                                val elapsed = SystemClock.uptimeMillis() - startMs
                                                if (elapsed >= holdMs) {
                                                    if (lastChange.pressed && canCommitHold(
                                                            secondFingerSeen,
                                                            (lastChange.position - startPos).getDistance() <= slopLimit,
                                                            listState.isScrollInProgress,
                                                            draggingName != null,
                                                            committed,
                                                        )
                                                    ) commit()
                                                    break
                                                }
                                                holdProgress = (elapsed.toFloat() / holdMs).coerceIn(0f, 1f)
                                            }
                                        }
                                    }

                                    try {
                                        while (true) {
                                            if (committed) {
                                                val event = awaitPointerEvent()
                                                val change = event.changes.firstOrNull { it.id == down.id }
                                                    ?: event.changes.firstOrNull()
                                                if (change == null || !change.pressed) break
                                                continue
                                            }
                                            if (holdMs == 0L) {
                                                val tapEvent = awaitPointerEvent()
                                                val tapChange = tapEvent.changes.firstOrNull { it.id == down.id }
                                                    ?: tapEvent.changes.firstOrNull()
                                                    ?: break
                                                if (tapEvent.changes.any { it.id != down.id && it.pressed }) break
                                                if (!tapChange.pressed) {
                                                    if ((tapChange.position - startPos).getDistance() <= slopLimit &&
                                                        !listState.isScrollInProgress && draggingName == null
                                                    ) {
                                                        committed = true
                                                        latestOnSceneClick(name)
                                                    }
                                                    break
                                                }
                                                if ((tapChange.position - startPos).getDistance() > slopLimit) break
                                                continue
                                            }
                                            if (listState.isScrollInProgress || draggingName != null) break
                                            val event = awaitPointerEvent()
                                            val change = event.changes.firstOrNull { it.id == down.id }
                                                ?: event.changes.firstOrNull()
                                                ?: break
                                            lastChange = change
                                            if (event.changes.any { it.id != down.id && it.pressed }) {
                                                secondFingerSeen = true; gestureInvalid = true; break
                                            }
                                            val elapsed = change.uptimeMillis - startMs
                                            val withinSlop = (change.position - startPos).getDistance() <= slopLimit
                                            if (!change.pressed) {
                                                if (elapsed >= holdMs && canCommitHold(secondFingerSeen, withinSlop, listState.isScrollInProgress, draggingName != null, committed)) commit()
                                                break
                                            }
                                            if (!withinSlop) { gestureInvalid = true; break }
                                            if (elapsed >= holdMs) {
                                                if (listState.isScrollInProgress || draggingName != null) break
                                                if (canCommitHold(secondFingerSeen, withinSlop, listState.isScrollInProgress, draggingName != null, committed)) commit()
                                            } else {
                                                holdProgress = (elapsed.toFloat() / holdMs).coerceIn(0f, 1f)
                                            }
                                        }
                                    } finally {
                                        holdTimer?.cancel()
                                        holdProgress = 0f
                                    }
                                }
                            }
                            .semantics(mergeDescendants = true) {
                                contentDescription = name
                                if (isProgram) {
                                    selected = true
                                    stateDescription = liveText
                                    customActions = accessibilityActions
                                } else {
                                    stateDescription = if (enabled) (if (holdDelayMs > 0) holdHint else tapHint) else notConnectedText
                                    if (enabled) {
                                        onClick(label = switchLabel) {
                                            onSceneClick(name)
                                            true
                                        }
                                    }
                                    customActions = accessibilityActions
                                }
                            },
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                        ) {
                            if (isProgram) {
                                Icon(
                                    Icons.Default.Check,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.size(18.dp),
                                )
                            } else {
                                Box(Modifier.size(18.dp))
                            }
                            Text(
                                name,
                                style = MaterialTheme.typography.bodyLarge,
                                color = if (isProgram) {
                                    MaterialTheme.colorScheme.onPrimaryContainer
                                } else if (enabled) {
                                    MaterialTheme.colorScheme.onSurface
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f).padding(horizontal = 4.dp),
                            )
                            if (isProgram) {
                                Text(
                                    liveText,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                )
                            }
                        }
                    }
                    Box(
                        Modifier
                            .width(48.dp)
                            .fillMaxHeight()
                            .heightIn(min = 56.dp)
                            .pointerInput(name) {
                                detectDragGestures(
                                    onDragStart = {
                                        draggingName = name
                                        draggingDy = 0f
                                        dragOrder = scenesState
                                    },
                                    onDragEnd = {
                                        draggingName = null
                                        draggingDy = 0f
                                        dragOrder = null
                                    },
                                    onDragCancel = {
                                        draggingName = null
                                        draggingDy = 0f
                                        dragOrder = null
                                    },
                                    onDrag = { change, dragAmount ->
                                        change.consume()
                                        val current = dragOrder?.takeIf { name in it } ?: scenesState
                                        if (current.indexOf(name) < 0) {
                                            draggingName = null
                                            draggingDy = 0f
                                            dragOrder = null
                                        } else {
                                            val rowHeight = heights[name]?.toFloat() ?: 0f
                                            var working = current
                                            var accumulated = draggingDy + dragAmount.y
                                            if (rowHeight > 0f) {
                                                val half = rowHeight / 2f
                                                while (accumulated >= half) {
                                                    val currentIndex = working.indexOf(name)
                                                    if (currentIndex < 0 || currentIndex >= working.lastIndex) break
                                                    working = moveScene(working, currentIndex, currentIndex + 1)
                                                    dragOrder = working
                                                    latestOnOrderChanged(working)
                                                    accumulated -= rowHeight
                                                }
                                                while (accumulated <= -half) {
                                                    val currentIndex = working.indexOf(name)
                                                    if (currentIndex <= 0) break
                                                    working = moveScene(working, currentIndex, currentIndex - 1)
                                                    dragOrder = working
                                                    latestOnOrderChanged(working)
                                                    accumulated += rowHeight
                                                }
                                            }
                                            dragOrder = working
                                            draggingDy = clampDragRemainder(accumulated, rowHeight)
                                        }
                                    },
                                )
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            Icons.Default.Menu,
                            contentDescription = null,
                            tint = if (isProgram) {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }
                }
            }
        }
    }
}
