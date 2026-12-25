package app.quokka.engine

import app.quokka.engine.TestEpub.Companion.blocks
import app.quokka.engine.TestEpub.Companion.epub3
import app.quokka.engine.model.Align
import app.quokka.engine.model.Enclosure
import app.quokka.engine.model.Formula
import app.quokka.engine.model.Heading
import app.quokka.engine.model.InlineFormula
import app.quokka.engine.model.MathEnclosed
import app.quokka.engine.model.MathFraction
import app.quokka.engine.model.MathLength
import app.quokka.engine.model.MathLimits
import app.quokka.engine.model.MathNode
import app.quokka.engine.model.MathOperator
import app.quokka.engine.model.MathPadded
import app.quokka.engine.model.MathPhantom
import app.quokka.engine.model.MathRoot
import app.quokka.engine.model.MathRow
import app.quokka.engine.model.MathScripts
import app.quokka.engine.model.MathSpace
import app.quokka.engine.model.MathStyled
import app.quokka.engine.model.MathTable
import app.quokka.engine.model.MathText
import app.quokka.engine.model.Paragraph
import app.quokka.engine.model.StyledText
import app.quokka.engine.model.Table
import app.quokka.engine.position.Contents
import app.quokka.engine.position.ReadingStream
import app.quokka.engine.search.BookSearch
import app.quokka.engine.storage.BookCodec
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FormulaTest {
    /** The formula of [markup] on its own line. */
    private fun formula(markup: String, attributes: String = "") =
        assertIs<Formula>(blocks("""<math display="block" $attributes>$markup</math>""").single())

    private fun line(markup: String) = formula(markup).text
    private fun content(markup: String) = formula(markup).content
    private fun paragraph(markup: String, lang: String? = null) =
        assertIs<Paragraph>(blocks("<p${lang?.let { " lang=\"$it\"" }.orEmpty()}>$markup</p>").single()).text

    /** What each inline formula covers. */
    private fun covered(text: StyledText) = text.spans.filter { it.style is InlineFormula }.map { text.text.substring(it.start, it.end) }
    private fun operators(node: MathNode) = (node as MathRow).children.filterIsInstance<MathOperator>()

    private val x = MathText("x", italic = true)
    private val two = MathText("2")

    @Test
    fun `an inline formula stays in its sentence and reads on one line`() {
        val text = paragraph("Let <math><mi>E</mi><mo>=</mo><mi>m</mi><msup><mi>c</mi><mn>2</mn></msup></math>, then.")
        assertEquals("Let E = mc², then.", text.text)
        // Its parts are apart, so a line may end after the equals sign.
        assertEquals(listOf("E", "=", "mc²"), covered(text))
        val part = assertIs<InlineFormula>(text.spans.last().style)
        assertEquals(MathRow(listOf(MathText("m", italic = true), MathScripts(MathText("c", italic = true), sup = two))), part.content)
    }

    @Test
    fun `a formula alone in its paragraph or marked as a block stands on its own line`() {
        val square = "<msup><mi>x</mi><mn>2</mn></msup>"
        for (body in listOf("<p> <math>$square</math> </p>", "<div><span class='eq'><!-- 1 --><math>$square</math></span></div>", "<math display='block'>$square</math>", "<math mode='display'>$square</math>")) {
            val block = assertIs<Formula>(blocks(body).single(), body)
            assertEquals("x²", block.plainText())
            assertEquals(MathScripts(x, sup = two), block.content)
        }
        val split = blocks("<p>So <math display='block'>$square</math> holds.</p>")
        assertEquals(listOf("So", "x²", "holds."), split.map { it.plainText() })
        // Alone in a span is not alone in its paragraph.
        assertEquals("x² grows", paragraph("<span><math>$square</math></span> grows").text)
    }

    @Test
    fun `a formula alone in a list item or a heading keeps its place there`() {
        val item = assertIs<Paragraph>(blocks("<ol><li><math><mi>x</mi></math></li></ol>").single())
        assertEquals(1, item.nesting.marker?.number)
        assertEquals(listOf("x"), covered(item.text))
        val heading = assertIs<Heading>(blocks("<h2><math><mi>x</mi></math></h2><p>Text</p>").first())
        assertEquals(listOf("x"), covered(heading.text))
    }

    @Test
    fun `formulas in table cells and notes are formulas`() {
        val table = assertIs<Table>(blocks("<table><tr><td>Area</td><td><math><mi>x</mi></math></td></tr><tr><td>Sum</td><td><math display='block'><mi>y</mi></math></td></tr></table>").single())
        assertEquals("Area\tx\nSum\ty", table.plainText())
        assertEquals(listOf("x"), covered(table.rows[0].cells[1].text))
        assertEquals(InlineFormula(MathStyled(MathText("y", italic = true), display = true)), table.rows[1].cells[1].text.spans.single().style)
        val notes = epub3("ch.xhtml" to "<p>Text</p><aside epub:type='footnote'><p>Here <math><mi>x</mi></math> is.</p></aside>").convert().chapters.single().notes
        assertEquals(listOf("x"), covered(assertIs<Paragraph>(notes.single()).text))
    }

    @Test
    fun `prefixed elements and entities are read`() {
        val block = blocks("""<m:math xmlns:m="http://www.w3.org/1998/Math/MathML" display="block"><m:mi>&alpha;</m:mi><m:mo>&le;</m:mo><m:mn>1</m:mn></m:math>""").single()
        assertEquals("α ≤ 1", block.plainText())
    }

    @Test
    fun `words for a formula are spoken but TeX and filler are not`() {
        val square = "<msup><mi>x</mi><mn>2</mn></msup>"
        assertEquals("x squared", formula(square, """alttext="x squared"""").spoken)
        assertEquals("x²", formula(square, """alttext="x squared"""").text)
        for (alt in listOf("x^2", "\\frac{a}{b} c", "Alternative text not available", "x²")) assertNull(formula(square, """alttext="$alt"""").spoken, alt)
        // A formula with words stays whole, so they are said once.
        val whole = paragraph("""Let <math alttext="a equals b"><mi>a</mi><mo>=</mo><mi>b</mi></math> be.""")
        assertEquals(listOf("a = b"), covered(whole))
    }

    @Test
    fun `an empty formula leaves its words or nothing`() {
        assertEquals("Let x squared be.", paragraph("""Let <math alttext="x squared"/> be.""").text)
        assertEquals("Let be.", paragraph("Let <math><mrow/></math> be.").text)
        assertEquals("Let be.", assertIs<Paragraph>(blocks("<p>Let <math class='h'><mi>x</mi></math> be.</p>", css = ".h { display: none }").single()).text.text)
    }

    @Test
    fun `a formula is preferred to the picture offered instead of it`() {
        val both = """Let <epub:switch xmlns:epub="http://www.idpf.org/2007/ops"><epub:case required-namespace="http://www.w3.org/1998/Math/MathML"><math><mi>x</mi></math></epub:case><epub:default>a letter</epub:default></epub:switch> be."""
        assertEquals("Let x be.", paragraph(both).text)
        val other = """Let <epub:switch xmlns:epub="http://www.idpf.org/2007/ops"><epub:case required-namespace="urn:chem">CML</epub:case><epub:default>a letter</epub:default></epub:switch> be."""
        assertEquals("Let a letter be.", paragraph(other).text)
    }

    @Test
    fun `fractions roots and scripts read on one line without losing what groups them`() {
        assertEquals("1/2", line("<mfrac><mn>1</mn><mn>2</mn></mfrac>"))
        assertEquals("(a + b)/2c", line("<mfrac><mrow><mi>a</mi><mo>+</mo><mi>b</mi></mrow><mrow><mn>2</mn><mi>c</mi></mrow></mfrac>"))
        assertEquals("√(x + 1)", line("<msqrt><mi>x</mi><mo>+</mo><mn>1</mn></msqrt>"))
        assertEquals("∛x", line("<mroot><mi>x</mi><mn>3</mn></mroot>"))
        assertEquals("ⁿ√x", line("<mroot><mi>x</mi><mi>n</mi></mroot>"))
        assertEquals("x₁²", line("<msubsup><mi>x</mi><mn>1</mn><mn>2</mn></msubsup>"))
        assertEquals("x^(a/b)", line("<msup><mi>x</mi><mfrac><mi>a</mi><mi>b</mi></mfrac></msup>"))
        assertEquals("f′(x)", line("<msup><mi>f</mi><mo>'</mo></msup><mo>(</mo><mi>x</mi><mo>)</mo>"))
        assertEquals("sin x", line("<mi>sin</mi><mo>&#x2061;</mo><mi>x</mi>"))
        assertEquals("∑_(i = 1)^n i", line("<munderover><mo>∑</mo><mrow><mi>i</mi><mo>=</mo><mn>1</mn></mrow><mi>n</mi></munderover><mi>i</mi>"))
        assertEquals("x\u0304 = v\u20D7", line("<mover><mi>x</mi><mo>¯</mo></mover><mo>=</mo><mover><mi>v</mi><mo>→</mo></mover>"))
        // A bar over more than a letter changes what is said: a conjugate, a mean, a complement.
        assertEquals("(2\u0305 +\u0305 3\u0305i\u0305)x", line("<mrow><mo>(</mo><mover accent='false'><mrow><mn>2</mn><mo>+</mo><mn>3</mn><mi>i</mi></mrow><mo accent='true'>¯</mo></mover><mo>)</mo></mrow><mi>x</mi>"))
        assertEquals("(AB)\u20D7", line("<mover><mrow><mi>A</mi><mi>B</mi></mrow><mo>→</mo></mover>"))
        assertEquals("a + b", line("<mover><mrow><mi>a</mi><mo>+</mo><mi>b</mi></mrow><mo>⏞</mo></mover>"))
        assertEquals("1/2 x", line("<mfrac><mn>1</mn><mn>2</mn></mfrac><mi>x</mi>"))
        assertEquals("√3/2", line("<mfrac><msqrt><mn>3</mn></msqrt><mn>2</mn></mfrac>"))
        assertEquals("[1, 0; 0, 1]", line("<mfenced open='[' close=']'><mtable><mtr><mtd><mn>1</mn></mtd><mtd><mn>0</mn></mtd></mtr><mtr><mtd><mn>0</mn></mtd><mtd><mn>1</mn></mtd></mtr></mtable></mfenced>"))
    }

    @Test
    fun `an operator takes room by where it stands`() {
        val difference = assertIs<MathRow>(content("<mi>a</mi><mo>-</mo><mi>b</mi>"))
        assertEquals(listOf(MathSpace(0.222f, soft = true), MathOperator("−"), MathSpace(0.222f, soft = true)), difference.children.subList(1, 4))
        assertEquals("−a", line("<mo>-</mo><mi>a</mi>"))
        assertEquals("a = −b", line("<mi>a</mi><mo>=</mo><mo>-</mo><mi>b</mi>"))
        assertEquals("(−b)", line("<mo>(</mo><mo>-</mo><mi>b</mi><mo>)</mo>"))
        assertEquals("a + … + b", line("<mi>a</mi><mo>+</mo><mo>…</mo><mo>+</mo><mi>b</mi>"))
        assertEquals("sin(x)", line("<mi>sin</mi><mo>&#x2061;</mo><mo>(</mo><mi>x</mi><mo>)</mo>"))
        assertEquals(MathSpace(0.167f, soft = true), assertIs<MathRow>(content("<mi>sin</mi><mo>&#x2061;</mo><mi>x</mi>")).children[2])
        assertEquals("a b", line("<mi>a</mi><mo lspace='1em' rspace='0'>&#x2062;</mo><mi>b</mi>"))
        // A relation keeps its room at the start of a cell or a line.
        assertEquals(MathSpace(0.278f, soft = true), assertIs<MathRow>(content("<mo>=</mo><mi>b</mi>")).children.first())
        assertEquals("a, b", line("<mfenced open='' close=''><mi>a</mi><mi>b</mi></mfenced>"))
    }

    @Test
    fun `operators grow as mathematics or the book says`() {
        assertEquals(listOf(true, true), operators(content("<mo>(</mo><mi>x</mi><mo>)</mo>")).map { it.stretchy })
        assertEquals(listOf(false, false), operators(content("<mo stretchy='false'>(</mo><mi>x</mi><mo stretchy='false'>)</mo>")).map { it.stretchy })
        val sum = operators(content("<mo>∑</mo><mi>x</mi>")).single()
        assertTrue(sum.large && sum.movableLimits)
        val integral = operators(content("<mo>∫</mo><mi>x</mi>")).single()
        assertTrue(integral.large && !integral.movableLimits)
        assertEquals(1.2f, operators(content("<mo minsize='1.2em' maxsize='1.2em'>(</mo><mi>x</mi>")).single().minSize)
    }

    @Test
    fun `letters take the alphabet they are set in`() {
        assertEquals(MathText("x", italic = true), content("<mi>x</mi>"))
        assertEquals(MathText("sin"), content("<mi>sin</mi>"))
        assertEquals(MathText("x"), content("<mi mathvariant='normal'>x</mi>"))
        assertEquals(MathText("v", bold = true), content("<mi mathvariant='bold'>v</mi>"))
        assertEquals(MathText("∞"), content("<mi>∞</mi>"))
        assertEquals("ℝ", line("<mi mathvariant='double-struck'>R</mi>"))
        assertEquals("ℒ", line("<mstyle mathvariant='script'><mi>L</mi></mstyle>"))
    }

    @Test
    fun `accents braces and limits are told apart`() {
        val hat = assertIs<MathLimits>(content("<mover><mi>x</mi><mo>^</mo></mover>"))
        assertTrue(hat.accentOver)
        val limit = assertIs<MathLimits>(content("<munder><mi>lim</mi><mi>n</mi></munder>"))
        assertTrue(!limit.accentUnder)
        assertEquals("x_(n terms)", line("<munder><munder><mi>x</mi><mo>⏟</mo></munder><mtext>n terms</mtext></munder>"))
    }

    @Test
    fun `scripts before and after the base all show`() {
        assertEquals("₆¹²C", line("<mmultiscripts><mi>C</mi><mprescripts/><mn>6</mn><mn>12</mn></mmultiscripts>"))
        assertEquals(MathScripts(MathText("R", italic = true), sub = MathText("j", italic = true)), content("<mmultiscripts><mi>R</mi><mi>j</mi><none/></mmultiscripts>"))
    }

    @Test
    fun `tables keep their alignment lines and spans`() {
        val table = assertIs<MathTable>(
            content("<mtable columnalign='right left' columnlines='none solid' frame='solid'><mtr><mtd><mi>a</mi></mtd><mtd columnalign='center'><mi>b</mi></mtd><mtd><mi>c</mi></mtd></mtr><mtr><mtd columnspan='2'><mi>d</mi></mtd></mtr></mtable>"),
        )
        assertEquals(listOf(Align.END, Align.CENTER, Align.START), table.rows[0].map { it.align })
        assertEquals(listOf(false, true), table.columnLines)
        assertTrue(table.frame)
        assertEquals(2, table.rows[1].single().columnSpan)
        assertEquals("x (1)", line("<mtable><mlabeledtr><mtd><mtext>(1)</mtext></mtd><mtd><mi>x</mi></mtd></mlabeledtr></mtable>"))
    }

    @Test
    fun `lined up formulas read on and lose the empty cells they are padded with`() {
        val lines = "<mtable><mtr><mtd><mi>a</mi></mtd><mtd><mo>=</mo><mi>b</mi></mtd><mtd/><mtd><mspace width='2em'/></mtd></mtr><mtr><mtd/><mtd><mo>=</mo><mi>c</mi></mtd><mtd/><mtd/></mtr></mtable>"
        assertEquals("a = b; = c", line(lines))
        assertEquals(listOf(2, 2), assertIs<MathTable>(content(lines)).rows.map { it.size })
    }

    @Test
    fun `boxes phantoms and padding are kept`() {
        assertEquals(MathEnclosed(x, listOf(Enclosure.UP_STRIKE)), content("<menclose notation='updiagonalstrike'><mi>x</mi></menclose>"))
        assertEquals(MathRoot(x), content("<menclose notation='radical'><mi>x</mi></menclose>"))
        assertEquals(listOf(MathPhantom(x), two), assertIs<MathRow>(content("<mphantom><mi>x</mi></mphantom><mn>2</mn>")).children)
        assertEquals(MathPadded(x, width = MathLength(em = 0.5f, ofWidth = 1f), height = MathLength()), content("<mpadded width='+0.5em' height='0'><mi>x</mi></mpadded>"))
        assertEquals(MathFraction(x, two, bar = 0f), content("<mfrac linethickness='0'><mi>x</mi><mn>2</mn></mfrac>"))
        assertEquals("x/2", line("<mfrac bevelled='true'><mi>x</mi><mn>2</mn></mfrac>"))
    }

    @Test
    fun `annotations are left out and unknown elements show what they hold`() {
        assertEquals("x", line("<semantics><mi>x</mi><annotation encoding='application/x-tex'>x^{2}</annotation></semantics>"))
        assertEquals("x2", line("<mstack><mi>x</mi><mnew><mn>2</mn></mnew></mstack>"))
        assertEquals("y", line("<maction selection='2'><mi>x</mi><mi>y</mi></maction>"))
        assertEquals("/2", line("<mfrac><mrow/><mn>2</mn></mfrac>"))
    }

    @Test
    fun `lines never break inside a growing fence nor turn a formula around`() {
        val fenced = "<mo>(</mo><mi>a</mi><mo>+</mo><mi>b</mi><mo>)</mo><mo>=</mo><mi>c</mi>"
        assertEquals(listOf("(a + b)", "=", "c"), covered(paragraph("Let <math>$fenced</math>.")))
        assertEquals(listOf("|a + b| = c"), covered(paragraph("Let <math><mo>|</mo><mi>a</mi><mo>+</mo><mi>b</mi><mo>|</mo><mo>=</mo><mi>c</mi></math>.")))
        assertEquals(listOf("a,", "b"), covered(paragraph("Let <math><mi>a</mi><mo>,</mo><mi>b</mi></math>.")))
        // Nothing but the formula's own ink is drawn at the ends of a line.
        val relation = assertIs<InlineFormula>(paragraph("a <math><mo>=</mo><mi>b</mi></math>").spans.first().style)
        assertEquals(MathOperator("="), relation.content)
        assertEquals(listOf("(a + b) = c"), covered(paragraph("אם <math>$fenced</math>.", lang = "he")))
    }

    @Test
    fun `a formula nested without end still converts`() {
        val deep = "<mrow>".repeat(2_000) + "<mi>x</mi>" + "</mrow>".repeat(2_000)
        assertEquals("x", line(deep))
    }

    @Test
    fun `formulas are found by search and survive storage`() {
        val book = epub3("ch.xhtml" to "<p>Let <math><mi>E</mi><mo>=</mo><mi>m</mi><msup><mi>c</mi><mn>2</mn></msup></math>.</p><math display='block'><mfrac><mi>a</mi><mi>b</mi></mfrac></math>").convert()
        assertEquals(book, BookCodec.decode(BookCodec.encode(book)))
        val matches = ReadingStream(book).let { BookSearch(it, Contents(it)) }
        for (query in listOf("mc2", "mc²", "a/b")) assertEquals(1, matches.find(query).matches.size, query)
    }
}
