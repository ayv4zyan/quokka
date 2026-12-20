package app.quokka.library

import android.graphics.ImageDecoder
import android.util.LruCache
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.text.modifiers.TextAutoSizeLayoutScope
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import app.quokka.QuokkaApp
import app.quokka.style.Face
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/**
 * [book]'s cover in a place as wide as [modifier] makes it and half as tall again, like most
 * printed books: its own picture, or for a book without one a calm typographic cover in a color of
 * its own. A picture keeps its own shape, standing on the place's bottom edge like a book on a shelf.
 */
@Composable
fun Cover(book: Shelved, modifier: Modifier = Modifier) {
    Box(modifier.aspectRatio(COVER_ASPECT), contentAlignment = Alignment.BottomCenter) {
        val file = book.cover
        if (file == null) Bound(Modifier.fillMaxSize()) { TypographicCover(book) } else PictureCover(file, book)
    }
}

/** The cover picture, decoded off the main thread the first time and kept while the app runs. */
@Composable
private fun PictureCover(file: File, book: Shelved) {
    val picture by produceState(covers.get(file.path)?.let(Picture::Shown) ?: Picture.Loading, file) {
        val cached = covers.get(file.path)
        if (cached != null) {
            value = Picture.Shown(cached)
        } else {
            value = Picture.Loading
            value = withContext(Dispatchers.IO) { decode(file) }?.let(Picture::Shown) ?: Picture.Missing
        }
    }
    // A cover already decoded shows at once; one decoded now fades in.
    val alpha = animateFloatAsState(if (picture is Picture.Shown) 1f else 0f, label = "cover")
    when (val shown = picture) {
        Picture.Loading -> Bound(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceContainerHighest)) {}
        Picture.Missing -> Bound(Modifier.fillMaxSize()) { TypographicCover(book) }
        is Picture.Shown -> {
            // Within reason: an odd banner or sliver is cropped toward a book's shape rather than shown as a strip.
            val aspect = (shown.image.width.toFloat() / shown.image.height).coerceIn(NARROWEST_COVER, WIDEST_COVER)
            Bound(Modifier.aspectRatio(aspect).graphicsLayer { this.alpha = alpha.value }) {
                // A picture with see-through parts was made for a white page: it stands on paper, so its ink shows in the dark too.
                Image(shown.image, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize().background(PAPER))
            }
        }
    }
}

/** A cover's edge: rounded a little, lifted off the page, with a hairline so light or dark covers keep their shape. */
@Composable
private fun Bound(modifier: Modifier, content: @Composable () -> Unit) {
    val rim = if (isSystemInDarkTheme()) Color.White.copy(alpha = 0.14f) else Color.Black.copy(alpha = 0.12f)
    Box(modifier.shadow(2.dp, COVER_SHAPE).clip(COVER_SHAPE)) {
        content()
        Box(Modifier.matchParentSize().border(0.5.dp, rim, COVER_SHAPE))
    }
}

private sealed interface Picture {
    data object Loading : Picture

    data object Missing : Picture

    class Shown(val image: ImageBitmap) : Picture
}

private fun decode(file: File): ImageBitmap? = try {
    ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)).asImageBitmap().also { covers.put(file.path, it) }
} catch (_: IOException) {
    null
}

/** Decoded cover thumbnails by path. They live in graphics memory, so keeping a shelf's worth costs the app's heap little. */
private val covers = LruCache<String, ImageBitmap>(96)

/**
 * A cover set in type, for a book that has no picture: the title large in Literata, the author
 * small, on a color derived from the book's id, so each book keeps its own color. The bundled face
 * makes it the same cover on every phone, and the same type as its launcher shortcut. TalkBack
 * skips its type: the title and author shown with the cover already say it.
 */
@Composable
private fun TypographicCover(book: Shelved) {
    val serif = QuokkaApp.of(LocalContext.current).fonts.of(Face.LITERATA).composeFamily
    BoxWithConstraints(Modifier.fillMaxSize().background(coverColor(book.id)).clearAndSetSemantics {}) {
        val unit = maxWidth / 12
        val density = LocalDensity.current
        val frame = PAPER.copy(alpha = 0.3f)
        Box(Modifier.fillMaxSize().padding(unit * 0.6f).border(1.dp, frame))
        Column(Modifier.fillMaxSize().padding(unit * 1.4f)) {
            BasicText(
                book.title,
                style = TextStyle(color = PAPER, fontFamily = serif, lineHeight = 1.15.em),
                overflow = TextOverflow.Ellipsis,
                autoSize = with(density) { WholeWords(min = (unit * 1.1f).toSp(), max = (unit * 2f).toSp()) },
                modifier = Modifier.weight(1f).fillMaxWidth(),
            )
            Box(Modifier.padding(vertical = unit * 0.6f).width(unit * 2).height(1.dp).background(PAPER.copy(alpha = 0.6f)))
            if (book.author != null) {
                BasicText(
                    book.author,
                    style = TextStyle(color = PAPER.copy(alpha = 0.85f), fontSize = with(density) { (unit * 0.9f).toSp() }, letterSpacing = 0.04.em),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            } else {
                Spacer(Modifier.height(unit))
            }
        }
    }
}

/**
 * The largest size from [max] down to [min] at which a title fits its box with every word whole,
 * as a typesetter would set it: never "Geograph" on one line and "y" on the next.
 */
private data class WholeWords(val min: TextUnit, val max: TextUnit) : TextAutoSize {
    override fun TextAutoSizeLayoutScope.getFontSize(constraints: Constraints, text: AnnotatedString): TextUnit {
        fun fits(size: Float): Boolean {
            val layout = performLayout(constraints, text, size.sp)
            return !layout.didOverflowHeight && !layout.breaksWord(text.text)
        }
        if (fits(max.value)) return max
        var low = min.value
        var high = max.value
        var best = min.value
        repeat(SEARCH_STEPS) {
            val mid = (low + high) / 2f
            if (fits(mid)) {
                best = mid
                low = mid
            } else {
                high = mid
            }
        }
        return best.sp
    }

    private fun TextLayoutResult.breaksWord(text: String) = (0 until lineCount - 1).any { line ->
        val end = getLineEnd(line)
        end in 1 until text.length && text[end - 1].isLetterOrDigit() && text[end].isLetterOrDigit()
    }

    private companion object {
        const val SEARCH_STEPS = 5
    }
}

/** A calm, deep color for book [id]'s typographic cover: the same book always gets the same one. */
fun coverColor(id: String): Color = COVER_COLORS[Math.floorMod(id.hashCode(), COVER_COLORS.size)]

/** Muted inks that cream type reads well on, none of them loud next to the others. */
private val COVER_COLORS = listOf(
    Color(0xFF3E5C50), // sage
    Color(0xFF3B4A63), // slate
    Color(0xFF7A4B3A), // terracotta
    Color(0xFF5B3F5E), // plum
    Color(0xFF6E5A2E), // ochre
    Color(0xFF2F5D62), // teal
    Color(0xFF6E3B47), // wine
    Color(0xFF4F5B35), // olive
)

/** The cream of the quokka's paper, for type on a cover. */
internal val PAPER = Color(0xFFFFFAF2)

private const val COVER_ASPECT = 2f / 3f
internal const val NARROWEST_COVER = 0.5f
internal const val WIDEST_COVER = 1f
private val COVER_SHAPE = RoundedCornerShape(6.dp)
