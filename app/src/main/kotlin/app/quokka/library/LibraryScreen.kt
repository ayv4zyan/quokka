package app.quokka.library

import androidx.activity.compose.ReportDrawnWhen
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.add
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsIgnoringVisibility
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onVisibilityChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.quokka.R
import app.quokka.readingTime
import app.quokka.style.surfaceEdgeColor

/**
 * The reader's books: the one they are reading, large, then every book as a cover, the most
 * recently read or added first. A tap opens a book at the reader's place; a long press shows what
 * it is and what can be done with it. [onAdd] opens the system's file picker to add books.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun LibraryScreen(shelf: Shelf, grid: LazyGridState, onOpen: (Shelved) -> Unit, onAdd: () -> Unit, onRetry: () -> Unit, modifier: Modifier = Modifier, visible: Boolean = true) {
    val state by shelf.state.collectAsState()
    ReportDrawnWhen { state.books != null || state.unavailable }
    var held by remember { mutableStateOf<Shelved?>(null) }
    val context = LocalContext.current

    // Tags double as resource ids, so UI Automator finds the library the way it finds views.
    Box(modifier.fillMaxSize().semantics { testTagsAsResourceId = true }) {
        Surface(Modifier.fillMaxSize().testTag(TAG_SHELF), color = MaterialTheme.colorScheme.surface) {
            if (state.unavailable) {
                Column(
                    Modifier.fillMaxSize().windowInsetsPadding(libraryInsets).padding(32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(24.dp, Alignment.CenterVertically),
                ) {
                    Text(stringResource(R.string.library_unavailable), textAlign = TextAlign.Center)
                    Button(onClick = onRetry) { Text(stringResource(R.string.try_again)) }
                }
                return@Surface
            }
            val books = state.books ?: return@Surface
            if (books.isEmpty() && state.adding.isEmpty()) {
                EmptyLibrary(onAdd = onAdd)
            } else {
                Box(Modifier.fillMaxSize()) {
                    Shelves(state, books, grid, shelf, onOpen, onHold = { held = it }, onSeen = if (visible && shelf.paces != null) shelf::sawBook else null)
                    val expanded by remember(grid) { derivedStateOf { grid.firstVisibleItemIndex == 0 } }
                    ExtendedFloatingActionButton(
                        onClick = onAdd,
                        expanded = expanded,
                        icon = { Icon(painterResource(R.drawable.ic_add), contentDescription = null) },
                        text = { Text(stringResource(R.string.add_books)) },
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .windowInsetsPadding(libraryInsets)
                            .padding(16.dp)
                            .testTag(TAG_ADD),
                    )
                }
            }
        }

        RemovedBook(
            removed = state.removed.takeIf { visible },
            onUndo = shelf::putBack,
            onGone = shelf::finishRemoval,
            // Clear of the button that adds books, which an empty library doesn't have down there.
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .windowInsetsPadding(libraryInsets)
                .padding(bottom = if (state.books.isNullOrEmpty() && state.adding.isEmpty()) 0.dp else ADD_BUTTON_ROOM),
        )

        held?.let { book ->
            key(book.id) {
                BookSheet(
                    book = state.books?.firstOrNull { it.id == book.id } ?: book,
                    onShare = { shareBook(context, book) },
                    onRemove = { shelf.takeOut(book.id) },
                    onDismiss = { held = null },
                )
            }
        }
    }
}

/** Says which book the reader took out and offers it back for a few seconds; longer when an accessibility service asks for it. */
@Composable
private fun RemovedBook(removed: Shelved?, onUndo: (String) -> Unit, onGone: (String) -> Unit, modifier: Modifier = Modifier) {
    val snackbar = remember { SnackbarHostState() }
    val message = removed?.let { stringResource(R.string.book_removed, it.title) }
    val undo = stringResource(R.string.undo)
    LaunchedEffect(removed?.id) {
        if (removed == null || message == null) return@LaunchedEffect
        when (snackbar.showSnackbar(message, actionLabel = undo, duration = SnackbarDuration.Long)) {
            SnackbarResult.ActionPerformed -> onUndo(removed.id)
            SnackbarResult.Dismissed -> onGone(removed.id)
        }
    }
    SnackbarHost(snackbar, modifier.widthIn(max = SNACKBAR_MAX_WIDTH).testTag(TAG_REMOVED))
}

