package app.quokka.reader

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.activity.BackEventCompat
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.PredictiveBackHandler
import androidx.activity.compose.ReportDrawnWhen
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animate
import androidx.compose.animation.fadeIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.net.toUri
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.quokka.QuokkaApp
import app.quokka.R
import app.quokka.engine.position.Excerpt
import app.quokka.engine.position.Position
import app.quokka.library.OpenBook
import app.quokka.pace.PaceSession
import app.quokka.pace.ReadingTracker
import app.quokka.reader.access.touchExplorationEnabled
import app.quokka.reader.chrome.ChromeState
import app.quokka.reader.chrome.Progress
import app.quokka.reader.chrome.ReaderChrome
import app.quokka.reader.chrome.StatusBarMotion
import app.quokka.reader.contents.ContentsSheet
import app.quokka.reader.highlights.BookHighlights
import app.quokka.reader.highlights.HighlightsButton
import app.quokka.reader.highlights.HighlightsSheet
import app.quokka.reader.highlights.PlacedHighlight
import app.quokka.reader.highlights.shareHighlights
import app.quokka.reader.layout.Typography
import app.quokka.reader.notes.NoteSheet
import app.quokka.reader.notes.Notes
import app.quokka.reader.notes.PassageView
import app.quokka.reader.pictures.OpenPicture
import app.quokka.reader.pictures.PictureViewer
import app.quokka.reader.search.Destination
import app.quokka.reader.search.SearchButton
import app.quokka.reader.search.SearchSheet
import app.quokka.reader.search.SearchState
import app.quokka.reader.selection.Mark
import app.quokka.reader.selection.SelectionAnchor
import app.quokka.reader.selection.SelectionSheet
import app.quokka.reader.selection.SelectionState
import app.quokka.reader.selection.TextApps
import app.quokka.reader.viewport.ReadingState
import app.quokka.style.Face
import app.quokka.style.FaceFonts
import app.quokka.style.StyleButton
import app.quokka.style.StyleSheet
import app.quokka.style.readingColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.cancellation.CancellationException

