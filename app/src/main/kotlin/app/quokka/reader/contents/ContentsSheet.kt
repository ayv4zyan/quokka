package app.quokka.reader.contents

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.dp
import app.quokka.R
import app.quokka.engine.position.Contents.Entry
import app.quokka.readingTime
import app.quokka.style.BookTitle
import app.quokka.style.FaceFonts
import app.quokka.style.SheetDragHandle
import app.quokka.style.SheetShape
import app.quokka.style.modalSheetShadow
import app.quokka.style.sheetContainerColor
import kotlinx.coroutines.launch

/**
 * The book's table of contents, [outline], set like a printed contents page in the reader's face,
 * [fonts]: the book's parts as headings in small capitals, their chapters under them, nested as the
 * book nests them, each entry with the time it takes to read. A part stays at the top while its
 * chapters scroll under it, so seventeen chapters I are never in doubt. The reader's entry,
 * [current], sits in a pill with the time left in it, [minutesLeft], as the bar says it, and is in
 * view as the sheet opens; the entries before it are quieter. Under the title, the time left in the
 * whole book, [minutesLeftInBook], or that the book is [finished]. Tapping an entry goes to its
 * first line while the sheet slides away.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalComposeUiApi::class, ExperimentalFoundationApi::class)
@Composable
fun ContentsSheet(
    outline: List<Entry>,
    current: Int,
    fonts: FaceFonts,
    minutes: (Entry) -> Int,
    minutesLeft: Int,
    minutesLeftInBook: Int,
    finished: Boolean,
    onJump: (Entry) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheet = rememberModalBottomSheetState()
    val scope = rememberCoroutineScope()
    val list = rememberContentsListState(outline, current)
    val container = sheetContainerColor()
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheet,
        shape = SheetShape,
        containerColor = container,
        dragHandle = { SheetDragHandle() },
        // The entries scroll on under the navigation bar, and the last one stops above it.
        contentWindowInsets = { BottomSheetDefaults.windowInsets.only(WindowInsetsSides.Top) },
        modifier = Modifier.modalSheetShadow(sheet).semantics { testTagsAsResourceId = true }.testTag(TAG_CONTENTS_SHEET),
    ) {
        Column(Modifier.padding(start = TEXT_INSET, end = TEXT_INSET, bottom = HEADER_GAP)) {
            Text(stringResource(R.string.contents), style = MaterialTheme.typography.titleLarge)
            Text(
                if (finished) stringResource(R.string.book_finished) else stringResource(R.string.time_left_in_book, readingTime(minutesLeftInBook)),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        LazyColumn(Modifier.fillMaxWidth(), state = list, contentPadding = WindowInsets.navigationBars.asPaddingValues()) {
            outline.forEachIndexed { index, entry ->
                val place = when {
                    index == current -> Place.HERE
                    index < current -> Place.READ
                    else -> Place.AHEAD
                }
                val time = @Composable { if (place == Place.HERE) stringResource(R.string.time_left, readingTime(minutesLeft)) else readingTime(minutes(entry)) }
                val jump: () -> Unit = {
                    onJump(entry)
                    scope.launch { sheet.hide() }.invokeOnCompletion { onDismiss() }
                }
                // Space closes a part's chapters and opens the next part, so parts group what is under them.
                val gapAfter = outline.getOrNull(index + 1)?.let { next -> next.depth == 0 && (next.part || entry.depth > 0) } ?: false
                if (entry.depth > 0) {
                    item(contentType = "entry") { EntryRow(entry, fonts, place, time(), gapAfter, jump) }
                } else {
                    // An entry at the top stays there while what is under it scrolls by, until the next one takes its place.
                    stickyHeader(contentType = if (entry.part) "part" else "entry") {
                        if (entry.part) PartRow(entry, fonts, place, time(), covering(list, index), container, jump) else EntryRow(entry, fonts, place, time(), gapAfter, jump)
                    }
                }
            }
        }
    }
}

/** Where an entry is from the reader: read, the reader's own, or still ahead. */
private enum class Place { READ, HERE, AHEAD }

/** A list that opens at [firstShown], under the part's heading when that entry is inside a part. */
@Composable
private fun rememberContentsListState(outline: List<Entry>, current: Int): LazyListState {
    val first = firstShown(outline, current)
    // An entry inside a part starts under its part's heading, which covers what comes before it.
    val under = if ((outline.getOrNull(first)?.depth ?: 0) > 0) with(LocalDensity.current) { PART_HEIGHT.roundToPx() } else 0
    return rememberLazyListState(initialFirstVisibleItemIndex = first, initialFirstVisibleItemScrollOffset = -under)
}

/**
 * The entry of [outline] at the top of the list as the sheet opens: two before the reader's entry,
 * [current], so the reader sees what came just before, but never above the heading of the part it
 * is in, nor above a part that is the reader's entry itself.
 */
internal fun firstShown(outline: List<Entry>, current: Int): Int {
    val top = (current downTo 0).firstOrNull { outline[it].depth == 0 } ?: 0
    return if (outline[top].part) maxOf(top, current - ABOVE_CURRENT) else (current - ABOVE_CURRENT).coerceAtLeast(0)
}