@Composable
private fun Shelves(state: ShelfState, books: List<Shelved>, grid: LazyGridState, shelf: Shelf, onOpen: (Shelved) -> Unit, onHold: (Shelved) -> Unit, onSeen: ((Shelved) -> Unit)?) {
    val current = state.current
    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = TILE_MIN_WIDTH),
        state = grid,
        contentPadding = libraryInsets.add(WindowInsets(left = 16.dp, top = 8.dp, right = 16.dp, bottom = 96.dp)).asPaddingValues(),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        item(key = "title", span = { GridItemSpan(maxLineSpan) }) {
            Text(stringResource(R.string.library), style = MaterialTheme.typography.headlineMedium, modifier = Modifier.padding(top = 16.dp))
        }
        if (current != null) {
            item(key = "continue", span = { GridItemSpan(maxLineSpan) }) {
                RestoreTime(current, shelf)
                ContinueReading(current, onSeen, onOpen = { onOpen(current) }, onHold = { onHold(current) }, modifier = Modifier.animateItem())
            }
            item(key = "all", span = { GridItemSpan(maxLineSpan) }) {
                Text(stringResource(R.string.all_books), style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp).animateItem())
            }
        }
        items(state.adding, key = { "adding-${it.key}" }) { AddingTile(it, Modifier.animateItem()) }
        items(books, key = { it.id }) { book ->
            RestoreTime(book, shelf)
            BookTile(book, onSeen, onOpen = { onOpen(book) }, onHold = { onHold(book) }, modifier = Modifier.animateItem())
        }
    }
}

@Composable
private fun RestoreTime(book: Shelved, shelf: Shelf) {
    if (!book.finished && book.bookRate == null) LaunchedEffect(book.id) { shelf.restoreTime(book.id) }
}

/** The book the reader is in the middle of, large, so going back to it is one easy tap. */
@Composable
private fun ContinueReading(book: Shelved, onSeen: ((Shelved) -> Unit)?, onOpen: () -> Unit, onHold: () -> Unit, modifier: Modifier = Modifier) {
    Surface(
        shape = CONTINUE_SHAPE,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, surfaceEdgeColor()),
        modifier = modifier.fillMaxWidth().clip(CONTINUE_SHAPE).combinedClickable(onClick = onOpen, onLongClick = onHold).testTag(TAG_CONTINUE),
    ) {
        Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            Cover(book, Modifier.width(CONTINUE_COVER_WIDTH))
            Column(Modifier.weight(1f).heightIn(min = CONTINUE_COVER_WIDTH * 1.5f), verticalArrangement = Arrangement.SpaceBetween) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(stringResource(R.string.continue_reading), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    Text(book.title, style = MaterialTheme.typography.titleLarge, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    if (book.author != null) {
                        Text(book.author, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
                progress(book)?.let { Text(it, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 12.dp).trackTime(book, onSeen)) }
            }
        }
    }
}

