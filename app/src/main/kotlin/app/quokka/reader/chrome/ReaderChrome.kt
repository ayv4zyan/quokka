package app.quokka.reader.chrome

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsIgnoringVisibility
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.quokka.R
import app.quokka.readingTime
import app.quokka.style.chromeBarColor
import app.quokka.style.floatingPillSurface
import app.quokka.style.surfaceEdgeColor
import kotlin.math.roundToInt

/**
 * Everything around the text: the bottom bar in the thumb zone and the scrubber on the right
 * edge. Both come and go together with the status bar, sliding with the reader's scroll, and
 * never move the text.
 *
 * [actions] are the feature buttons at the right of the bar, one per feature.
 */
@Composable
fun ReaderChrome(
    state: ChromeState,
    onLibrary: () -> Unit,
    modifier: Modifier = Modifier,
    actions: @Composable RowScope.() -> Unit = {},
) {
    // Out of sight, the chrome leaves the screen entirely, so neither touch nor TalkBack finds it.
    // How far it is in is read only while drawing, so sliding it never composes it again.
    val onScreen by remember(state) { derivedStateOf { state.revealed > 0f } }
    val scrubbing = state.scrubbing >= 0
    // Tags double as resource ids, so UI Automator finds the chrome the way it finds views.
    Box(modifier.fillMaxSize().semantics { testTagsAsResourceId = true }) {
        if (onScreen) {
            Box(
                Modifier
                    .align(Alignment.BottomCenter)
                    .onSizeChanged { state.barMeasured(it.height) }
                    .graphicsLayer { translationY = ((1f - state.revealed) + state.backProgress * BACK_SHIFT) * size.height },
            ) {
                BottomBar(state, onLibrary, actions)
            }
        }
        if (onScreen || scrubbing) {
            Box(
                Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        // A drag on the handle holds the scrubber in, whatever the rest of the chrome does.
                        val revealed = if (state.scrubbing >= 0) 1f else state.revealed
                        translationX = (1f - revealed) * SCRUBBER_SHIFT.toPx()
                        alpha = revealed * (1f - state.backProgress * BACK_FADE)
                    },
            ) {
                Scrubber(state)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BottomBar(state: ChromeState, onLibrary: () -> Unit, actions: @Composable RowScope.() -> Unit) {
    val dark = isSystemInDarkTheme()
    val shadow = Color.Black.copy(alpha = if (dark) BAR_SHADOW_DARK else BAR_SHADOW_LIGHT)
    Column(Modifier.fillMaxWidth()) {
        // Soft upward cast shadow so the bar clearly sits one layer above the scrolling text.
        Box(Modifier.fillMaxWidth().height(BAR_SHADOW_HEIGHT).background(Brush.verticalGradient(listOf(Color.Transparent, shadow))))
        HorizontalDivider(thickness = 1.dp, color = surfaceEdgeColor())
        // Every button on the bar, the features' too, takes its icon color from here.
        Surface(
            color = chromeBarColor(),
            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag(TAG_BAR).onGloballyPositioned { state.barPlaced(it.positionInWindow().y.roundToInt()) },
        ) {
            Row(
                Modifier
                    .windowInsetsPadding(WindowInsets.navigationBarsIgnoringVisibility)
                    .fillMaxWidth()
                    .height(BAR_HEIGHT)
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onLibrary, modifier = Modifier.testTag(TAG_LIBRARY)) {
                    Icon(painterResource(R.drawable.ic_library), contentDescription = stringResource(R.string.library))
                }
                // TalkBack reads the title and the time left one after the other.
                Column(Modifier.weight(1f).padding(horizontal = 8.dp).semantics { isTraversalGroup = true }, verticalArrangement = Arrangement.Center) {
                    Text(
                        state.sections[state.section].title,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag(TAG_TITLE),
                    )
                    Text(
                        if (state.finished) stringResource(R.string.book_finished) else timeLeft(state.minutesLeft, wholeBook = state.sections.size == 1),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        modifier = Modifier.testTag(TAG_TIME_LEFT),
                    )
                }
                actions()
            }
        }
    }
}

/** "6 min left in chapter": reading time, never pages. */
@Composable
private fun timeLeft(minutes: Int, wholeBook: Boolean): String =
    stringResource(if (wholeBook) R.string.time_left_in_book else R.string.time_left_in_chapter, readingTime(minutes))

/**
 * A thin handle on the right edge whose place on its track is the reader's place in the book.
 * Dragging it moves through the book live, with a bubble naming the section under it.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Scrubber(state: ChromeState) {
    val haptics = LocalHapticFeedback.current
    val density = LocalDensity.current
    val dragging = state.scrubbing >= 0
    val description = stringResource(R.string.scrubber)
    // Accessibility hears whole percents, so the handle moving under the text doesn't flood it with changes.
    val percent by remember { derivedStateOf { (state.handle * 100).roundToInt() } }
    var track by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var target by remember { mutableStateOf<LayoutCoordinates?>(null) }

    Box(
        Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.statusBarsIgnoringVisibility.union(WindowInsets.displayCutout))
            .windowInsetsPadding(WindowInsets.navigationBarsIgnoringVisibility)
            .padding(top = TRACK_GAP, bottom = BAR_HEIGHT + TRACK_GAP)
            .onGloballyPositioned { track = it },
    ) {
        Row(
            Modifier
                .align(Alignment.TopEnd)
                .layout { measurable, constraints ->
                    // The handle's center travels the track; the bubble rides beside it.
                    val placeable = measurable.measure(constraints)
                    val handleHalf = with(density) { TARGET_HEIGHT.toPx() } / 2
                    layout(placeable.width, placeable.height) {
                        val center = handleHalf + state.handle * (constraints.maxHeight - 2 * handleHalf)
                        placeable.place(0, (center - placeable.height / 2f).roundToInt())
                    }
                },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AnimatedVisibility(dragging, enter = fadeIn(tween(BUBBLE_MS)) + scaleIn(initialScale = 0.85f), exit = fadeOut(tween(BUBBLE_MS)) + scaleOut(targetScale = 0.85f)) {
                // Keeps the last title while it fades out.
                val title = remember { mutableStateOf("") }
                if (dragging) title.value = state.sections[state.scrubbing].label
                val bubbleShape = RoundedCornerShape(percent = 50)
                val bubbleBorder = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = if (isSystemInDarkTheme()) 0.24f else 0.14f)
                Box(
                    Modifier
                        .widthIn(max = BUBBLE_WIDTH)
                        .floatingPillSurface(bubbleShape, MaterialTheme.colorScheme.primaryContainer, borderColor = bubbleBorder),
                ) {
                    Text(
                        title.value,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp).testTag(TAG_BUBBLE),
                    )
                }
            }
            Box(
                Modifier
                    .size(TARGET_WIDTH, TARGET_HEIGHT)
                    .onGloballyPositioned { target = it }
                    .testTag(TAG_SCRUBBER)
                    .semantics {
                        contentDescription = description
                        // TalkBack hears where the handle is as the section there, as the bubble shows it.
                        stateDescription = state.sections[state.section].label
                        progressBarRangeInfo = ProgressBarRangeInfo(percent / 100f, 0f..1f)
                        setProgress { value ->
                            state.startScrub()
                            state.scrubTo(value, haptics)
                            state.endScrub()
                            true
                        }
                    }
                    .pointerInput(state) {
                        awaitEachGesture {
                            val down = awaitFirstDown()
                            down.consume()
                            val trackCoordinates = track ?: return@awaitEachGesture
                            val targetCoordinates = target ?: return@awaitEachGesture
                            // The handle moves under the finger, so positions are read on the track, which doesn't.
                            fun onTrack(y: Float) = trackCoordinates.localPositionOf(targetCoordinates, Offset(0f, y)).y
                            val travel = trackCoordinates.size.height - targetCoordinates.size.height
                            if (travel <= 0) return@awaitEachGesture
                            val startY = onTrack(down.position.y)
                            val startHandle = state.handle
                            state.startScrub()
                            try {
                                drag(down.id) { change ->
                                    change.consume()
                                    state.scrubTo(startHandle + (onTrack(change.position.y) - startY) / travel, haptics)
                                }
                            } finally {
                                state.endScrub()
                            }
                        }
                    },
                contentAlignment = Alignment.CenterEnd,
            ) {
                Box(
                    Modifier
                        .padding(end = HANDLE_INSET)
                        .size(width = if (dragging) HANDLE_WIDTH_DRAGGING else HANDLE_WIDTH, height = HANDLE_HEIGHT)
                        .background(
                            if (dragging) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                            RoundedCornerShape(percent = 50),
                        ),
                )
            }
        }
    }
}

private const val BUBBLE_MS = 200

/** How far the scrubber slides toward the edge as it goes, fading: its handle leaves the screen. */
private val SCRUBBER_SHIFT = 24.dp

/** How far a back gesture moves the bar down, as a share of its height, and fades the handle, before it lets go. */
private const val BACK_SHIFT = 0.35f
private const val BACK_FADE = 0.6f

private const val BAR_SHADOW_LIGHT = 0.08f
private const val BAR_SHADOW_DARK = 0.36f
private val BAR_HEIGHT = 64.dp
private val BAR_SHADOW_HEIGHT = 12.dp
private val TRACK_GAP = 12.dp
private val TARGET_WIDTH = 40.dp
private val TARGET_HEIGHT = 64.dp
private val HANDLE_WIDTH = 4.dp
private val HANDLE_WIDTH_DRAGGING = 6.dp
private val HANDLE_HEIGHT = 44.dp

/** The handle sits in the page margin, clear of the text. */
private val HANDLE_INSET = 6.dp
private val BUBBLE_WIDTH = 280.dp

const val TAG_BAR = "chrome"
const val TAG_LIBRARY = "library"
const val TAG_TITLE = "chapter-title"
const val TAG_TIME_LEFT = "time-left"
const val TAG_SCRUBBER = "scrubber"
const val TAG_BUBBLE = "scrub-bubble"
