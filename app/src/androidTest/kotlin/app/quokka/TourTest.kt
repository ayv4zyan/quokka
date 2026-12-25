package app.quokka

import android.graphics.PointF
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import app.quokka.Device.onMain
import app.quokka.Device.openFromAnotherApp
import app.quokka.Device.reader
import app.quokka.Device.screenshot
import app.quokka.Device.settled
import app.quokka.engine.model.Block
import app.quokka.engine.model.Formula
import app.quokka.engine.model.Heading
import app.quokka.engine.model.Image
import app.quokka.engine.model.InlineFormula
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
import app.quokka.reader.ReaderView
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Screenshots of every kind of block in real books, for a person to read. `scripts/e2e.sh` saves
 * them as `build/e2e/tour-<book>-<kind>.png`.
 */
@VisualReview
@RunWith(AndroidJUnit4::class)
class TourTest {
    private val kinds: List<Pair<String, (Block) -> Boolean>> = listOf(
        "heading" to { it is Heading },
        "picture" to { it is Image },
        "table" to { it is Table },
        "preformatted" to { it is Preformatted },
        "formula" to { it is Formula },
        "inline-formula" to { hasSpan(it) { style -> style is InlineFormula } },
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

/**
 * The widest tables in the books that have the most of them, at the default text size, for a
 * person to read; a table squeezed narrower than its words also opens at its natural width.
 */
@VisualReview
@RunWith(AndroidJUnit4::class)
class WideTableTour {
    @Test
    fun widestTables() {
        QuokkaApp.of(Device.instrumentation.targetContext).style.textSizeSp = ReaderView.DEFAULT_TEXT_SIZE
        for ((file, title) in Tour.TABLES) {
            openFromAnotherApp(file)
            val view = reader(title)
            val stream = ReadingStream(view.book!!)
            val name = file.substringBefore('.')
            val tables = (0 until stream.size).mapNotNull { index -> (stream.block(index) as? Table)?.let { index to columns(it) } }
            for ((rank, table) in tables.sortedByDescending { it.second }.take(3).withIndex()) {
                val position = stream.position(table.first)
                onMain { view.jumpTo(position) }
                val place = settled(view)
                val shot = "table-$name-${rank + 1}-${table.second}-columns"
                screenshot(shot)
                // A tap on the first cell of its first row below the head, which is on screen; on a table
                // drawn smaller than its words, whose text can't be selected, a tap on its top.
                val secondRow = stream.block(table.first).plainText().indexOf('\n') + 1
                val cell = onMain { view.centerOf(Position(position.chapter, position.block, secondRow)) }
                    ?: onMain { view.lineTopOf(position) }?.let { PointF(Device.ui.displayWidth / 2f, it + Device.px(12f)) }
                    ?: continue
                Device.tap(cell.x.toInt(), cell.y.toInt())
                if (Device.ui.wait(Until.findObject(By.res("picture-viewer")), 1_500) != null) {
                    Viewing.still()
                    screenshot("$shot-open")
                    Device.ui.pressBack()
                    Device.ui.wait(Until.gone(By.res("picture-viewer")), 3_000)
                } else if (settled(view) != place) {
                    // The cell was a link.
                    Device.ui.pressBack()
                }
            }
        }
    }

    private fun columns(table: Table) = table.rows.maxOf { row -> row.cells.sumOf { it.colSpan } }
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

    val TABLES = listOf(
        "GhV-oeb-page.epub" to "Guide Hachette",
        "epub30-spec.epub" to "EPUB 3.0 Specification",
        "jlreq-in-english.epub" to "Requirements for Japanese",
        "jlreq-in-japanese.epub" to "日本語組版処理の要件",
        "internallinks.epub" to "IDに漢字",
    )
}
