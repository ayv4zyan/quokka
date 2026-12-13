package app.quokka.reader.chrome

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.quokka.R
import app.quokka.readingTime
import app.quokka.style.BookTitle
import app.quokka.style.FaceFonts
import app.quokka.style.floatingPillSurface
import kotlin.math.roundToInt

/**
 * Everything around the text: the bottom bar in the thumb zone and the scrubber on the right
 * edge. Both come and go together with the status bar, sliding with the reader's scroll, and
 * never move the text. The book's titles on them are set in the reader's face, [fonts].
 *
 * [onContents] opens the contents from the chapter title in the bar, or is null when the book has
 * no contents worth a list. [actions] are the feature buttons at the right of the bar, one per
 * feature.
 */
@Composable
fun ReaderChrome(
    state: ChromeState,
    page: Color,
    fonts: FaceFonts,
    onLibrary: () -> Unit,
    onContents: (() -> Unit)?,
    modifier: Modifier = Modifier,
    actions: @Composable RowScope.() -> Unit = {},
) {
    // Out of sight, the chrome leaves the screen entirely, so neither touch nor TalkBack finds it.
    // How far it is in is read only while drawing, so sliding it never composes it again.
    val onScreen by remember(state) { derivedStateOf { state.revealed > 0f } }
    val scrubbing = state.scrubbing >= 0
    // The bar grows with the system's text size, and the scrubber's track ends above it.
    var barHeight by remember { mutableStateOf(BAR_HEIGHT) }
    val onBarHeight = remember { { height: Dp -> barHeight = height } }
    // Tags double as resource ids, so UI Automator finds the chrome the way it finds views.
    Box(modifier.fillMaxSize().semantics { testTagsAsResourceId = true }) {
        if (onScreen) {
            Box(
                Modifier
                    .align(Alignment.BottomCenter)
                    .onSizeChanged { state.barMeasured(it.height) }
                    .graphicsLayer { translationY = ((1f - state.revealed) + state.backProgress * BACK_SHIFT) * size.height },
            ) {
                BottomBar(state, page, fonts, onLibrary, onContents, onBarHeight, actions)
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
                Scrubber(state, fonts, barHeight)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BottomBar(
    state: ChromeState,
    page: Color,
    fonts: FaceFonts,
    onLibrary: () -> Unit,
    onContents: (() -> Unit)?,
    onHeight: (Dp) -> Unit,
    actions: @Composable RowScope.() -> Unit,
) {
    val bar = page.copy(alpha = BAR_ALPHA)
    val fade = remember(bar) { Brush.verticalGradient(listOf(bar.copy(alpha = 0f), bar)) }
    val density = LocalDensity.current
    Column(Modifier.fillMaxWidth()) {
        // The text dissolves into the bar instead of meeting an edge.
        Box(Modifier.fillMaxWidth().height(BAR_FADE).background(fade))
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
                    // As tall as a large system text size needs for the title and the time left, never shorter than a bar.
                    .heightIn(min = BAR_HEIGHT)
                    .onSizeChanged { with(density) { onHeight(it.height.toDp()) } }
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onLibrary, modifier = Modifier.testTag(TAG_LIBRARY)) {
                    Icon(painterResource(R.drawable.ic_library), contentDescription = stringResource(R.string.library))
                }
                // TalkBack reads the title and the time left one after the other. A tap on either opens the contents.
                val contentsLabel = stringResource(R.string.access_open_contents)
                Column(
                    Modifier
                        .weight(1f)
                        .padding(vertical = TITLE_GAP)
                        .clip(RoundedCornerShape(TITLE_CORNER))
                        .then(if (onContents == null) Modifier else Modifier.clickable(onClickLabel = contentsLabel, role = Role.Button, onClick = onContents))
                        .heightIn(min = BAR_HEIGHT - TITLE_GAP * 2)
                        .padding(horizontal = 8.dp)
                        .semantics { isTraversalGroup = true },
                    verticalArrangement = Arrangement.Center,
                ) {
                    BookTitle(
                        state.sections[state.section].title,
                        fonts,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.testTag(TAG_TITLE),
                    )
                    Text(
                        if (state.finished) stringResource(R.string.book_finished) else timeLeft(state.minutesLeft, wholeBook = state.sections.size == 1),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        // At a large system text size the time left takes a second line rather than losing its last words.
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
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
 * Dragging it moves through the book live, with a bubble naming the section under it, over marks
 * where sections start: a long one for each part, and a short one for each chapter there is room
 * for. Near a section's start, drawn or not, the handle snaps to it and the text to its first line.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Scrubber(state: ChromeState, fonts: FaceFonts, barHeight: Dp) {
    val haptics = LocalHapticFeedback.current
    val density = LocalDensity.current
    val dragging = state.scrubbing >= 0
    val description = stringResource(R.string.scrubber)
    // Accessibility hears whole percents, so the handle moving under the text doesn't flood it with changes.
    val percent by remember { derivedStateOf { (state.handle * 100).roundToInt() } }
    var track by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var target by remember { mutableStateOf<LayoutCoordinates?>(null) }
    // The marks come and go with the bubble, and keep their places while they fade out.
    val marksShown by animateFloatAsState(if (dragging) 1f else 0f, tween(BUBBLE_MS), label = "marks")
    val marks = remember { mutableStateOf(state.marks) }
    if (state.marks.isNotEmpty()) marks.value = state.marks
    val markColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = MARK_ALPHA)

    Box(
        Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.statusBarsIgnoringVisibility.union(WindowInsets.displayCutout))
            .windowInsetsPadding(WindowInsets.navigationBarsIgnoringVisibility)
            .padding(top = TRACK_GAP, bottom = barHeight + TRACK_GAP)
            .onGloballyPositioned { track = it }
            .drawWithCache {
                // Under the handle, on the line its center travels, so a handle snapped to a mark sits centered on it.
                val handleHalf = TARGET_HEIGHT.toPx() / 2
                val travel = size.height - 2 * handleHalf
                val at = marks.value
                val drawn = drawn(at, state.parts, if (travel > 0) MARK_GAP.toPx() / travel else Float.POSITIVE_INFINITY)
                val x = size.width - HANDLE_INSET.toPx() - HANDLE_WIDTH_DRAGGING.toPx() / 2
                val chapter = Size(MARK_WIDTH.toPx(), MARK_HEIGHT.toPx())
                val part = Size(PART_MARK_WIDTH.toPx(), MARK_HEIGHT.toPx())
                val corner = CornerRadius(MARK_HEIGHT.toPx() / 2)
                onDrawBehind {
                    if (marksShown == 0f) return@onDrawBehind
                    for (section in at.indices) {
                        if (!drawn[section]) continue
                        val mark = if (state.parts[section]) part else chapter
                        val y = handleHalf + at[section] * travel
                        drawRoundRect(markColor, Offset(x - mark.width / 2, y - mark.height / 2), mark, corner, alpha = marksShown)
                    }
                }
            },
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
                // Keeps the last section while it fades out.
                val shown = remember { mutableStateOf(state.sections[state.section]) }
                if (dragging) shown.value = state.sections[state.scrubbing]
                val section = shown.value
                val color = MaterialTheme.colorScheme.onPrimaryContainer
                // The part above the chapter, so War and Peace's seventeen chapters I are never in doubt; TalkBack hears both.
                Column(
                    Modifier
                        .widthIn(max = BUBBLE_WIDTH)
                        .floatingPillSurface(RoundedCornerShape(BUBBLE_CORNER), MaterialTheme.colorScheme.primaryContainer)
                        .padding(horizontal = 20.dp, vertical = 10.dp)
                        .clearAndSetSemantics {
                            text = AnnotatedString(section.label)
                            testTag = TAG_BUBBLE
                        },
                ) {
                    section.parent?.let { part ->
                        BookTitle(part, fonts, style = MaterialTheme.typography.labelMedium, color = color.copy(alpha = PART_ALPHA))
                    }
                    BookTitle(section.title, fonts, style = MaterialTheme.typography.titleMedium, color = color, maxLines = 2)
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
                            // TalkBack sets the place exactly; there is no finger to snap.
                            state.scrubTo(value, haptics, within = 0f)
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
                            val within = SNAP_RADIUS.toPx() / travel
                            val startY = onTrack(down.position.y)
                            val startHandle = state.handle
                            state.startScrub()
                            try {
                                drag(down.id) { change ->
                                    change.consume()
                                    state.scrubTo(startHandle + (onTrack(change.position.y) - startY) / travel, haptics, within)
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

/** A bubble of one line is a pill; with the part above the chapter, its corners stay as round. */
private val BUBBLE_CORNER = 24.dp

/** The part in the bubble is quieter than the chapter under it. */
private const val PART_ALPHA = 0.72f

/**
 * A section's mark on the track: a short dash, narrower than the handle that covers it, and a longer
 * one where a part begins, so a long book's parts read as a ruler. Marks closer than [MARK_GAP] to
 * one already drawn give way.
 */
private val MARK_WIDTH = 4.dp
private val PART_MARK_WIDTH = 10.dp
private val MARK_HEIGHT = 2.dp
private val MARK_GAP = 8.dp
private const val MARK_ALPHA = 0.5f

/** How near a mark the handle has to come to snap to it. */
private val SNAP_RADIUS = 6.dp

/** The chapter title's touch target is as tall as the bar's buttons, with a soft corner for its ripple. */
private val TITLE_GAP = 8.dp
private val TITLE_CORNER = 12.dp

const val TAG_BAR = "chrome"
const val TAG_LIBRARY = "library"
const val TAG_TITLE = "chapter-title"
const val TAG_TIME_LEFT = "time-left"
const val TAG_SCRUBBER = "scrubber"
const val TAG_BUBBLE = "scrub-bubble"