@Composable
private fun BookTile(book: Shelved, onSeen: ((Shelved) -> Unit)?, onOpen: () -> Unit, onHold: () -> Unit, modifier: Modifier = Modifier) {
    Column(modifier.clip(BOOK_TILE_SHAPE).combinedClickable(onClick = onOpen, onLongClick = onHold).testTag(TAG_BOOK)) {
        Cover(book, Modifier.fillMaxWidth())
        Spacer(Modifier.height(8.dp))
        Text(book.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (book.author != null) {
            Text(book.author, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        progress(book)?.let {
            Text(
                it,
                style = MaterialTheme.typography.labelMedium,
                color = if (book.finished) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 2.dp).testTag(TAG_PROGRESS).trackTime(book, onSeen),
            )
        }
    }
}

/** Ignore precomposed tiles and the library peeking out during predictive Back. */
private fun Modifier.trackTime(book: Shelved, onSeen: ((Shelved) -> Unit)?): Modifier =
    if (onSeen == null || book.bookRate == null) this else onVisibilityChanged(minFractionVisible = 1f) { if (it) onSeen(book) }

/** A book being copied and converted: where its cover will be, breathing gently, under its file name. */
@Composable
private fun AddingTile(adding: Adding, modifier: Modifier = Modifier) {
    val breath = rememberInfiniteTransition(label = "adding").animateFloat(
        initialValue = 0.45f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(BREATH_MS), RepeatMode.Reverse),
        label = "breath",
    )
    Column(modifier.testTag(TAG_ADDING)) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(2f / 3f)
                .graphicsLayer { alpha = breath.value }
                .clip(ADDING_SHAPE)
                .background(MaterialTheme.colorScheme.surfaceContainerHighest),
        )
        Spacer(Modifier.height(8.dp))
        Text(adding.name, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(stringResource(R.string.adding_book), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** The first time, or once every book is gone: the quokka with a book, one sentence, and the way to add one. */
@Composable
private fun EmptyLibrary(onAdd: () -> Unit) {
    Column(
        Modifier.fillMaxSize().windowInsetsPadding(libraryInsets).padding(32.dp).testTag(TAG_EMPTY),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(24.dp, Alignment.CenterVertically),
    ) {
        Image(painterResource(R.drawable.quokka_empty_library), contentDescription = null, modifier = Modifier.size(220.dp, 168.dp))
        Text(
            stringResource(R.string.empty_library),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.widthIn(max = 360.dp),
        )
        Button(onClick = onAdd, contentPadding = ButtonDefaults.ButtonWithIconContentPadding, modifier = Modifier.testTag(TAG_ADD)) {
            Icon(painterResource(R.drawable.ic_add), contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
            Spacer(Modifier.width(ButtonDefaults.IconSpacing))
            Text(stringResource(R.string.add_books))
        }
    }
}

/** "3 h 10 min left" or "Finished"; null while the book's words aren't counted yet. */
@Composable
fun progress(book: Shelved): String? = when {
    book.finished -> stringResource(R.string.finished)
    // Reserve the label's line while reading a saved rate. Never flash a default estimate.
    book.bookRate == null && book.words != null -> " "
    else -> book.minutesLeft?.let { stringResource(R.string.time_left, readingTime(it)) }
}

/**
 * The system bars and the camera cutout, whether the bars show or not. The library sits under the
 * reader, which hides the bars, so it keeps clear of them either way and never moves when they return.
 */
@OptIn(ExperimentalLayoutApi::class)
private val libraryInsets: WindowInsets
    @Composable get() = WindowInsets.systemBarsIgnoringVisibility.union(WindowInsets.displayCutout)

private const val BREATH_MS = 900
private val TILE_MIN_WIDTH = 100.dp

/** The add button and the space under it. */
private val ADD_BUTTON_ROOM = 72.dp
private val SNACKBAR_MAX_WIDTH = 600.dp
private val CONTINUE_COVER_WIDTH = 100.dp
private val CONTINUE_SHAPE = RoundedCornerShape(28.dp)
private val BOOK_TILE_SHAPE = RoundedCornerShape(8.dp)
private val ADDING_SHAPE = RoundedCornerShape(6.dp)

const val TAG_SHELF = "shelf"
const val TAG_CONTINUE = "continue-reading"
const val TAG_BOOK = "book"
const val TAG_PROGRESS = "book-progress"
const val TAG_ADDING = "adding"
const val TAG_ADD = "add-books"
const val TAG_EMPTY = "empty-library"
const val TAG_REMOVED = "removed-book"