/** [book], open for reading, with everything around it. [onLibrary] goes back to the library. */
@Composable
fun Reader(book: OpenBook, viewModel: ReaderViewModel, onLibrary: () -> Unit, leaving: Boolean) {
    val context = LocalContext.current
    val app = QuokkaApp.of(context)
    val colors = readingColors()
    val face by app.style.face.collectAsState()
    val fonts = remember(face) { app.fonts.of(face) }
    val density = LocalDensity.current.density
    val chromeScope = rememberCoroutineScope()
    val chrome = remember(book) {
        ChromeState(Progress(book.stream, book.words, book.contents), density, chromeScope, initiallyHidden = viewModel.resumeAt?.place?.controlsHidden == true).apply {
            if (!book.words.countsCharacters && !book.book.metadata.language.isNullOrBlank()) pace = app.shelf.paces?.record(book.id)
        }
    }
    var view by remember { mutableStateOf<ReaderView?>(null) }
    var jumpedAway by remember { mutableStateOf(false) }
    var selection by remember { mutableStateOf<SelectionState>(SelectionState.None) }
    val anchor = remember { mutableStateOf<SelectionAnchor?>(null) }
    val notes = remember(book) { Notes() }
    var noteView by remember { mutableStateOf<PassageView?>(null) }
    var noteSelection by remember { mutableStateOf<SelectionState>(SelectionState.None) }
    val noteAnchor = remember { mutableStateOf<SelectionAnchor?>(null) }
    // One selection at a time: in the text or in a note. A note's can't be highlighted.
    val inNote = noteSelection != SelectionState.None
    // Read only while placing the action bar, so scrolling never composes the reader again.
    val selectionAnchor = remember { { if (noteSelection != SelectionState.None) noteAnchor.value else anchor.value } }
    var viewed by remember { mutableStateOf<OpenPicture?>(null) }
    val highlights = remember(book) { BookHighlights(book, app.highlights, app.diskScope) }
    val placed by highlights.placed.collectAsState()
    val search = remember(book) { SearchState(book.stream) { book.search } }
    var styleOpen by rememberSaveable { mutableStateOf(false) }
    var contentsOpen by rememberSaveable { mutableStateOf(false) }

    val exploring = touchExplorationEnabled()
    val highlightsOpen by viewModel.highlightsOpen.collectAsState()
    val blocked = leaving || exploring || styleOpen || contentsOpen || highlightsOpen || search.isOpen ||
        selection != SelectionState.None || notes.isOpen || viewed != null
    LaunchedEffect(view, blocked, contentsOpen) {
        val session = view?.pace ?: return@LaunchedEffect
        session.obstruct(blocked)
        if (blocked && !contentsOpen) return@LaunchedEffect
        // A label passing through the screen while scrolling or scrubbing is not a stable glance.
        snapshotFlow {
            if (chrome.ready && chrome.shown && chrome.revealed == 1f && chrome.scrubbing < 0 && !chrome.finished) {
                Triple(chrome.section, chrome.minutesLeft, chrome.minutesLeftInBook)
            } else null
        }.collectLatest { label ->
            if (label != null) {
                delay(150)
                session.rememberVisible(contentsOpen)
            }
        }
    }
    LaunchedEffect(exploring) { chrome.pinned = exploring }
    SystemBars(chrome)
    // The book's lines are laid out: what starting the app, or opening a book, waited for.
    ReportDrawnWhen { chrome.ready }
    // Back undoes a jump first, then hides the chrome, then leaves the book: the handler added last runs first.
    ChromeBackHandler(chrome)
    PredictiveBackHandler(enabled = jumpedAway) { gesture ->
        val reader = view
        try {
            gesture.collect { reader?.previewBack(it.progress, it.swipeEdge == BackEventCompat.EDGE_LEFT) }
            reader?.goBack()
        } catch (e: CancellationException) {
            reader?.cancelBackPreview()
            throw e
        }
    }
    LaunchedEffect(highlights) { highlights.load() }
    LaunchedEffect(view, placed) { view?.showHighlights(placed.marks()) }
    // Mapping the dictionary and loading its code now makes the reader's first lookup as quick as any other.
    LaunchedEffect(book) { withContext(Dispatchers.IO) { app.dictionary.lookup("reading") } }
    // Querying other apps' text actions and icons now keeps them off the selection path.
    val textAppIconSize = with(LocalDensity.current) { TextApps.ICON_SIZE.roundToPx() }
    LaunchedEffect(textAppIconSize) { app.textApps.warm(textAppIconSize) }
    // Folding the book's text now, once it shows, makes the first search as quick as any other.
    LaunchedEffect(book) { withContext(Dispatchers.Default) { book.search } }
    // Loading every face now lets the typeface sheet open, and each face set the page, without a wait.
    LaunchedEffect(Unit) { withContext(Dispatchers.Default) { Face.entries.forEach(app.fonts::of) } }
    // While the search sheet is up, the matches on screen are marked.
    LaunchedEffect(view, search.isOpen, search.results) { view?.showMatches(search.results?.inStream?.takeIf { search.isOpen }) }

    SelectionSheet(
        selection = if (inNote) noteSelection else selection,
        anchor = selectionAnchor,
        book = book,
        stacked = inNote,
        // The view gets the new highlights in the same frame the selection clears, so the text never flashes.
        onHighlight = if (inNote) {
            null
        } else {
            { range ->
                highlights.add(range)
                view?.showHighlights(highlights.placed.value.marks())
            }
        },
        onRemoveHighlight = { id ->
            highlights.remove(id)
            view?.showHighlights(highlights.placed.value.marks())
        },
        onDone = { if (inNote) noteView?.clearSelection() else view?.clearSelection() },
        onSheetTop = { top, room -> if (inNote) noteView?.keepSelectionAbove(top, room) else view?.keepSelectionAbove(top, room) },
    ) {
        NoteSheet(
            notes = notes,
            book = book,
            textSizeSp = app.style.textSizeSp,
            colors = colors,
            fonts = fonts,
            selecting = inNote,
            listener = object : PassageView.Listener {
                override fun onExcerpt(excerpt: Excerpt) = notes.push(excerpt)

                override fun onJump(position: Position) {
                    notes.close()
                    view?.jumpTo(position)
                }

                override fun onExternalLink(url: String) = openLink(context, url)

                override fun onPicture(open: OpenPicture) {
                    viewed = open
                }

                override fun onSelection(state: SelectionState) {
                    noteSelection = state
                    if (state != SelectionState.None) view?.clearSelection()
                }

                override fun onSelectionAnchor(anchor: SelectionAnchor?) {
                    noteAnchor.value = anchor
                }
            },
            onView = { noteView = it },
            onViewReleased = { if (noteView === it) noteView = null },
        ) {
            // The page is opaque, so the library under the reader shows only around it as the reader leaves.
            Box(Modifier.fillMaxSize().background(Color(colors.page))) {
                ReaderSurface(
                    book,
                    viewModel,
                    fonts,
                    colors,
                    chrome,
                    onView = { view = it },
                    // A jump leaves the place an open note belongs to.
                    onJumpedAway = {
                        jumpedAway = it
                        notes.close()
                    },
                    onSelection = {
                        selection = it
                        if (it != SelectionState.None) noteView?.clearSelection()
                    },
                    onSelectionAnchor = { anchor.value = it },
                    onExcerpt = notes::open,
                    onPicture = { viewed = it },
                    // A tap on the text closes an open note; otherwise it shows or hides the chrome.
                    onTextTapped = { if (notes.isOpen) notes.close() else chrome.tapped() },
                    onLibrary = onLibrary,
                )
                // Over the text, under the sheets.
                ReaderChrome(
                    chrome,
                    page = Color(colors.page),
                    fonts = fonts,
                    onLibrary = onLibrary,
                    // A list of one entry would only name the section the bar already names.
                    onContents = if (book.contents.outline.size < 2) {
                        null
                    } else {
                        {
                            view?.clearSelection()
                            contentsOpen = true
                        }
                    },
                ) {
                    SearchButton(onClick = {
                        view?.clearSelection()
                        search.open()
                    })
                    HighlightsButton(onClick = viewModel::openHighlights)
                    StyleButton(onClick = {
                        view?.clearSelection()
                        styleOpen = true
                    })
                }
            }
        }
    }
    // Over everything, the sheets too.
    viewed?.let { open -> PictureViewer(open, onClosed = { viewed = null }) }

    if (styleOpen) StyleSheet(app.style, onDismiss = { styleOpen = false })

    if (contentsOpen) {
        ContentsSheet(
            outline = book.contents.outline,
            current = book.contents.entryOf(chrome.section),
            fonts = fonts,
            minutes = { entry -> chrome.rates.book.minutes(book.words.before(entry.end) - book.words.before(entry.start)) },
            minutesLeft = chrome.minutesLeft,
            minutesLeftInBook = chrome.minutesLeftInBook,
            finished = chrome.finished,
            onJump = { entry -> view?.jumpTo(book.stream.position(entry.start)) },
            onDismiss = { contentsOpen = false },
        )
    }

    if (search.isOpen) {
        SearchSheet(search, fonts, onShown = { view?.dimUnderSearch(it) }) { destination ->
            when (destination) {
                is Destination.InText -> view?.run {
                    jumpFromSearch(destination.range.start)
                    markFound(destination.range)
                }
                is Destination.InSheet -> {
                    // The note opens over the text that refers to it.
                    destination.reference?.let { view?.jumpFromSearch(it) }
                    notes.open(destination.excerpt, destination.found)
                }
            }
        }
    }

    if (highlightsOpen) {
        HighlightsSheet(
            book = book,
            highlights = placed,
            fonts = fonts,
            onJump = { highlight ->
                view?.jumpTo(book.stream.position(highlight.range.start.index, highlight.range.start.offset))
            },
            onShare = { chromeScope.launch { shareHighlights(context, book, placed) } },
            onDismiss = viewModel::closeHighlights,
        )
    }
    DisposableEffect(book) { onDispose { viewModel.closeHighlights() } }

    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, view, textAppIconSize) {
        // Coming back to the app marks the line where reading stopped, as opening the book does.
        var away = false
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> view?.pace?.resume(true)
                Lifecycle.Event.ON_PAUSE -> {
                    view?.pace?.resume(false)
                    view?.savePlace()
                }
                Lifecycle.Event.ON_STOP -> away = true
                Lifecycle.Event.ON_START -> if (away) {
                    away = false
                    view?.markReadingLine()
                    app.textApps.refresh(textAppIconSize)
                }
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
}

