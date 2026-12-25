package app.quokka.reader.layout

import app.quokka.engine.model.MathCell
import app.quokka.engine.model.MathFraction
import app.quokka.engine.model.MathLimits
import app.quokka.engine.model.MathNode
import app.quokka.engine.model.MathOperator
import app.quokka.engine.model.MathPhantom
import app.quokka.engine.model.MathRoot
import app.quokka.engine.model.MathRow
import app.quokka.engine.model.MathScripts
import app.quokka.engine.model.MathSpace
import app.quokka.engine.model.MathTable
import app.quokka.engine.model.MathText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MathLayoutTest {
    /** A typeface whose every glyph is half an em wide: small letters half an em tall, capitals, digits and fences more. */
    private object Even : MathFont {
        override fun advance(text: String, face: MathFace, size: Float) = text.length * size / 2
        override fun ink(text: String, face: MathFace, size: Float): Ink = when {
            text == "\u2212" -> Ink(0f, -0.3f * size, size / 2, -0.2f * size)
            text in "()[]|" -> Ink(0f, -0.8f * size, size / 2, 0.2f * size)
            text.all { it in "acenox" } -> Ink(0f, -0.5f * size, text.length * size / 2, 0f)
            else -> Ink(0f, -0.7f * size, text.length * size / 2, 0f)
        }
    }

    private val x = MathText("x")
    private val two = MathText("2")
    private val half = MathFraction(MathText("1"), two)

    private fun layout(node: MathNode, display: Boolean = false) = MathLayout(Even, 100f).layout(node, display)

    /** Every piece of text with where it lands: x, baseline and size. */
    private fun glyphs(box: MathBox, x: Float = 0f, y: Float = 0f): Map<String, Triple<Float, Float, Float>> = buildMap {
        for (mark in box.marks) if (mark is Mark.Glyphs) put(mark.text, Triple(x + mark.x, y + mark.y, mark.size))
        for (part in box.parts) putAll(glyphs(part.box, x + part.x, y + part.y))
    }

    private fun shapes(box: MathBox): Int = box.marks.count { it is Mark.Shape } + box.parts.sumOf { shapes(it.box) }

    @Test
    fun `a script is smaller and off the line`() {
        val glyphs = glyphs(layout(MathScripts(x, sub = MathText("i"), sup = two)))
        val (_, sup, size) = glyphs.getValue("2")
        val (_, sub, _) = glyphs.getValue("i")
        assertTrue(sup < -30f && sub > 15f, "$glyphs")
        assertTrue(size in 60f..80f)
        // They never touch.
        assertTrue(sub - 0.7f * size > sup)
    }

    @Test
    fun `scripts of scripts stay large enough to read`() {
        var node: MathNode = two
        repeat(6) { node = MathScripts(x, sup = node) }
        assertTrue(glyphs(layout(node)).getValue("2").third >= 50f)
    }

    @Test
    fun `primes stay at the size and height the typeface gives them`() {
        val prime = glyphs(layout(MathScripts(MathText("f"), sup = MathOperator("'")))).getValue("\u2032")
        assertEquals(Triple(50f, 0f, 100f), prime)
    }

    @Test
    fun `a fraction sets its parts over and under its bar`() {
        val box = layout(half, display = true)
        val glyphs = glyphs(box)
        assertTrue(glyphs.getValue("1").second < -25f && glyphs.getValue("2").second > 25f)
        assertEquals(1, shapes(box))
        assertEquals(0, shapes(layout(MathFraction(x, two, bar = 0f))))
        // In running text its parts are smaller, so the line grows less.
        assertTrue(layout(half).height < box.height * 0.85f)
    }

    @Test
    fun `fences grow with what they hold and only then`() {
        fun fenced(inside: MathNode, stretchy: Boolean = true) = layout(MathRow(listOf(MathOperator("(", stretchy), inside, MathOperator(")", stretchy))), display = true)
        assertTrue("(" in glyphs(fenced(x)))
        val tall = fenced(half)
        assertTrue("(" !in glyphs(tall))
        assertEquals(3, shapes(tall))
        assertTrue(tall.height >= layout(half, display = true).height * 0.9f)
        assertTrue("(" in glyphs(fenced(half, stretchy = false)))
    }

    @Test
    fun `a fence grows with its own pair and not its neighbors`() {
        fun fence(text: String) = MathOperator(text, stretchy = true)
        val pair = listOf(fence("("), x, fence(")"))
        assertTrue("(" in glyphs(layout(MathRow(pair + half), display = true)))
        assertTrue("(" in glyphs(layout(MathRow(pair + fence("{") + half), display = true)))
        // A bar inside a pair is as tall as the pair.
        val set = layout(MathRow(listOf(fence("["), x, fence("|"), half, fence("]"))), display = true)
        assertTrue("|" !in glyphs(set) && "[" !in glyphs(set))
    }

    @Test
    fun `limits go over and under a sum on its own line and beside it in text`() {
        val sum = MathLimits(MathOperator("\u2211", large = true, movableLimits = true), under = x, over = MathText("n"))
        val display = glyphs(layout(sum, display = true))
        assertTrue(display.getValue("n").first < display.getValue("\u2211").first + 60f)
        val inline = glyphs(layout(sum))
        assertTrue(inline.getValue("n").first > inline.getValue("\u2211").first + 50f)
        assertTrue(layout(sum).height < layout(sum, display = true).height)
    }

    @Test
    fun `an accent sits on its letter without shrinking it`() {
        val box = layout(MathLimits(x, over = MathOperator("\u00AF", stretchy = true), accentOver = true))
        assertEquals(50f, box.width)
        assertEquals(1, shapes(box))
        assertTrue(box.ascent in 55f..75f, "${box.ascent}")
    }

    @Test
    fun `an arrow reaches past its label`() {
        val label = MathText("maps to it")
        val box = layout(MathLimits(MathOperator("\u2192", stretchy = true), over = label))
        assertTrue(box.width > glyphs(box).getValue("maps to it").third * 0.5f * 10)
        assertEquals(1, shapes(box))
    }

    @Test
    fun `a root covers what it holds and makes room for its index`() {
        val square = layout(MathRoot(half))
        assertTrue(square.ascent > layout(half).ascent && square.width > layout(half).width)
        assertTrue(layout(MathRoot(x, index = MathText("n + 1"))).width > layout(MathRoot(x)).width)
    }

    @Test
    fun `a table lines up its rows and columns around the axis`() {
        val table = MathTable(listOf(listOf(MathCell(MathText("aa")), MathCell(MathText("b"))), listOf(MathCell(MathText("c")), MathCell(MathText("dd")))), columnLines = listOf(true))
        val box = layout(table)
        val glyphs = glyphs(box)
        assertEquals(glyphs.getValue("aa").second, glyphs.getValue("b").second)
        assertTrue(glyphs.getValue("c").second > glyphs.getValue("aa").second)
        assertEquals(glyphs.getValue("aa").first + 25f, glyphs.getValue("c").first)
        assertEquals(25f, (box.ascent - box.descent) / 2, 0.5f)
        assertEquals(1, shapes(box))
    }

    @Test
    fun `room and phantoms take their place and draw nothing`() {
        assertEquals(27.8f, layout(MathSpace(0.278f, soft = true)).width, 0.01f)
        val phantom = layout(MathPhantom(half))
        assertEquals(layout(half).width, phantom.width)
        assertTrue(glyphs(phantom).isEmpty() && shapes(phantom) == 0)
    }

    @Test
    fun `an empty formula has no size`() {
        assertEquals(0f, layout(MathRow(emptyList())).width)
        assertEquals(0f, layout(MathTable(emptyList())).height)
    }
}
