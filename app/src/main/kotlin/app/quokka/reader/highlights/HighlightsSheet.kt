package app.quokka.reader.highlights

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.quokka.R
import app.quokka.library.OpenBook
import app.quokka.style.BookTitle
import app.quokka.style.FaceFonts
import app.quokka.style.QuokkaSheet
import app.quokka.style.SheetTextInset
import app.quokka.style.SheetTitle
import app.quokka.style.inBookFace
import app.quokka.style.rememberQuokkaSheetState
import app.quokka.style.rememberSheetDismisser

/**
 * Every highlight in [book] in reading order, each under the title of its place in the contents,
 * the title and the highlighted words set in the reader's face, [fonts], as the page sets them.
 * Tapping one goes there, and one button shares them all.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalComposeUiApi::class)
@Composable
fun HighlightsSheet(book: OpenBook, highlights: List<PlacedHighlight>, fonts: FaceFonts, onJump: (PlacedHighlight) -> Unit, onShare: () -> Unit, onDismiss: () -> Unit) {
    val sheet = rememberQuokkaSheetState(skipPartial = false)
    val dismisser = rememberSheetDismisser(sheet, onDismiss)
    QuokkaSheet(
        onDismiss = onDismiss,
        sheet = sheet,
        // The highlights scroll on under the navigation bar, and the last one stops above it.
        windowInsets = { BottomSheetDefaults.modalWindowInsets.only(WindowInsetsSides.Top) },
        tag = "highlights-sheet",
    ) {
        SheetTitle(
            stringResource(R.string.highlights),
            action = if (highlights.isEmpty()) null else {
                {
                    IconButton(onClick = onShare, modifier = Modifier.testTag("share-highlights")) {
                        Icon(painterResource(R.drawable.ic_share), contentDescription = stringResource(R.string.share_highlights))
                    }
                }
            },
        )
        if (highlights.isEmpty()) {
            Text(
                stringResource(R.string.no_highlights),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = SheetTextInset, vertical = 16.dp).navigationBarsPadding().testTag("no-highlights"),
            )
            return@QuokkaSheet
        }
        val highlightStyle = inBookFace(fonts, MaterialTheme.typography.bodyLarge)
        LazyColumn(Modifier.fillMaxWidth(), contentPadding = WindowInsets.navigationBars.asPaddingValues()) {
            items(highlights, key = { it.highlight.id }) { placed ->
                val section = book.contents.sections[book.contents.sectionAt(placed.range.start.index)]
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clickable { dismisser.dismiss(before = { onJump(placed) }) }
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
