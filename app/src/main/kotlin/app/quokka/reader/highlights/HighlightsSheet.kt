package app.quokka.reader.highlights

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.quokka.R
import app.quokka.library.OpenBook
import app.quokka.style.BookTitle
import app.quokka.style.FaceFonts
import app.quokka.style.SheetDragHandle
import app.quokka.style.SheetShape
import app.quokka.style.SheetTextInset
import app.quokka.style.SheetTitle
import app.quokka.style.inBookFace
import app.quokka.style.modalSheetShadow
import app.quokka.style.sheetContainerColor

/**
 * Every highlight in [book] in reading order, each under the title of its place in the contents,
 * the title and the highlighted words set in the reader's face, [fonts], as the page sets them.
 * Tapping one goes there.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalComposeUiApi::class)
@Composable
fun HighlightsSheet(book: OpenBook, highlights: List<PlacedHighlight>, fonts: FaceFonts, onJump: (PlacedHighlight) -> Unit, onDismiss: () -> Unit) {
    val sheet = rememberModalBottomSheetState()
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheet,
        shape = SheetShape,
        containerColor = sheetContainerColor(),
        dragHandle = { SheetDragHandle() },
        modifier = Modifier.modalSheetShadow(sheet).semantics { testTagsAsResourceId = true }.testTag("highlights-sheet"),
    ) {
        SheetTitle(stringResource(R.string.highlights))
        if (highlights.isEmpty()) {
            Text(
                stringResource(R.string.no_highlights),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = SheetTextInset, vertical = 16.dp).navigationBarsPadding().testTag("no-highlights"),
            )
            return@ModalBottomSheet
        }
        val highlightStyle = inBookFace(fonts, MaterialTheme.typography.bodyLarge)
        LazyColumn(Modifier.fillMaxWidth().navigationBarsPadding()) {
            items(highlights, key = { it.highlight.id }) { placed ->
                val section = book.contents.sections[book.contents.sectionAt(placed.range.start.index)]
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clickable { onJump(placed) }
                        .heightIn(min = ROW_HEIGHT)
                        .padding(horizontal = SheetTextInset, vertical = ROW_PADDING)
                        .testTag("highlight"),
                    verticalArrangement = Arrangement.Center,
                ) {
                    BookTitle(section.title, fonts, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(placed.highlight.text, style = highlightStyle, maxLines = 4, overflow = TextOverflow.Ellipsis)
                }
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

/** A highlight's row is as tall as a two-line list item, its text centered in it. */
private val ROW_HEIGHT = 72.dp
private val ROW_PADDING = 8.dp