/** Whether entries scroll under the heading at [index] of the list, staying at its top. */
@Composable
private fun covering(list: LazyListState, index: Int): Boolean {
    val covering by remember(list, index) {
        derivedStateOf { list.firstVisibleItemIndex > index || list.firstVisibleItemIndex == index && list.firstVisibleItemScrollOffset > 0 }
    }
    return covering
}

/**
 * A part of the book as a heading over its chapters: shorter than a chapter, in small capitals, in
 * the sheet's own color so its chapters pass under it, with a hairline under it while they do.
 */
@Composable
private fun PartRow(entry: Entry, fonts: FaceFonts, place: Place, time: String, covering: Boolean, background: Color, onClick: () -> Unit) {
    val edge by animateFloatAsState(if (covering) 1f else 0f, label = "part edge")
    val hairline = MaterialTheme.colorScheme.outlineVariant
    Box(
        Modifier
            .fillMaxWidth()
            .background(background)
            .drawWithContent {
                drawContent()
                if (edge > 0f) {
                    val y = size.height - HAIRLINE.toPx() / 2
                    drawLine(hairline, Offset(0f, y), Offset(size.width, y), HAIRLINE.toPx(), alpha = edge)
                }
            }
            .heightIn(min = PART_HEIGHT)
            .then(rowModifier(entry, place, onClick))
            .semantics { heading() }
            .padding(horizontal = PILL_PADDING),
        contentAlignment = Alignment.CenterStart,
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(TIME_GAP)) {
            val color = if (place == Place.HERE) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.primary
            BookTitle(entry.title, fonts, style = MaterialTheme.typography.titleSmall, color = color, heading = true, modifier = Modifier.weight(1f).alignByBaseline())
            Time(time, place)
        }
    }
}

/** A chapter, or any entry that isn't a part: its title as the book sets it, indented as deep as it is nested. */
@Composable
private fun EntryRow(entry: Entry, fonts: FaceFonts, place: Place, time: String, gapAfter: Boolean, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        // Centered in the row whatever the face's own line spacing, which baseline alignment carries into the line.
        Box(
            Modifier
                .fillMaxWidth()
                .heightIn(min = ROW_HEIGHT)
                .then(rowModifier(entry, place, onClick))
                .padding(horizontal = PILL_PADDING, vertical = ROW_PADDING),
            contentAlignment = Alignment.CenterStart,
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(TIME_GAP)) {
                val color = when (place) {
                    Place.READ -> MaterialTheme.colorScheme.onSurfaceVariant
                    Place.HERE -> MaterialTheme.colorScheme.onSecondaryContainer
                    Place.AHEAD -> MaterialTheme.colorScheme.onSurface
                }
                BookTitle(entry.title, fonts, style = MaterialTheme.typography.bodyLarge, color = color, maxLines = 2, modifier = Modifier.weight(1f).alignByBaseline())
                Time(time, place)
            }
        }
        if (gapAfter) Spacer(Modifier.height(GROUP_GAP))
    }
}

/**
 * What every row shares: inset from the sheet's edges, and as deep as [entry] is nested, where the
 * reader's own entry sits in a pill, the shape its ripple fills too. A chapter's pill starts under
 * its part's title. TalkBack hears the reader's entry as selected.
 */
@Composable
private fun rowModifier(entry: Entry, place: Place, onClick: () -> Unit): Modifier = Modifier
    .padding(start = PILL_INSET + DEPTH_INDENT * entry.depth, end = PILL_INSET)
    .clip(CircleShape)
    .then(if (place == Place.HERE) Modifier.background(MaterialTheme.colorScheme.secondaryContainer) else Modifier)
    .clickable(onClick = onClick)
    .semantics { if (place == Place.HERE) selected = true }
    .testTag(TAG_CONTENTS_ENTRY)

/** An entry's reading time, on its title's baseline, its figures lined up with the ones above and below. */
@Composable
private fun RowScope.Time(time: String, place: Place) {
    Text(
        time,
        style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = TABULAR_FIGURES),
        color = if (place == Place.HERE) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        modifier = Modifier.alignByBaseline(),
    )
}

/** How many entries show above the reader's as the sheet opens. */
private const val ABOVE_CURRENT = 2

/** The reader's entry's pill is inset from the sheet's edges, like a navigation drawer's, and its text from the pill's. */
private val PILL_INSET = 12.dp
private val PILL_PADDING = 16.dp

/** The title over the list starts where the entries' titles do. */
private val TEXT_INSET = PILL_INSET + PILL_PADDING
private val HEADER_GAP = 4.dp

/** A chapter is a touch target's height; a part's heading is shorter, and space sets each part's chapters apart. */
private val ROW_HEIGHT = 48.dp
private val ROW_PADDING = 8.dp
private val PART_HEIGHT = 40.dp
private val GROUP_GAP = 16.dp

/** How far each level of the book's nesting moves an entry in. */
private val DEPTH_INDENT = 16.dp

private val TIME_GAP = 16.dp
private val HAIRLINE = 1.dp
private const val TABULAR_FIGURES = "'tnum'"

const val TAG_CONTENTS_SHEET = "contents-sheet"
const val TAG_CONTENTS_ENTRY = "contents-entry"