private fun List<PlacedHighlight>.marks() = map { Mark(it.highlight.id, it.range) }

/** Opens [url] in the app the phone uses for it. */
private fun openLink(context: Context, url: String) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, url.toUri()))
    } catch (_: ActivityNotFoundException) {
        // No app on this phone opens this kind of link; the tap does nothing.
    }
}

@Composable
private fun ReaderSurface(
    book: OpenBook,
    viewModel: ReaderViewModel,
    fonts: FaceFonts,
    colors: Typography.Colors,
    chrome: ChromeState,
    onView: (ReaderView) -> Unit,
    onJumpedAway: (Boolean) -> Unit,
    onSelection: (SelectionState) -> Unit,
    onSelectionAnchor: (SelectionAnchor?) -> Unit,
    onExcerpt: (Excerpt) -> Unit,
    onPicture: (OpenPicture) -> Unit,
    onTextTapped: () -> Unit,
    onLibrary: () -> Unit,
) {
    val context = LocalContext.current
    val app = QuokkaApp.of(context)
    val scope = rememberCoroutineScope()
    AndroidView(
        factory = { viewContext ->
            ReaderView(viewContext, fonts, colors).apply {
                id = R.id.reader
                listener = object : ReaderView.Listener {
                    override fun onExternalLink(url: String) = openLink(context, url)

                    override fun onExcerpt(excerpt: Excerpt) = onExcerpt(excerpt)

                    override fun onTextTapped() = onTextTapped()

                    override fun onPicture(open: OpenPicture) = onPicture(open)

                    override fun onSelection(state: SelectionState) = onSelection(state)

                    override fun onSelectionAnchor(anchor: SelectionAnchor?) = onSelectionAnchor(anchor)

                    override fun onTextSizeChanged(sizeSp: Float) {
                        app.style.textSizeSp = sizeSp
                    }

                    override fun onBackStackChanged(canGoBack: Boolean) = onJumpedAway(canGoBack)

                    override fun onScrolled(requested: Int, moved: Int) = chrome.scrolled(requested, moved)

                    override fun onScrollEnded() = chrome.scrollEnded()

                    override fun onMoved() = chrome.moved()

                    override val controlsHidden get() = !chrome.shown
                    override fun restoreControls(hidden: Boolean) = chrome.restoreVisibility(hidden)

                    override fun onSavePlace(place: ReadingState, atEnd: Boolean) = viewModel.save(book, place, atEnd)

                    override fun onLibrary() = onLibrary()
                }
                chrome.reader = this
                open(book.stream, book.archive, viewModel.resumeAt, app.style.textSizeSp)
                chrome.pace?.let { record ->
                    pace = PaceSession(this, chrome, ReadingTracker(book.stream, chrome.progress), record, app.shelf, scope)
                }
                onView(this)
            }
        },
        // A new face or theme sets the page again in place, under the reader's line.
        update = { it.restyle(fonts, colors) },
        onRelease = { released ->
            released.close()
            chrome.reader = null
        },
        modifier = Modifier.fillMaxSize(),
    )
}

