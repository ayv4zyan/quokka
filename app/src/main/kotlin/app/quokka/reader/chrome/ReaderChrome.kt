package app.quokka.reader.chrome

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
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
import androidx.compose.material3.Icon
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
import kotlin.math.roundToInt

/**
 * Everything around the text: the bottom bar in the thumb zone and the scrubber on the right
 * edge. Both come and go together with the system bars, and never move the text.
 *
 * [actions] are the feature buttons at the right of the bar, one per feature.
 */
@Composable
fun ReaderChrome(
    state: ChromeState,
    page: Color,
    onLibrary: () -> Unit,
    modifier: Modifier = Modifier,
    actions: @Composable RowScope.() -> Unit = {},
) {
    // Tags double as resource ids, so UI Automator finds the chrome the way it finds views.
    Box(modifier.fillMaxSize().semantics { testTagsAsResourceId = true }) {
        AnimatedVisibility(
            visible = state.shown && state.ready,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .graphicsLayer { translationY = state.backProgress * size.height * BACK_SHIFT },
            enter = slideInVertically(tween(ENTER_MS, easing = EmphasizedDecelerate)) { it } + fadeIn(tween(ENTER_MS / 2)),
            exit = slideOutVertically(tween(EXIT_MS, easing = EmphasizedAccelerate)) { it } + fadeOut(tween(EXIT_MS)),
        ) {
            BottomBar(state, page, onLibrary, actions)
        }
        AnimatedVisibility(
            visible = (state.shown && state.ready) || state.scrubbing >= 0,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = 1f - state.backProgress * BACK_FADE },
            enter = slideInHorizontally(tween(ENTER_MS, easing = EmphasizedDecelerate)) { it / 2 } + fadeIn(tween(ENTER_MS / 2)),
            exit = slideOutHorizontally(tween(EXIT_MS, easing = EmphasizedAccelerate)) { it / 2 } + fadeOut(tween(EXIT_MS)),
        ) {
            Scrubber(state)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BottomBar(state: ChromeState, page: Color, onLibrary: () -> Unit, actions: @Composable RowScope.() -> Unit) {
    val bar = page.copy(alpha = BAR_ALPHA)
    Column(Modifier.fillMaxWidth()) {
        // The text dissolves into the bar instead of meeting an edge.
        Box(Modifier.fillMaxWidth().height(BAR_FADE).background(Brush.verticalGradient(listOf(bar.copy(alpha = 0f), bar))))
        // Every button on the bar, the features' too, takes its icon color from here.
        Surface(
            color = bar,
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
            AnimatedVisibility(dragging, enter = fadeIn(tween(EXIT_MS)) + scaleIn(initialScale = 0.85f), exit = fadeOut(tween(EXIT_MS)) + scaleOut(targetScale = 0.85f)) {
                // Keeps the last title while it fades out.
                val title = remember { mutableStateOf("") }
                if (dragging) title.value = state.sections[state.scrubbing].label
                Surface(
                    shape = RoundedCornerShape(percent = 50),
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shadowElevation = 3.dp,
                    modifier = Modifier.widthIn(max = BUBBLE_WIDTH),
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

// Material 3 emphasized motion: things arrive decelerating and leave accelerating.
private val EmphasizedDecelerate = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)
private val EmphasizedAccelerate = CubicBezierEasing(0.3f, 0f, 0.8f, 0.15f)
private const val ENTER_MS = 350
private const val EXIT_MS = 200

/** How far a back gesture moves the bar down, as a share of its height, and fades the handle, before it lets go. */
private const val BACK_SHIFT = 0.35f
private const val BACK_FADE = 0.6f

private const val BAR_ALPHA = 0.96f
private val BAR_HEIGHT = 64.dp
private val BAR_FADE = 20.dp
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
