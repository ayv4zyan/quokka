package app.quokka

import android.content.Intent
import android.net.Uri
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import app.quokka.Device.onMain
import app.quokka.Device.screenshot
import app.quokka.Device.settled
import app.quokka.Device.ui
import app.quokka.Viewing.still
import app.quokka.Viewing.viewer
import app.quokka.Viewing.viewerGone
import app.quokka.engine.model.Block
import app.quokka.engine.model.Formula
import app.quokka.engine.position.Position
import app.quokka.engine.position.ReadingStream
import app.quokka.reader.ReaderView
import app.quokka.reader.selection.text
import app.quokka.style.Theme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Formulas drawn in the text: read, selected, opened and spoken in a book made of them. */
@RunWith(AndroidJUnit4::class)
class FormulaTest {
    private val app get() = QuokkaApp.of(Device.instrumentation.targetContext)

    /** Runs [check] on a book holding [body], opened in the reader. */
    private fun reading(title: String, body: String, check: (ReaderView, ReadingStream) -> Unit) {
        val file = File.createTempFile("formulas", ".epub", app.cacheDir)
        file.writeBytes(Books.epub(title, withCover = false, body = body))
        Device.emptyLibrary()
        Device.launch()
        Device.library()
        val model = Device.viewModel()
        try {
            onMain { model.start(Intent(Intent.ACTION_VIEW, Uri.fromFile(file))) }
            val view = Device.reader(title)
            settled(view)
            check(view, ReadingStream(view.book!!))
        } finally {
            file.delete()
        }
    }

    private fun ReadingStream.find(test: (Block) -> Boolean): Position = position((0 until size).first { test(block(it)) })

    /** Shows [position] at the reading line. */
    private fun show(view: ReaderView, position: Position) {
        onMain { view.jumpTo(position) }
        settled(view)
    }

    @Test
    fun aFormulaInASentenceIsSelectedAndCopiedWhole() = reading("Inline formulas", INLINE) { view, stream ->
        screenshot("formula-inline")
        val at = stream.find { "mc²" in it.plainText() }
        val text = stream.block(stream.indexAtOrAfter(at)).plainText()
        val offset = text.indexOf("mc²")
        val center = checkNotNull(onMain { view.centerOf(Position(at.chapter, at.block, offset)) })
        Device.longPress(center.x, center.y) { view.selected != null }
        assertEquals("mc²", onMain { view.selected?.let { stream.text(it) } })
        screenshot("formula-selected")
        onMain { view.clearSelection() }
        // Drawn at its full size, a formula has nothing more to show fullscreen.
        assertNull(ui.findObject(By.res("picture-viewer")))
    }

    @Test
    fun formulasReadAloudAsTheyAreWritten() = reading("Spoken formulas", INLINE) { _, _ ->
        fun texts(node: AccessibilityNodeInfo): List<String> =
            listOfNotNull(node.text?.toString(), node.contentDescription?.toString()) + (0 until node.childCount).mapNotNull(node::getChild).flatMap(::texts)
        val spoken = Device.waitFor(what = "the page to be read") {
            texts(Device.instrumentation.uiAutomation.rootInActiveWindow).takeIf { all -> all.any { "mc²" in it } }
        }
        assertTrue(spoken.toString(), spoken.any { it.startsWith("Energy is E = mc², and") })
        assertTrue(spoken.toString(), "the area of a circle" in spoken)
        assertTrue(spoken.none { '\u2060' in it || '\uFFFC' in it })
    }

    @Test
    fun aFormulaWiderThanTheTextOpensAtReadingSize() = reading("A wide formula", WIDE) { view, stream ->
        val at = stream.find { it is Formula }
        show(view, at)
        val top = checkNotNull(onMain { view.lineTopOf(at) })
        screenshot("formula-wide")
        Device.tap(ui.displayWidth / 2, top + Device.px(8f).toInt())
        assertNotNull(viewer().contentDescription)
        val shown = still()
        assertTrue("Not across the screen: $shown", shown.width() > ui.displayWidth * 0.95f)
        screenshot("formula-wide-open")
        ui.pressBack()
        viewerGone()
    }

    @Test
    fun everyKindOfFormulaIsDrawn() = reading("Every formula", EVERY) { view, stream ->
        assertTrue((0 until stream.size).count { stream.block(it) is Formula } > 15)
        for (index in 0 until stream.size step 7) {
            show(view, stream.position(index))
            screenshot("formula-every-${index / 7}")
        }
        // Dark, in the text's own color.
        val before = app.style.theme.value
        try {
            onMain { app.style.choose(Theme.DARK) }
            settled(view)
            screenshot("formula-dark")
        } finally {
            onMain { app.style.choose(before) }
        }
    }

