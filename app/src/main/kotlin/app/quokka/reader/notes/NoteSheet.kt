package app.quokka.reader.notes

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.BottomSheetScaffold
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SheetState
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberBottomSheetScaffoldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import app.quokka.R
import app.quokka.reader.access.touchExplorationEnabled
import app.quokka.engine.position.Excerpt
import app.quokka.library.OpenBook
import app.quokka.reader.layout.Typography
import app.quokka.reader.selection.TextRange
import app.quokka.style.FaceFonts
import app.quokka.style.SheetBackdropShadow
import app.quokka.style.SheetDragHandle
import app.quokka.style.SheetShape
import app.quokka.style.sheetContainerColor
import kotlinx.coroutines.flow.first
import kotlin.math.roundToInt

/**
 * An excerpt open in the note sheet, and how far the reader scrolled it. [found] is a match that
 * search went to in it, which the page opens at and marks.
 */
class NotePage(val excerpt: Excerpt, val found: TextRange? = null) {
    val scroll = ScrollState(0)

    /** The block the page opens at. */
    val focus = found?.start?.index ?: excerpt.focus

    /** Whether the sheet has scrolled a document to its target yet. */
    internal var placed = focus == 0
}

/**
 * The notes open over the text, the top one last. A note reference in the text opens one; a
 * reference inside a note opens the next one over it, and back steps back through them.
 */
@Stable
class Notes {
    var pages by mutableStateOf(emptyList<NotePage>())
        private set

    val isOpen get() = pages.isNotEmpty()

    /** Opens [excerpt] from the text, in place of anything open, at [found] when search went to a match in it. */
    fun open(excerpt: Excerpt, found: TextRange? = null) {
        pages = listOf(NotePage(excerpt, found))
    }

    /** Opens [excerpt] from the page on top, over it. */
    fun push(excerpt: Excerpt) {
        pages = pages + NotePage(excerpt)
    }

    /** Goes back to the page under the top one, or closes the sheet when there is none. */
    fun back() {
        pages = pages.dropLast(1)
    }

    fun close() {
        pages = emptyList()
    }
}

