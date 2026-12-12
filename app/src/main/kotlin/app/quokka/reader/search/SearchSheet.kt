package app.quokka.reader.search

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import app.quokka.R
import app.quokka.engine.search.Match
import app.quokka.engine.search.Place
import app.quokka.style.SheetDragHandle
import app.quokka.style.SheetShape
import app.quokka.style.modalSheetShadow
import app.quokka.style.sheetContainerColor
import app.quokka.style.sheetControlSurfaceColor
import app.quokka.style.surfaceEdgeColor
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * The search sheet: a field, and below it what the query finds as the reader types, grouped under
 * the contents' titles. A tap on a result goes there. The sheet leaves the top of the screen to
 * the text, where the matches on screen are marked.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalComposeUiApi::class, ExperimentalFoundationApi::class)
@Composable
fun SearchSheet(search: SearchState, onResult: (Destination) -> Unit) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val focus = remember { FocusRequester() }
    LaunchedEffect(search) { search.findAsTyped() }

    // Titles stay at the top of the list, over the results scrolling under them, in the sheet's own color.
    val container = sheetContainerColor()
    val fieldContainer = sheetControlSurfaceColor()
    val fieldBorder = surfaceEdgeColor().copy(alpha = 0.7f)
    ModalBottomSheet(
        onDismissRequest = search::close,
        sheetState = sheet,
        shape = SheetShape,
        containerColor = container,
        dragHandle = { SheetDragHandle() },
        // The text above the sheet stays clear, with its matches marked.
        scrimColor = Color.Transparent,
        contentWindowInsets = { WindowInsets(0) },
        modifier = Modifier.modalSheetShadow(sheet).semantics { testTagsAsResourceId = true }.testTag(TAG_SHEET),
    ) {
        // The sheet is a window of its own, with its own focus and keyboard.
        val focusManager = LocalFocusManager.current
        val windowInfo = LocalWindowInfo.current
        val window = windowInfo.containerSize.height
        val keyboardController = LocalSoftwareKeyboardController.current
        val ime = WindowInsets.ime
        // Scrolling the results puts the keyboard away, to show more of them.
        val putKeyboardAway = remember(focusManager) {
            object : NestedScrollConnection {
                override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                    if (source == NestedScrollSource.UserInput) focusManager.clearFocus()
                    return Offset.Zero
                }
            }
        }
        // A new search starts with the keyboard up. Reopened over results, the next one is a tap away, so it waits.
        // The keyboard comes only to a focused window, and the sheet's window takes focus a moment
        // after it first composes, so the field waits for it.
        LaunchedEffect(Unit) {
            if (search.query.text.isNotEmpty()) return@LaunchedEffect
            snapshotFlow { windowInfo.isWindowFocused }.first { it }
            focus.requestFocus()
        }
        // Part of the screen, or while the keyboard is up, enough above it for the field and the first results.
        // Sized during layout so the keyboard sliding in never recomposes the field or the list.
        Column(
            Modifier
                .fillMaxWidth()
                .layout { measurable, constraints ->
                    val keyboard = ime.getBottom(this)
                    val targetHeight = maxOf(window * HEIGHT, keyboard + window * ABOVE_KEYBOARD)
                        .coerceAtMost(window * MAX_HEIGHT)
                        .roundToInt()
                        .coerceIn(constraints.minHeight, constraints.maxHeight)
                    val placeable = measurable.measure(constraints.copy(minHeight = targetHeight, maxHeight = targetHeight))
                    layout(placeable.width, placeable.height) { placeable.place(0, 0) }
                },
        ) {
            TextField(
                state = search.query,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .border(1.dp, fieldBorder, CircleShape)
                    .focusRequester(focus)
                    .testTag(TAG_FIELD),
                placeholder = { Text(stringResource(R.string.search_placeholder)) },
                leadingIcon = { Icon(painterResource(R.drawable.ic_search), contentDescription = null) },
                trailingIcon = if (search.query.text.isEmpty()) {
                    null
                } else {
                    {
                        IconButton(onClick = {
                            search.query.clearText()
                            focus.requestFocus()
                        }) {
                            Icon(painterResource(R.drawable.ic_clear), contentDescription = stringResource(R.string.search_clear))
                        }
                    }
                },
                lineLimits = TextFieldLineLimits.SingleLine,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                onKeyboardAction = { focusManager.clearFocus() },
                shape = CircleShape,
                colors = TextFieldDefaults.colors(
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                    focusedContainerColor = fieldContainer,
                    unfocusedContainerColor = fieldContainer,
                ),
            )
            val found = search.results?.results?.takeIf { it.query.isNotBlank() && search.query.text.isNotBlank() }
            if (found != null) {
                Text(
                    if (found.matches.isEmpty()) {
                        stringResource(R.string.search_nothing, found.query.trim())
                    } else {
                        pluralStringResource(R.plurals.search_matches, found.matches.size, found.matches.size)
                    },
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 28.dp, end = 28.dp, top = 12.dp).testTag(TAG_COUNT),
                )
            }
            LazyColumn(Modifier.weight(1f).nestedScroll(putKeyboardAway), state = search.list) {
                for (group in found?.groups.orEmpty()) {
                    stickyHeader(contentType = "title") { Title(group.title, group.matches.size, container) }
                    items(group.matches, contentType = { "result" }) { match ->
                        Result(match) {
                            focusManager.clearFocus()
                            keyboardController?.hide()
                            search.destinationOf(match)?.let(onResult)
                            scope.launch { sheet.hide() }.invokeOnCompletion { search.close() }
                        }
                    }
                }
            }
            // The keyboard and the navigation bar take the bottom of the sheet, so its top stays where it is.
            Spacer(Modifier.windowInsetsBottomHeight(WindowInsets.ime.union(WindowInsets.navigationBars)))
        }
    }
}

