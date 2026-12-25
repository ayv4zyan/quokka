package app.quokka.style

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/*
 * What the sheets that list places in the book share, so the contents, search and highlights read
 * as one: their text starts at one inset from the sheet's edge, and a group of rows is titled by one
 * heading that stays at the top while its rows pass under it.
 */

/** A row's pill, the reader's own entry, is inset from the sheet's edges like a navigation drawer's, and its text from the pill's. */
val SheetPillInset = 12.dp
val SheetPillPadding = 16.dp

/** Where a list sheet's text starts, from the sheet's edge: its title, its headings and its rows. */
val SheetTextInset = SheetPillInset + SheetPillPadding

/** A heading is shorter than a row, which is a touch target's height. */
val SheetHeadingHeight = 40.dp

/** Between a row's title and its label. */
val SheetLabelGap = 16.dp

/**
 * The title over a list sheet, and what it says under it, [subtitle], starting where the rows' text
 * does. The title is the app's, not the book's, so it is set like the app's other labels, in the
 * system face at a label's weight, and small enough that the book's titles below it lead.
 * TalkBack hears the title and what it says under it as the sheet's heading.
 * [action], an icon button for the whole list, sits at the end of the title's line.
 */
@Composable
fun SheetTitle(title: String, subtitle: String? = null, action: (@Composable () -> Unit)? = null) {
    Row(Modifier.padding(start = SheetTextInset, end = if (action == null) SheetTextInset else SheetPillInset, bottom = TITLE_GAP), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).semantics(mergeDescendants = true) { heading() }) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        action?.invoke()
    }
}

/**
 * The title of a group of rows, [title] as the book writes it, staying at the top of [list] while
 * the rows after it, at [index], pass under it: in small capitals in the reader's face, [fonts], with
 * a quiet [label] after it, in the sheet's own color, [background], with a hairline under it while
 * rows pass. A heading that is also a place to go takes its tap and its pill from [modifier], and the
 * colors that sit on that pill, [color] and [labelColor].
 */
@Composable
fun SheetHeading(
    title: String,
    label: String,
    fonts: FaceFonts,
    list: LazyListState,
    index: Int,
    background: Color,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.primary,
    labelColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
) {
    val covering by remember(list, index) {
        derivedStateOf { list.firstVisibleItemIndex > index || list.firstVisibleItemIndex == index && list.firstVisibleItemScrollOffset > 0 }
    }
    val edge = animateFloatAsState(if (covering) 1f else 0f, label = "heading edge")
    val hairline = MaterialTheme.colorScheme.outlineVariant
    Box(
        Modifier
            .fillMaxWidth()
            .background(background)
            .drawWithContent {
                drawContent()
                val alpha = edge.value
                if (alpha > 0f) {
                    val y = size.height - HAIRLINE.toPx() / 2
                    drawLine(hairline, Offset(0f, y), Offset(size.width, y), HAIRLINE.toPx(), alpha = alpha)
                }
            }
            .heightIn(min = SheetHeadingHeight)
            .padding(horizontal = SheetPillInset)
            .then(modifier)
            .semantics { heading() }
            .padding(horizontal = SheetPillPadding),
        contentAlignment = Alignment.CenterStart,
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(SheetLabelGap)) {
            BookTitle(title, fonts, style = MaterialTheme.typography.bodyLarge, color = color, heading = true, modifier = Modifier.weight(1f).alignByBaseline())
            SheetLabel(label, labelColor)
        }
    }
}

/** A row's quiet label after its title, as a reading time or a count, on the title's baseline, its figures lined up with the ones above and below. */
@Composable
fun RowScope.SheetLabel(text: String, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = TABULAR_FIGURES),
        color = color,
        maxLines = 1,
        modifier = Modifier.alignByBaseline(),
    )
}

private val TITLE_GAP = 4.dp
private val HAIRLINE = 1.dp
private const val TABULAR_FIGURES = "'tnum'"