/**
 * The reading surface with the note sheet over it: [notes]' top page in a standard sheet, so the
 * text stays in sight and scrollable above it. Long notes scroll inside the sheet, a swipe down
 * closes it, and back steps back through the pages, unless [selecting] text in one, which back
 * clears first.
 *
 * [listener] hears what the page's links and selection ask for; the page's view comes and goes
 * through [onView] and [onViewReleased].
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalComposeUiApi::class)
@Composable
fun NoteSheet(
    notes: Notes,
    book: OpenBook,
    textSizeSp: Float,
    colors: Typography.Colors,
    fonts: FaceFonts,
    selecting: Boolean,
    listener: PassageView.Listener,
    onView: (PassageView) -> Unit,
    onViewReleased: (PassageView) -> Unit,
    body: @Composable () -> Unit,
) {
    val density = LocalDensity.current
    // A standard sheet with no half-open state, like the selection sheet: it is up or down.
    val sheet = remember(density) {
        SheetState(
            skipPartiallyExpanded = true,
            positionalThreshold = { with(density) { 56.dp.toPx() } },
            velocityThreshold = { with(density) { 125.dp.toPx() } },
            initialValue = SheetValue.Hidden,
            confirmValueChange = { true },
            skipHiddenState = false,
        )
    }
    // The last pages stay on the sheet while it slides away.
    var shown by remember { mutableStateOf(notes.pages) }
    var anchoredPage by remember { mutableStateOf<NotePage?>(null) }
    LaunchedEffect(notes.pages) {
        val page = notes.pages.lastOrNull()
        if (page != null) {
            shown = notes.pages
            // Measured and anchored with this page's height before the sheet starts to rise,
            // so it doesn't animate toward the empty handle's height and snap mid-flight.
            snapshotFlow { anchoredPage === page && sheet.hasExpandedState }.first { it }
            sheet.expand()
        } else {
            sheet.hide()
            shown = emptyList()
            anchoredPage = null
        }
    }
    // Swiped away or closed: nothing stays open under a hidden sheet.
    LaunchedEffect(sheet) {
        var up = false
        snapshotFlow { sheet.currentValue }.collect { value ->
            if (value == SheetValue.Expanded) {
                up = true
            } else if (up) {
                up = false
                notes.close()
                shown = emptyList()
                anchoredPage = null
            }
        }
    }
    BackHandler(enabled = notes.isOpen && !selecting, onBack = notes::back)

    val sheetColor = sheetContainerColor()
    BottomSheetScaffold(
        sheetContent = {
            val page = shown.lastOrNull() ?: return@BottomSheetScaffold
            Box(
                Modifier.layout { measurable, constraints ->
                    val placeable = measurable.measure(constraints)
                    layout(placeable.width, placeable.height) {
                        placeable.place(0, 0)
                        anchoredPage = page
                    }
                },
            ) {
                AnimatedContent(
                    targetState = page,
                    transitionSpec = { fadeIn(tween(220, delayMillis = 90)) togetherWith fadeOut(tween(90)) using SizeTransform(clip = false) },
                    label = "note",
                    modifier = Modifier.semantics { testTagsAsResourceId = true }.testTag("note-sheet"),
                ) { shownPage ->
                    Page(shownPage, book, textSizeSp, colors, fonts, sheetColor.toArgb(), listener, onView, onViewReleased)
                }
            }
        },
        scaffoldState = rememberBottomSheetScaffoldState(bottomSheetState = sheet),
        sheetPeekHeight = 0.dp,
        sheetShape = SheetShape,
        sheetContainerColor = sheetColor,
        sheetShadowElevation = 0.dp,
        sheetDragHandle = { SheetDragHandle() },
        containerColor = Color.Transparent,
        content = {
            Box {
                body()
                SheetBackdropShadow(sheet)
            }
        },
    )
}

/** One page of the sheet: its excerpt in a scroll that takes at most part of the screen, so the text it belongs to stays in sight. */
@Composable
private fun Page(
    page: NotePage,
    book: OpenBook,
    textSizeSp: Float,
    colors: Typography.Colors,
    fonts: FaceFonts,
    backdrop: Int,
    listener: PassageView.Listener,
    onView: (PassageView) -> Unit,
    onViewReleased: (PassageView) -> Unit,
) {
    val scroll = page.scroll
    val maxHeight = with(LocalDensity.current) { (LocalWindowInfo.current.containerSize.height * MAX_HEIGHT).toDp() }
    var view by remember { mutableStateOf<PassageView?>(null) }
    Column(
        Modifier
            .fillMaxWidth()
            .heightIn(max = maxHeight)
            .verticalScroll(scroll)
            .navigationBarsPadding(),
    ) {
        AndroidView(
            factory = { context ->
                PassageView(context, book.stream, page.excerpt, book.archive, textSizeSp, colors, fonts).apply {
                    id = R.id.note
                    this.listener = listener
                    this.scroll = object : PassageView.Scroll {
                        override val shownTop get() = scroll.value
                        override val shownBottom get() = scroll.value + scroll.viewportSize
                        override fun scrollBy(dy: Int) = scroll.dispatchRawDelta(dy.toFloat()).roundToInt()
                    }
                    page.found?.let(::markFound)
                    view = this
                    onView(this)
                }
            },
            // A note open while the theme follows the phone into the night goes with it.
            update = {
                it.restyle(fonts, colors)
                it.backdrop = backdrop
            },
            onRelease = { released ->
                released.close()
                onViewReleased(released)
            },
            modifier = Modifier
                .fillMaxWidth()
                .onPlaced { coordinates ->
                    val at = coordinates.positionInWindow()
                    view?.moved(at.x.roundToInt(), at.y.roundToInt())
                },
        )
    }
    // A document opens at what the link pointed at, or at the match search went to, once the sheet knows how far it scrolls.
    LaunchedEffect(page, view) {
        val laidOut = view ?: return@LaunchedEffect
        if (page.placed) return@LaunchedEffect
        snapshotFlow { scroll.maxValue }.first { it in 1 until Int.MAX_VALUE }
        scroll.scrollTo(laidOut.scrollTo(page.focus))
        page.placed = true
    }
    // With TalkBack, the note is read as it opens, from where it opened.
    val exploring = touchExplorationEnabled()
    LaunchedEffect(page, view, exploring) {
        val laidOut = view ?: return@LaunchedEffect
        if (!exploring) return@LaunchedEffect
        while (!laidOut.isLaidOut || !page.placed) withFrameNanos { }
        laidOut.readFrom(page.focus)
    }
}

/** The sheet takes at most this share of the screen's height. */
private const val MAX_HEIGHT = 0.6f