/**
 * The status bar comes and goes with the chrome, sliding as it slides; a swipe down from the top
 * shows it for a moment. The navigation bar stays, a thin handle over the text, so leaving the
 * book is always one swipe.
 */
@Composable
private fun SystemBars(chrome: ChromeState) {
    val window = LocalActivity.current?.window ?: return
    val view = LocalView.current
    val motion = remember(window, view) {
        StatusBarMotion(
            WindowCompat.getInsetsController(window, view).apply {
                systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            },
        )
    }
    LaunchedEffect(motion) { snapshotFlow { chrome.statusBar }.collect(motion::follow) }
    DisposableEffect(motion) { onDispose(motion::release) }
}

/** Back hides open chrome, and the bar follows the back gesture down until the reader lets go or changes their mind. */
@Composable
private fun ChromeBackHandler(chrome: ChromeState) {
    val scope = rememberCoroutineScope()
    PredictiveBackHandler(enabled = chrome.hideable) { progress ->
        chrome.reader?.pace?.interrupt()
        try {
            progress.collect { chrome.backProgress = it.progress }
            chrome.hide()
        } catch (e: CancellationException) {
            scope.launch { animate(chrome.backProgress, 0f) { value, _ -> chrome.backProgress = value } }
            throw e
        } finally {
            chrome.reader?.pace?.interrupt()
        }
    }
}

/** "Opening your book…", shown only if copying or converting a book takes long enough to notice. */
@Composable
fun Opening() {
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(400)
        visible = true
    }
    AnimatedVisibility(visible, enter = fadeIn()) {
        Box(Modifier.fillMaxSize().safeDrawingPadding().padding(32.dp), contentAlignment = Alignment.Center) {
            Text(
                stringResource(R.string.opening),
                style = MaterialTheme.typography.bodyLarge,
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.widthIn(max = 420.dp),
            )
        }
    }
}