    private companion object {
        fun math(content: String, attributes: String = "") = "<math xmlns=\"http://www.w3.org/1998/Math/MathML\" $attributes>$content</math>"
        fun block(content: String, attributes: String = "") = math(content, "display=\"block\" $attributes")

        const val SQUARE = "<msup><mi>x</mi><mn>2</mn></msup>"
        const val QUADRATIC = "<mi>x</mi><mo>=</mo><mfrac><mrow><mo>-</mo><mi>b</mi><mo>±</mo><msqrt><msup><mi>b</mi><mn>2</mn></msup><mo>-</mo><mn>4</mn><mi>a</mi><mi>c</mi></msqrt></mrow><mrow><mn>2</mn><mi>a</mi></mrow></mfrac>"
        const val SUM = "<munderover><mo>∑</mo><mrow><mi>n</mi><mo>=</mo><mn>1</mn></mrow><mi>∞</mi></munderover><mfrac><mn>1</mn><msup><mi>n</mi><mn>2</mn></msup></mfrac><mo>=</mo><mfrac><msup><mi>π</mi><mn>2</mn></msup><mn>6</mn></mfrac>"
        const val HALF = "<mfrac><mn>1</mn><mn>2</mn></mfrac>"

        fun matrix(open: String, close: String) = "<mrow><mo>$open</mo><mtable><mtr><mtd><mi>a</mi></mtd><mtd><mi>b</mi></mtd></mtr><mtr><mtd><mi>c</mi></mtd><mtd><mi>d</mi></mtd></mtr></mtable><mo>$close</mo></mrow>"

        val INLINE = "<h1>On ${math(SQUARE)}</h1>" +
            "<p>Energy is ${math("<mi>E</mi><mo>=</mo><mi>m</mi><msup><mi>c</mi><mn>2</mn></msup>")}, and a sentence goes on past it to a second line, where ${math(HALF)} of the reader's lines hold ${math("<msub><mi>a</mi><mn>1</mn></msub><mo>+</mo><msub><mi>a</mi><mn>2</mn></msub><mo>+</mo><mo>…</mo><mo>+</mo><msub><mi>a</mi><mi>n</mi></msub>")} and the others hold ${math(SUM)} between their words, so the lines are justified around what is drawn.</p>" +
            block("<mi>π</mi><msup><mi>r</mi><mn>2</mn></msup>", "alttext=\"the area of a circle\"") +
            "<p><em>Theorem.</em> <strong>Bold ${math(SQUARE)}</strong>, <em>slanted ${math("<mi>f</mi><mo>(</mo><mn>2</mn><mo>)</mo>")}</em>, a <a href='chapter.xhtml'>link ${math(SQUARE)}</a> and a raised e<sup>${math("<mi>i</mi><mi>π</mi>")}</sup>.</p>" +
            "<table><tr><th>Shape</th><th>Area</th></tr><tr><td>Circle</td><td>${math("<mi>π</mi><msup><mi>r</mi><mn>2</mn></msup>")}</td></tr><tr><td>Triangle</td><td>${math("$HALF<mi>b</mi><mi>h</mi>")}</td></tr></table>" +
            "<ul><li>${math(QUADRATIC)}</li><li>Text</li></ul>"

        val WIDE = "<p>Before.</p>" + block((1..14).joinToString("<mo>+</mo>") { "<msub><mi>x</mi><mn>$it</mn></msub><msup><mi>y</mi><mn>$it</mn></msup>" } + "<mo>=</mo><mn>0</mn>") + "<p>After.</p>"

        val EVERY = listOf(
            QUADRATIC, SUM,
            "<msubsup><mo>∫</mo><mn>0</mn><mi>∞</mi></msubsup><msup><mi>e</mi><mrow><mo>-</mo><msup><mi>x</mi><mn>2</mn></msup></mrow></msup><mi>d</mi><mi>x</mi><mo>=</mo><mfrac><msqrt><mi>π</mi></msqrt><mn>2</mn></mfrac>",
            matrix("(", ")") + matrix("[", "]") + matrix("{", "}") + matrix("|", "|") + matrix("‖", "‖"),
            matrix("⟨", "⟩") + matrix("⌊", "⌋") + matrix("⌈", "⌉") + matrix("⟦", "⟧"),
            "<mo>(</mo>$HALF<mo>)</mo><mo>[</mo>$HALF<mo>]</mo><mo>{</mo>$HALF<mo>}</mo><mo>|</mo>$HALF<mo>|</mo><mo>(</mo><mi>x</mi><mo>)</mo><mo>{</mo><mi>x</mi><mo>}</mo>",
            "<mi>f</mi><mo>(</mo><mi>x</mi><mo>)</mo><mo>=</mo><mrow><mo>{</mo><mtable columnalign='left'><mtr><mtd><mi>x</mi></mtd><mtd><mtext>if </mtext><mi>x</mi><mo>≥</mo><mn>0</mn></mtd></mtr><mtr><mtd><mo>-</mo><mi>x</mi></mtd><mtd><mtext>otherwise</mtext></mtd></mtr></mtable></mrow>",
            "<msqrt><mi>x</mi></msqrt><mo>+</mo><mroot><mi>x</mi><mn>3</mn></mroot><mo>+</mo><msqrt><mn>1</mn><mo>+</mo><msqrt><mn>1</mn><mo>+</mo>$HALF</msqrt></msqrt>",
            listOf("^", "~", "¯", "→", "˙", "¨", "ˇ", "˘", "´", "`", "˚").joinToString("") { "<mover accent='true'><mi>v</mi><mo>$it</mo></mover><mspace width='0.4em'/>" } +
                "<mover><mrow><mi>A</mi><mi>B</mi><mi>C</mi></mrow><mo>¯</mo></mover><mspace width='0.4em'/><mover><mrow><mi>A</mi><mi>B</mi></mrow><mo>→</mo></mover>",
            "<munder><munder><mrow><mi>a</mi><mo>+</mo><mi>b</mi><mo>+</mo><mi>c</mi></mrow><mo>⏟</mo></munder><mtext>three terms</mtext></munder><mo>+</mo><mover><mover><mrow><mi>d</mi><mo>+</mo><mi>e</mi></mrow><mo>⏞</mo></mover><mn>2</mn></mover>",
            "<mi>A</mi><mover><mo>→</mo><mtext>maps to</mtext></mover><mi>B</mi><mo>⇒</mo><mi>C</mi>",
            "<munder><mo>lim</mo><mrow><mi>n</mi><mo>→</mo><mi>∞</mi></mrow></munder><msup><mrow><mo>(</mo><mn>1</mn><mo>+</mo><mfrac><mn>1</mn><mi>n</mi></mfrac><mo>)</mo></mrow><mi>n</mi></msup><mo>=</mo><mi>e</mi>",
            "<mo>(</mo><mfrac linethickness='0'><mi>n</mi><mi>k</mi></mfrac><mo>)</mo><mo>=</mo><mfrac><mrow><mi>n</mi><mo>!</mo></mrow><mrow><mi>k</mi><mo>!</mo><mo>(</mo><mi>n</mi><mo>-</mo><mi>k</mi><mo>)</mo><mo>!</mo></mrow></mfrac>",
            "<msup><mi>f</mi><mo>′</mo></msup><mo>(</mo><mi>x</mi><mo>)</mo><mo>=</mo><msubsup><mi>x</mi><mi>i</mi><mn>2</mn></msubsup><mo>,</mo><mmultiscripts><mi>C</mi><mprescripts/><mn>6</mn><mn>12</mn></mmultiscripts><mo>,</mo><mi>sin</mi><mo>&#x2061;</mo><mi>θ</mi>",
            "<mi mathvariant='double-struck'>R</mi><mo>∋</mo><mi mathvariant='script'>L</mi><mo>≠</mo><mi mathvariant='fraktur'>g</mi><mo>∀</mo><mi>ε</mi><mo>∃</mo><mi mathvariant='bold'>v</mi><mo>∈</mo><mi>Ω</mi>",
            "<menclose notation='box'><mi>x</mi><mo>=</mo><mn>1</mn></menclose><mspace width='1em'/><menclose notation='updiagonalstrike'><mi>a</mi><mi>b</mi></menclose><mspace width='1em'/><menclose notation='circle'><mn>7</mn></menclose><mspace width='1em'/><menclose notation='longdiv'><mn>144</mn></menclose>",
            "<mfrac><mn>1</mn><mrow><mn>1</mn><mo>+</mo><mfrac><mn>1</mn><mrow><mn>1</mn><mo>+</mo><mfrac><mn>1</mn><mi>x</mi></mfrac></mrow></mfrac></mrow></mfrac><mo>≈</mo><msup><mi>x</mi><msup><mi>y</mi><mi>z</mi></msup></msup><mo>⋅</mo><mo>∏</mo><msub><mi>p</mi><mi>i</mi></msub>",
            "<mtable displaystyle='true' columnalign='right left' columnspacing='0em'><mtr><mtd><mi>a</mi></mtd><mtd><mo>=</mo><mi>b</mi><mo>+</mo><mi>c</mi></mtd></mtr><mtr><mtd><mi>a</mi><mo>+</mo><mi>d</mi></mtd><mtd><mo>=</mo>$HALF<mi>e</mi></mtd></mtr></mtable>",
        ).joinToString("") { block(it) }
    }
}
