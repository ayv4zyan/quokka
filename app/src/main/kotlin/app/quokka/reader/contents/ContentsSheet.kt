package app.quokka.reader.contents

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.quokka.R
import app.quokka.engine.position.Contents.Entry
import app.quokka.readingTime
import app.quokka.style.SheetDragHandle
import app.quokka.style.SheetShape
import app.quokka.style.modalSheetShadow
import app.quokka.style.sheetContainerColor
import kotlinx.coroutines.launch

/**
 * The book's table of contents, [outline], nested as the book nests it, each entry with the time it
 * takes to read. A part stays at the top while its chapters scroll under it, so seventeen chapters
 * I are never in doubt. The reader's entry, [current], stands out and is in view as the sheet
 * opens. Tapping an entry goes to its first line while the sheet slides away.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalComposeUiApi::class, ExperimentalFoundationApi::class)
@Composable
fun ContentsSheet(outline: List<Entry>, current: Int, minutes: (Entry) -> Int, onJump: (Entry) -> Unit, onDismiss: () -> Unit) {
    val sheet = rememberModalBottomSheetState()
    val scope = rememberCoroutineScope()
    // The entries just before the reader's show where it sits in the book.
    val list = rememberLazyListState(initialFirstVisibleItemIndex = (current - ABOVE_CURRENT).coerceAtLeast(0))
    val container = sheetContainerColor()
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheet,
        shape = SheetShape,
        containerColor = container,
        dragHandle = { SheetDragHandle() },
        modifier = Modifier.modalSheetShadow(sheet).semantics { testTagsAsResourceId = true }.testTag(TAG_CONTENTS_SHEET),
    ) {
        Text(
            stringResource(R.string.contents),
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.padding(start = 24.dp, end = 24.dp, bottom = 8.dp),
        )
        LazyColumn(Modifier.fillMaxWidth().navigationBarsPadding(), state = list) {
            outline.forEachIndexed { index, entry ->
                val here = index == current
                val row = @Composable { background: Color ->
                    val color = if (here) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                    ListItem(
                        headlineContent = { Text(entry.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                        trailingContent = { Text(readingTime(minutes(entry))) },
                        colors = ListItemDefaults.colors(
                            containerColor = background,
                            headlineColor = color,
                            trailingIconColor = if (here) color else MaterialTheme.colorScheme.onSurfaceVariant,
                        ),
                        modifier = Modifier
                            .clickable {
                                onJump(entry)
                                scope.launch { sheet.hide() }.invokeOnCompletion { onDismiss() }
                            }
                            .semantics { if (here) selected = true }
                            .padding(start = 8.dp + DEPTH_INDENT * entry.depth, end = 8.dp)
                            .testTag(TAG_CONTENTS_ENTRY),
                    )
                }
                // A part with chapters under it covers them as they scroll by, in the sheet's own color.
                val part = entry.depth == 0 && (outline.getOrNull(index + 1)?.depth ?: 0) > 0
                if (part) stickyHeader(contentType = "part") { row(container) } else item(contentType = "entry") { row(Color.Transparent) }
            }
        }
    }
}

/** How many entries show above the reader's as the sheet opens. */
private const val ABOVE_CURRENT = 2

/** How far each level of the book's nesting moves an entry in. */
private val DEPTH_INDENT = 16.dp

const val TAG_CONTENTS_SHEET = "contents-sheet"
const val TAG_CONTENTS_ENTRY = "contents-entry"
