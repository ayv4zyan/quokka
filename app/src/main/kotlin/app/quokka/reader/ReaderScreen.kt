package app.quokka.reader

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.view.accessibility.AccessibilityManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.PredictiveBackHandler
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
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.quokka.QuokkaApp
import app.quokka.R
import app.quokka.engine.position.Excerpt
import app.quokka.engine.position.Position
import app.quokka.library.OpenBook
import app.quokka.reader.chrome.ChromeState
import app.quokka.reader.chrome.Progress
import app.quokka.reader.chrome.ReaderChrome
import app.quokka.reader.highlights.BookHighlights
import app.quokka.reader.highlights.HighlightsButton
import app.quokka.reader.highlights.HighlightsSheet
import app.quokka.reader.highlights.PlacedHighlight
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
import app.quokka.reader.selection.SelectionSheet
import app.quokka.reader.selection.SelectionState
import app.quokka.style.Face
import app.quokka.style.FaceFonts
import app.quokka.style.StyleButton
import app.quokka.style.StyleSheet
import app.quokka.style.readingColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.cancellation.CancellationException

/** [book], open for reading, with everything around it. [onLibrary] goes back to the library. */
@Composable
fun Reader(book: OpenBook, viewModel: ReaderViewModel, onLibrary: () -> Unit) {
    val context = LocalContext.current
    val app = QuokkaApp.of(context)
    val colors = readingColors()
    val face by app.style.face.collectAsState()
    val fonts = remember(face) { app.fonts.of(face) }
    val density = LocalDensity.current.density
    val chrome = remember { ChromeState(Progress(book.stream, book.words, book.contents), density) }
    var view by remember { mutableStateOf<ReaderView?>(null) }
    var jumpedAway by remember { mutableStateOf(false) }
    var selection by remember { mutableStateOf<SelectionState>(SelectionState.None) }
    val notes = remember(book) { Notes() }
    var noteView by remember { mutableStateOf<PassageView?>(null) }
    var noteSelection by remember { mutableStateOf<SelectionState>(SelectionState.None) }
    // One selection at a time: in the text or in a note. A note's can't be highlighted.
    val inNote = noteSelection != SelectionState.None
    var viewed by remember { mutableStateOf<OpenPicture?>(null) }
    val highlights = remember(book) { BookHighlights(book, app.highlights, app.diskScope) }
    val placed by highlights.placed.collectAsState()
    val search = remember(book) { SearchState(book.stream) { book.search } }
    var styleOpen by rememberSaveable { mutableStateOf(false) }

    val exploring = touchExploration()
    LaunchedEffect(exploring) { chrome.pinned = exploring }
    SystemBars(shown = chrome.shown)
    // Back undoes a jump first, then hides the chrome, then leaves the book: the handler added last runs first.
    ChromeBackHandler(chrome)
    BackHandler(enabled = jumpedAway) { view?.goBack() }
    LaunchedEffect(highlights) { highlights.load() }
    LaunchedEffect(view, placed) { view?.showHighlights(placed.marks()) }
    // Mapping the dictionary and loading its code now makes the reader's first lookup as quick as any other.
    LaunchedEffect(book) { withContext(Dispatchers.IO) { app.dictionary.lookup("reading") } }
    // Folding the book's text now, once it shows, makes the first search as quick as any other.
    LaunchedEffect(book) { withContext(Dispatchers.Default) { book.search } }
    // Loading every face now lets the typeface sheet open, and each face set the page, without a wait.
    LaunchedEffect(Unit) { withContext(Dispatchers.Default) { Face.entries.forEach(app.fonts::of) } }
    // While the search sheet is up, the matches on screen are marked.
    LaunchedEffect(view, search.isOpen, search.results) { view?.showMatches(search.results?.inStream?.takeIf { search.isOpen }) }

    SelectionSheet(
        selection = if (inNote) noteSelection else selection,
        book = book,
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
        onSheetTop = { if (inNote) noteView?.keepSelectionAbove(it) else view?.keepSelectionAbove(it) },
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
                    onExcerpt = notes::open,
                    onPicture = { viewed = it },
                    // A tap on the text closes an open note; otherwise it shows or hides the chrome.
                    onTextTapped = { if (notes.isOpen) notes.close() else chrome.tapped() },
                    onLibrary = onLibrary,
                )
                // Over the text, under the sheets.
                ReaderChrome(chrome, page = Color(colors.page), onLibrary = onLibrary) {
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

    if (search.isOpen) {
        SearchSheet(search) { destination ->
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

    if (viewModel.highlightsOpen.collectAsState().value) {
        HighlightsSheet(
            book = book,
            highlights = placed,
            onJump = { highlight ->
                viewModel.closeHighlights()
                view?.jumpTo(book.stream.position(highlight.range.start.index, highlight.range.start.offset))
            },
            onDismiss = viewModel::closeHighlights,
        )
    }
    DisposableEffect(book) { onDispose { viewModel.closeHighlights() } }

    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, view) {
        // Coming back to the app marks the line where reading stopped, as opening the book does.
        var away = false
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> view?.let { shown -> shown.currentLocator()?.let { viewModel.save(book, it, shown.endShown) } }
                Lifecycle.Event.ON_STOP -> away = true
                Lifecycle.Event.ON_START -> if (away) {
                    away = false
                    view?.markReadingLine()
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
    onExcerpt: (Excerpt) -> Unit,
    onPicture: (OpenPicture) -> Unit,
    onTextTapped: () -> Unit,
    onLibrary: () -> Unit,
) {
    val context = LocalContext.current
    val app = QuokkaApp.of(context)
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

                    override fun onTextSizeChanged(sizeSp: Float) {
                        app.style.textSizeSp = sizeSp
                    }

                    override fun onBackStackChanged(canGoBack: Boolean) = onJumpedAway(canGoBack)

                    override fun onScrolled(requested: Int, moved: Int) = chrome.scrolled(requested, moved)

                    override fun onMoved() = chrome.moved()

                    override fun onFinished() = viewModel.finished(book)

                    override fun onLibrary() = onLibrary()
                }
                chrome.reader = this
                open(book.stream, book.archive, viewModel.resumeAt, app.style.textSizeSp)
                onView(this)
            }
        },
        // A new face or theme sets the page again in place, under the reader's line.
        update = { it.restyle(fonts, colors) },
        onRelease = { released ->
            released.currentLocator()?.let { viewModel.save(book, it, released.endShown) }
            released.close()
            chrome.reader = null
        },
        modifier = Modifier.fillMaxSize(),
    )
}

