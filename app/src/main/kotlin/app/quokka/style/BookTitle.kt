package app.quokka.style

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import java.util.Locale

/**
 * A title from the book, as the contents, the scrubber and the bar name it: set in the reader's
 * face, [fonts], like the text it names, at [style]'s size. A title in capitals, as "CHAPTER XXIV",
 * shows in small capitals, as a printed contents page sets it; a [heading] shows in small capitals
 * whatever its case, its capitals staying capitals. TalkBack hears the title as the book writes it.
 */
@Composable
fun BookTitle(
    title: String,
    fonts: FaceFonts,
    style: TextStyle,
    color: Color,
    modifier: Modifier = Modifier,
    maxLines: Int = 1,
    heading: Boolean = false,
) {
    val capitals = remember(title) { inCapitals(title) }
    val display = remember(title, capitals) { if (capitals) title.lowercase(Locale.ROOT) else title }
    val base = inBookFace(fonts, style)
    val titleStyle = remember(base, capitals, heading) {
        base.copy(
            fontWeight = FontWeight.Normal,
            fontFeatureSettings = if (capitals || heading) SMALL_CAPS else null,
        )
    }
    Text(
        // The font's small capitals stand in for lowercase letters, so capitals become lowercase to take them.
        display,
        style = titleStyle,
        color = color,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier.clearAndSetSemantics { text = AnnotatedString(title) },
    )
}

/**
 * [style] for the book's own words wherever they show outside the page, as a title, a search's
 * snippet or a highlight: in the reader's face, [fonts], as the page and its footnotes set them,
 * sized so its lowercase stands as tall as the default face's would at [style]'s size.
 */
@Composable
fun inBookFace(fonts: FaceFonts, style: TextStyle): TextStyle = remember(fonts, style) {
    style.copy(fontFamily = fonts.composeFamily, fontSize = style.fontSize * fonts.sizeScale, lineHeight = style.lineHeight * fonts.sizeScale)
}

/**
 * Whether [title] is set in capitals: it has letters, and every one is a capital, as "BOOK TWO: 1805"
 * or "CHAPTER XXIV". Digits and punctuation don't count either way.
 */
fun inCapitals(title: String): Boolean = title.any(Char::isLetter) && title.none { it.isLetter() && !it.isUpperCase() }

/** Small capitals from the font, with the old-style figures that sit among them as lining figures don't. */
private const val SMALL_CAPS = "'smcp', 'onum'"
