package app.quokka.reader.highlights

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.quokka.R
import app.quokka.library.OpenBook
import app.quokka.style.SheetDragHandle
import app.quokka.style.SheetShape
import app.quokka.style.modalSheetShadow
import app.quokka.style.sheetContainerColor

/** Every highlight in [book] in reading order, each under its chapter's title. Tapping one goes there. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalComposeUiApi::class)
@Composable
fun HighlightsSheet(book: OpenBook, highlights: List<PlacedHighlight>, onJump: (PlacedHighlight) -> Unit, onDismiss: () -> Unit) {
    val sheet = rememberModalBottomSheetState()
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheet,
        shape = SheetShape,
        containerColor = sheetContainerColor(),
        dragHandle = { SheetDragHandle() },
        modifier = Modifier.modalSheetShadow(sheet).semantics { testTagsAsResourceId = true }.testTag("highlights-sheet"),
    ) {
        Text(
            stringResource(R.string.highlights),
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.padding(start = 24.dp, end = 24.dp, bottom = 8.dp),
        )
        if (highlights.isEmpty()) {
            Text(
                stringResource(R.string.no_highlights),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 16.dp).navigationBarsPadding().testTag("no-highlights"),
            )
            return@ModalBottomSheet
        }
        LazyColumn(Modifier.fillMaxWidth().navigationBarsPadding()) {
            items(highlights, key = { it.highlight.id }) { placed ->
                val chapter = book.book.chapters[book.stream.chapter(placed.range.start.index)].title
                ListItem(
                    overlineContent = chapter?.let { { Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis) } },
                    headlineContent = { Text(placed.highlight.text, maxLines = 4, overflow = TextOverflow.Ellipsis) },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    modifier = Modifier.clickable { onJump(placed) }.padding(horizontal = 8.dp).testTag("highlight"),
                )
            }
        }
    }
}

/** The bottom bar's button that opens [HighlightsSheet]. */
@Composable
fun HighlightsButton(onClick: () -> Unit) {
    IconButton(onClick = onClick) {
        Icon(painterResource(R.drawable.ic_highlight), contentDescription = stringResource(R.string.highlights))
    }
}
