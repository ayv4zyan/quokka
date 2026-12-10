package app.quokka

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.quokka.Device.onMain
import app.quokka.Device.openFromAnotherApp
import app.quokka.Device.reader
import app.quokka.Device.screenshot
import app.quokka.Device.settled
import app.quokka.engine.model.Block
import app.quokka.engine.model.Fallback
import app.quokka.engine.model.Heading
import app.quokka.engine.model.Image
import app.quokka.engine.model.InlineImage
import app.quokka.engine.model.NoteRef
import app.quokka.engine.model.Paragraph
import app.quokka.engine.model.Preformatted
import app.quokka.engine.model.SceneBreak
import app.quokka.engine.model.SmallCaps
import app.quokka.engine.model.SpanStyle
import app.quokka.engine.model.Superscript
import app.quokka.engine.model.Table
import app.quokka.engine.position.Position
import app.quokka.engine.position.ReadingStream
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Screenshots of every kind of block in real books, for a person to read. `scripts/e2e.sh` saves
 * them as `build/e2e/tour-<book>-<kind>.png`.
 */
@RunWith(AndroidJUnit4::class)
class TourTest {
    private val kinds: List<Pair<String, (Block) -> Boolean>> = listOf(
        "heading" to { it is Heading },
        "picture" to { it is Image },
        "table" to { it is Table },
        "preformatted" to { it is Preformatted },
        "math" to { it is Fallback },
        "ornament" to { it is SceneBreak },
        "quote" to { it.nesting.quoteDepth > 0 },
        "list" to { it.nesting.marker != null },
        "note" to { hasSpan(it) { style -> style is NoteRef } },
        "small-caps" to { hasSpan(it) { style -> style == SmallCaps } },
        "superscript" to { hasSpan(it) { style -> style == Superscript } },
        "inline-picture" to { hasSpan(it) { style -> style is InlineImage } },
    )

    private fun hasSpan(block: Block, test: (SpanStyle) -> Boolean) = block is Paragraph && block.text.spans.any { test(it.style) }

    @Test
    fun everyKindOfBlock() {
        for ((file, title) in Tour.BOOKS) {
            openFromAnotherApp(file)
            val view = reader(title)
            val stream = ReadingStream(view.book!!)
            val name = file.substringBefore('.')
            settled(view)
            screenshot("tour-$name-start")
            for ((kind, matches) in kinds) {
                // Past the front matter, where a book's own text has begun.
                val from = stream.size / 20
                val index = (from until stream.size).firstOrNull { matches(stream.block(it)) } ?: (0 until from).firstOrNull { matches(stream.block(it)) } ?: continue
                val position = stream.position(index)
                // A line or two of what comes before, so the block is seen in its place.
                onMain { view.jumpTo(Position(position.chapter, maxOf(0, position.block - 1))) }
                settled(view)
                screenshot("tour-$name-$kind")
            }
        }
    }
}

object Tour {
    val BOOKS = listOf(
        "pg2701.epub3.epub" to "Moby Dick",
        "wasteland.epub" to "The Waste Land",
        "internallinks.epub" to "IDに漢字",
        "linear-algebra.epub" to "A First Course in Linear Algebra",
        "GhV-oeb-page.epub" to "Guide Hachette",
        "childrens-literature.epub" to "Children",
        "WCAG.epub" to "World Cultures",
        "regime-anticancer-arabic.epub" to "Le Vrai Régime",
        "pg1342.epub3.epub" to "Pride and Prejudice",
    )
}