/** A title of the contents over its results, staying at the top of the list while they scroll under it. */
@Composable
private fun Title(title: String, count: Int, background: Color) {
    Surface(color = background, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(start = 28.dp, end = 28.dp, top = 10.dp, bottom = 2.dp)) {
            Text(
                title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(count.toString(), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 12.dp))
        }
    }
}

/** One match: the text around it, with the match standing out, and a label when it is in a note. */
@Composable
private fun Result(match: Match, onClick: () -> Unit) {
    val emphasis = SpanStyle(fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface, background = MaterialTheme.colorScheme.primaryContainer)
    val snippet = remember(match) { match.snippet() }
    val text = remember(snippet, emphasis) {
        buildAnnotatedString {
            append(snippet.text.substring(0, snippet.start))
            withStyle(emphasis) { append(snippet.text.substring(snippet.start, snippet.end)) }
            append(snippet.text.substring(snippet.end))
        }
    }
    Column(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 28.dp, vertical = 8.dp)
            .testTag(TAG_RESULT),
    ) {
        if (match.place is Place.Note) {
            Text(stringResource(R.string.search_in_note), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
        }
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 3, overflow = TextOverflow.Ellipsis)
    }
}

/** The bottom bar's button that opens the search sheet. */
@Composable
fun SearchButton(onClick: () -> Unit) {
    IconButton(onClick = onClick) {
        Icon(painterResource(R.drawable.ic_search), contentDescription = stringResource(R.string.search))
    }
}

/** The sheet takes this share of the screen's height, so the text above it stays in sight. */
private const val HEIGHT = 0.6f

/** While the keyboard is up, the sheet keeps this share of the screen above it, for the field and the first results. */
private const val ABOVE_KEYBOARD = 0.3f

/** However tall the keyboard, a few lines of text stay above the sheet. */
private const val MAX_HEIGHT = 0.8f

const val TAG_SHEET = "search-sheet"
const val TAG_FIELD = "search-field"
const val TAG_COUNT = "search-count"
const val TAG_RESULT = "search-result"