/**
 * The status bar comes and goes with the chrome; a swipe down from the top shows it for a moment.
 * The navigation bar stays, a thin handle over the text, so leaving the book is always one swipe.
 */
@Composable
private fun SystemBars(shown: Boolean) {
    val window = LocalActivity.current?.window ?: return
    val view = LocalView.current
    val controller = remember(window, view) {
        WindowCompat.getInsetsController(window, view).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }
    LaunchedEffect(controller, shown) {
        if (shown) controller.show(WindowInsetsCompat.Type.statusBars()) else controller.hide(WindowInsetsCompat.Type.statusBars())
    }
    DisposableEffect(controller) {
        onDispose { controller.show(WindowInsetsCompat.Type.statusBars()) }
    }
}

/** Back hides open chrome, and the bar follows the back gesture down until the reader lets go or changes their mind. */
@Composable
private fun ChromeBackHandler(chrome: ChromeState) {
    val scope = rememberCoroutineScope()
    PredictiveBackHandler(enabled = chrome.hideable) { progress ->
        try {
            progress.collect { chrome.backProgress = it.progress }
            chrome.hide()
        } catch (e: CancellationException) {
            scope.launch { animate(chrome.backProgress, 0f) { value, _ -> chrome.backProgress = value } }
            throw e
        }
    }
}

/** Whether TalkBack, or another service that explores the screen by touch, is on. */
@Composable
private fun touchExploration(): Boolean {
    val context = LocalContext.current
    val manager = remember(context) { checkNotNull(context.getSystemService(AccessibilityManager::class.java)) }
    var on by remember(manager) { mutableStateOf(manager.isTouchExplorationEnabled) }
    DisposableEffect(manager) {
        val listener = AccessibilityManager.TouchExplorationStateChangeListener { on = it }
        manager.addTouchExplorationStateChangeListener(listener)
        onDispose { manager.removeTouchExplorationStateChangeListener(listener) }
    }
    return on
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
