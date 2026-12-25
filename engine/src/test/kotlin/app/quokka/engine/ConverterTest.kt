package app.quokka.engine

import app.quokka.engine.TestEpub.Companion.blocks
import app.quokka.engine.TestEpub.Companion.epub3
import app.quokka.engine.model.Align
import app.quokka.engine.model.Block
import app.quokka.engine.model.Code
import app.quokka.engine.model.Emphasis
import app.quokka.engine.model.ExternalTarget
import app.quokka.engine.model.Fallback
import app.quokka.engine.model.FallbackKind
import app.quokka.engine.model.Heading
import app.quokka.engine.model.Image
import app.quokka.engine.model.InlineImage
import app.quokka.engine.model.InternalTarget
import app.quokka.engine.model.Language
import app.quokka.engine.model.Link
import app.quokka.engine.model.NoteRef
import app.quokka.engine.model.Paragraph
import app.quokka.engine.model.Preformatted
import app.quokka.engine.model.RelativeSize
import app.quokka.engine.model.RelativeUnit
import app.quokka.engine.model.SceneBreak
import app.quokka.engine.model.SmallCaps
import app.quokka.engine.model.Reading
import app.quokka.engine.model.SpanStyle
import app.quokka.engine.model.Stream
import app.quokka.engine.model.Strong
import app.quokka.engine.model.StyledText
import app.quokka.engine.model.Subscript
import app.quokka.engine.model.Superscript
import app.quokka.engine.model.Table
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ConverterTest {
    private fun texts(blocks: List<Block>) = blocks.map { it.plainText() }

    /** The substrings of [text] covered by spans matching [predicate]. */
    private fun covered(text: StyledText, predicate: (SpanStyle) -> Boolean) =
        text.spans.filter { predicate(it.style) }.map { text.text.substring(it.start, it.end) }

    private fun Block.styled(): StyledText = when (this) {
        is Paragraph -> text
        is Heading -> text
        is Preformatted -> text
        else -> error("$this has no text")
    }

    @Test
    fun `whitespace collapses like HTML`() {
        val blocks = blocks("<p>  Hello\n   <em> big </em>  world  </p>")
        assertEquals(listOf("Hello big world"), texts(blocks))
        assertEquals(listOf("big"), covered(blocks[0].styled()) { it == Emphasis })
    }

    @Test
    fun `line breaks between Chinese or Japanese characters vanish`() {
        assertEquals("\u6025\u5165\u5230\u5206\u5BAE \u6A13", blocks("<p>\u6025\u5165\u5230\n\u5206\u5BAE \u6A13</p>").single().plainText())
        assertEquals("a b", blocks("<p>a\nb</p>").single().plainText())
    }

    @Test
    fun `positioning offsets are not subscripts`() {
        val text = blocks("""<p>x <span style="vertical-align: -0.5ex">y</span> <span style="vertical-align: sub">z</span></p>""").single().styled()
        assertEquals(listOf("z"), covered(text) { it == Subscript })
    }

    @Test
    fun `entities and non-breaking spaces survive`() {
        val blocks = blocks("<p>A&nbsp;B &mdash; C &amp; D</p>")
        assertEquals("A${Char(0xA0)}B — C & D", blocks.single().plainText())
    }

    @Test
    fun `semantic tags become styles`() {
        val text = blocks("<p><i>a</i> <b>b</b> <code>c</code> x<sup>2</sup></p>").single().styled()
        assertEquals(listOf("a"), covered(text) { it == Emphasis })
        assertEquals(listOf("b"), covered(text) { it == Strong })
        assertEquals(listOf("c"), covered(text) { it == Code })
        assertEquals(listOf("2"), covered(text) { it == Superscript })
    }

    @Test
    fun `publisher classes keep their meaning`() {
        val css = ".it { font-style: italic } .bd { font-weight: 700 } .sc { font-variant: small-caps } .c { text-align: center }"
        val blocks = blocks("""<p class="c"><span class="it">one</span> <span class="bd">two</span> <span class="sc">three</span></p>""", css)
        val paragraph = assertIs<Paragraph>(blocks.single())
        assertEquals(Align.CENTER, paragraph.align)
        assertEquals(listOf("one"), covered(paragraph.text) { it == Emphasis })
        assertEquals(listOf("two"), covered(paragraph.text) { it == Strong })
        assertEquals(listOf("three"), covered(paragraph.text) { it == SmallCaps })
    }

    @Test
    fun `alignment set on an inline element leaves its paragraph alone`() {
        // Project Gutenberg aligns a footnote's label to the right; the note itself starts at the left.
        val css = ".footnote .label { text-align: right } .centered { display: block; text-align: center }"
        val blocks = blocks(
            """<div class="footnote"><p><a class="label" href="#fn" id="fn">[3]</a> The note.</p></div>
               <p><span class="centered">A centered line</span></p>""",
            css,
        )
        assertEquals(listOf(Align.START, Align.CENTER), blocks.map { assertIs<Paragraph>(it).align })
    }

    @Test
    fun `roman text inside italics stays roman`() {
        val css = ".epigraph { font-style: italic } .epigraph em { font-style: normal }"
        val text = blocks("""<p class="epigraph">Read <em>Ulysses</em> twice</p>""", css).single().styled()
        assertEquals(listOf("Read", "twice"), covered(text) { it == Emphasis })
    }

    @Test
    fun `specificity and inline styles decide the cascade`() {
        val css = "p.x { font-style: italic } .x { font-style: normal } p { font-weight: bold }"
        val text = blocks("""<p class="x">a</p><p style="font-weight: normal">b</p>""", css)
        assertEquals(listOf("a"), covered(text[0].styled()) { it == Emphasis })
        assertEquals(emptyList(), covered(text[1].styled()) { it == Strong })
    }

    @Test
    fun `hidden content is dropped`() {
        val css = ".gone { display: none }"
        val blocks = blocks("""<p>a<span class="gone">secret</span></p><p hidden="">b</p><div class="gone"><p>c</p></div><p>d</p>""", css)
        assertEquals(listOf("a", "d"), texts(blocks))
    }

    @Test
    fun `publisher looks are ignored`() {
        val css = "p { font-family: Papyrus; color: red; margin: 3em; text-indent: 2em; line-height: 3 }"
        val paragraph = assertIs<Paragraph>(blocks("<p>Plain</p>", css).single())
        assertEquals(StyledText("Plain"), paragraph.text)
        assertEquals(Align.START, paragraph.align)
    }

    @Test
    fun `headings keep their level and drop implied bold`() {
        val blocks = blocks("<h1>Part <b>One</b></h1><h3>Chapter</h3><p>Text</p>")
        val h1 = assertIs<Heading>(blocks[0])
        assertEquals(1, h1.level)
        assertEquals(emptyList(), h1.text.spans)
        assertEquals(3, assertIs<Heading>(blocks[1]).level)
    }

    @Test
    fun `large paragraphs become headings but drop caps do not`() {
        val css = ".title { font-size: 2em } .drop { font-size: 3em }"
        val body = """<p class="title">The Beginning</p><p><span class="drop">I</span>t was a dark night.</p><p>More text here.</p>"""
        val blocks = blocks(body, css)
        assertEquals(1, assertIs<Heading>(blocks[0]).level)
        assertIs<Paragraph>(blocks[1])
    }

    @Test
    fun `display block spans split into lines`() {
        val css = ".line { display: block }"
        val blocks = blocks("""<div class="poem"><span class="line">Roses are red,</span><span class="line">violets are blue.</span></div>""", css)
        assertEquals(listOf("Roses are red,", "violets are blue."), texts(blocks))
    }

    @Test
    fun `line breaks are kept inside a paragraph`() {
        assertEquals("one\ntwo", blocks("<p>one <br/> two<br/></p>").single().plainText())
    }

    @Test
    fun `scene breaks from rules and ornaments`() {
        val blocks = blocks("<p>a</p><hr/><p>b</p><p class=\"orn\">* * *</p><p>c</p><p>⁂</p><p>d</p>")
        assertEquals(listOf(Paragraph::class, SceneBreak::class, Paragraph::class, SceneBreak::class, Paragraph::class, SceneBreak::class, Paragraph::class), blocks.map { it::class })
    }

    @Test
    fun `scene breaks never start, end or repeat`() {
        val blocks = blocks("<hr/><p>a</p><hr/><hr/><p>b</p><hr/>")
        assertEquals(listOf(Paragraph::class, SceneBreak::class, Paragraph::class), blocks.map { it::class })
    }

    @Test
    fun `section breaks next to headings say nothing`() {
        val blocks = blocks("<p>a</p><hr/><h2>Chapter 2</h2><p>b</p><hr/><p>c</p>")
        assertEquals(listOf(Paragraph::class, Heading::class, Paragraph::class, SceneBreak::class, Paragraph::class), blocks.map { it::class })
    }

    @Test
    fun `rare empty paragraphs are section breaks`() {
        val paragraphs = (1..12).joinToString("") { "<p>Paragraph $it.</p>" }
        val blocks = blocks("$paragraphs<p>&nbsp;</p>$paragraphs")
        assertEquals(1, blocks.count { it is SceneBreak })
    }

    @Test
    fun `frequent empty paragraphs are only spacing`() {
        val blocks = blocks((1..10).joinToString("") { "<p>Paragraph $it.</p><p>&nbsp;</p>" })
        assertEquals(0, blocks.count { it is SceneBreak })
        assertEquals(10, blocks.size)
    }

    @Test
    fun `lists carry nesting and markers`() {
        val blocks = blocks("<ol start=\"3\"><li>three</li><li>four<ul><li>inner</li></ul></li></ol><ol type=\"i\"><li>x</li><li value=\"9\">y</li></ol>")
        assertEquals(listOf("three", "four", "inner", "x", "y"), texts(blocks))
        assertEquals(listOf("3.", "4.", "•", "i.", "ix."), blocks.map { it.nesting.marker?.label() })
        assertEquals(listOf(1, 1, 2, 1, 1), blocks.map { it.nesting.listDepth })
    }

    @Test
    fun `list items with several paragraphs mark only the first`() {
        val blocks = blocks("<ul><li><p>first</p><p>second</p></li></ul>")
        assertEquals(listOf("•", null), blocks.map { it.nesting.marker?.label() })
    }

    @Test
    fun `blockquotes nest`() {
        val blocks = blocks("<blockquote><p>outer</p><blockquote><p>inner</p></blockquote></blockquote><p>after</p>")
        assertEquals(listOf(1, 2, 0), blocks.map { it.nesting.quoteDepth })
    }

    @Test
    fun `images alone are blocks, images in text are inline`() {
        val epub = epub3("ch.xhtml" to """<p><img src="img/a.png" alt="A map" width="300" height="200"/></p><p>An <img src="img/b.png" alt="star"/> icon</p>""")
            .file("OEBPS/img/a.png", byteArrayOf(1))
            .file("OEBPS/img/b.png", byteArrayOf(2))
        val blocks = epub.convert().chapters.single().blocks
        val image = assertIs<Image>(blocks[0])
        assertEquals(Image("OEBPS/img/a.png", "A map", 300, 200), image)
        val text = blocks[1].styled()
        assertEquals("An ${StyledText.OBJECT_REPLACEMENT} icon", text.text)
        assertEquals(listOf(InlineImage("OEBPS/img/b.png", "star")), text.spans.map { it.style })
    }

    @Test
    fun `a heading's illustration and its caption are set apart, and the contents name the heading alone`() {
        // As Project Gutenberg's Pride and Prejudice: the picture and its caption sit in the heading,
        // and the navigation labels were made from the heading's whole text.
        val epub = epub3(
            "ch.xhtml" to """
                <h2 id="two"><img alt="" src="head.png"/><span class="caption">I hope he will like it.</span><br/><br/>CHAPTER II.</h2>
                <p>Text.</p>
                <h2 id="three"><img alt="" src="head.png"/><br/><span class="caption">“On the Stairs.”</span><br/><br/>CHAPTER III.<br/><br/>The Visit</h2>
                <p>Text.</p>
                <h2 id="four"><img alt="" src="head.png"/><br/>The Ball<br/><br/>CHAPTER IV.</h2>
                <p>Text.</p>
                <h2 id="five"><img alt="" src="star.png"/> CHAPTER V.</h2>
                <p>Text.</p>""",
            css = "h2 { font-size: 1.5em; font-weight: bold; text-align: center }",
            nav = """<nav epub:type="toc"><ol>
                <li><a href="ch.xhtml#two">I hope he will like it. CHAPTER II.</a></li>
                <li><a href="ch.xhtml#three">“On the Stairs.” CHAPTER III. The Visit</a></li>
                <li><a href="ch.xhtml#four">Chapter Four: The Ball</a></li>
                <li><a href="ch.xhtml#five">CHAPTER V.</a></li>
            </ol></nav>""",
        ).file("OEBPS/head.png", byteArrayOf(1)).file("OEBPS/star.png", byteArrayOf(2))
        val book = epub.convert()
        val blocks = book.chapters.single().blocks
        val picture = Image("OEBPS/head.png")
        assertEquals(picture, blocks[0])
        assertEquals(Paragraph(StyledText("I hope he will like it."), Align.CENTER), blocks[1])
        assertEquals(Heading(2, StyledText("CHAPTER II.")), blocks[2])
        assertEquals(listOf(picture, Paragraph(StyledText("“On the Stairs.”"), Align.CENTER)), blocks.subList(4, 6))
        // Words apart from the picture stay one heading, blank line and all.
        assertEquals(Heading(2, StyledText("CHAPTER III.\n\nThe Visit")), blocks[6])
        assertEquals(listOf(picture, Paragraph(StyledText("The Ball"), Align.CENTER), Heading(2, StyledText("CHAPTER IV."))), blocks.subList(8, 11))
        // A picture on the heading's own line is part of it.
        assertEquals("${StyledText.OBJECT_REPLACEMENT} CHAPTER V.", assertIs<Heading>(blocks[12]).text.text)
        // A label that only repeats the whole heading loses the caption; one the book wrote itself stays.
        assertEquals(listOf("CHAPTER II.", "CHAPTER III. The Visit", "Chapter Four: The Ball", "CHAPTER V."), book.toc.map { it.title })
        assertEquals(listOf(0, 4, 8, 12), book.toc.map { it.target?.start })
    }

    @Test
    fun `pictures sized relative to the text carry their size`() {
        // As Calculus Made Easy, which draws its formulas as SVG pictures sized in ex.
        val css = "img { width: 100%; height: auto } .display { width: 6em; height: 1em } td img { height: 1em }"
        val epub = epub3(
            "ch.xhtml" to """
                <p>Then <img src="f.svg" alt="integral" style="vertical-align: -0.691ex; width: 1.505ex; height: 2.514ex;"/> is a sum.</p>
                <p><img src="f.svg" alt="y equals x squared" class="display" style="vertical-align: -0.5ex"/></p>
                <p>A tall <img src="f.svg" alt="fraction" style="height: 4ex"/> one.</p>
                <p>A wide <img src="f.svg" alt="sum" style="width: 2em; height: 3ex"/> one.</p>
                <p>In pixels <img src="f.svg" alt="ratio" style="width: 20px; height: 10px; vertical-align: -2px"/> and by the sheet <img src="f.svg" alt="plain"/>.</p>
                <p><svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink" style="width: 3ex; height: 2ex; vertical-align: -1ex"><image xlink:href="f.svg"/></svg></p>
                <table><tr><td>Area</td><td><img src="f.svg" alt="pi r squared"/></td></tr><tr><td>Side</td><td>a</td></tr></table>""",
            css = css,
        ).file("OEBPS/f.svg", "<svg/>")
        val blocks = epub.convert().chapters.single().blocks
        fun inline(block: Block) = block.styled().spans.mapNotNull { (it.style as? InlineImage)?.size }

        assertEquals(listOf(RelativeSize(1.505f, 2.514f, -0.691f, RelativeUnit.EX)), inline(blocks[0]))
        // Em from the stylesheet and ex from the style attribute: an ex is half an em.
        assertEquals(RelativeSize(6f, 1f, -0.25f, RelativeUnit.EM), assertIs<Image>(blocks[1]).size)
        // A missing side follows the picture's proportions.
        assertEquals(listOf(RelativeSize(null, 4f, 0f, RelativeUnit.EX)), inline(blocks[2]))
        assertEquals(listOf(RelativeSize(2f, 1.5f, 0f, RelativeUnit.EM)), inline(blocks[3]))
        // Pixels, percentages and auto say nothing about the text.
        assertEquals(listOf(null, null), blocks[4].styled().spans.filter { it.style is InlineImage }.map { (it.style as InlineImage).size })
        assertEquals(RelativeSize(3f, 2f, -1f, RelativeUnit.EX), assertIs<Image>(blocks[5]).size)
        val cell = assertIs<Table>(blocks[6]).rows[0].cells[1].text
        assertEquals(listOf(RelativeSize(null, 1f, 0f, RelativeUnit.EM)), cell.spans.mapNotNull { (it.style as? InlineImage)?.size })
    }

    @Test
    fun `missing images are dropped`() {
        assertEquals(listOf("text"), texts(blocks("<p><img src=\"nope.png\"/></p><p>text</p>")))
    }

    @Test
    fun `svg wrapped cover images are images`() {
        val epub = epub3(
            "cover.xhtml" to """<svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink" viewBox="0 0 600 800"><image width="600" height="800" xlink:href="cover.jpg"/></svg>""",
        ).file("OEBPS/cover.jpg", byteArrayOf(1))
        assertEquals(listOf(Image("OEBPS/cover.jpg", "", 600, 800)), epub.convert().chapters.single().blocks)
    }

    @Test
    fun `data tables become tables, layout tables become text`() {
        val data = blocks("<table><tr><th>Name</th><th>Age</th></tr><tr><td>Ann</td><td colspan=\"2\">30</td></tr></table>")
        val table = assertIs<Table>(data.single())
        assertEquals(listOf(listOf("Name", "Age"), listOf("Ann", "30")), table.rows.map { row -> row.cells.map { it.text.text } })
        assertTrue(table.rows[0].cells.all { it.header })
        assertEquals(2, table.rows[1].cells[1].colSpan)

        val layout = blocks("<table><tr><td><p>Just</p><p>text</p></td></tr></table>")
        assertEquals(listOf("Just", "text"), texts(layout))
    }

    @Test
    fun `preformatted text keeps its spacing`() {
        val block = assertIs<Preformatted>(blocks("<pre>  a\n    b</pre>").single())
        assertEquals("a\n    b", block.text.text.trimStart())
    }

    @Test
    fun `aside footnotes leave the stream and note references point at them`() {
        val book = epub3(
            "ch.xhtml" to """<p>Text<a epub:type="noteref" href="#n1">1</a>.</p><aside epub:type="footnote" id="n1"><p>The note.</p></aside><p>More.</p>""",
        ).convert()
        val chapter = book.chapters.single()
        assertEquals(listOf("Text1.", "More."), texts(chapter.blocks))
        assertEquals(listOf("The note."), texts(chapter.notes))
        val ref = chapter.blocks[0].styled().spans.single { it.style is NoteRef }
        assertEquals("1", chapter.blocks[0].plainText().substring(ref.start, ref.end))
        val target = (ref.style as NoteRef).target
        assertEquals(Stream.NOTES, target.stream)
        assertEquals("The note.", chapter.notes[target.start].plainText())
    }

    @Test
    fun `superscript number links to another file are note references`() {
        val book = epub3(
            "ch.xhtml" to """<p>Claim<sup><a href="notes.xhtml#n7">7</a></sup> and <a href="ch.xhtml#x">see here</a>.</p><p id="x">Target</p>""",
            "notes.xhtml" to """<p>Intro</p><p id="n7">7. The source.</p>""",
        ).convert()
        val spans = book.chapters[0].blocks[0].styled().spans
        val note = spans.single { it.style is NoteRef }.style as NoteRef
        assertEquals(1, note.target.chapter)
        assertEquals("7. The source.", book.chapters[1].blocks[note.target.start].plainText())
        val link = spans.single { it.style is Link }.style as Link
        val target = assertIs<InternalTarget>(link.target).range
        assertEquals("Target", book.chapters[0].blocks[target.start].plainText())
    }

    @Test
    fun `external links stay, unknown schemes and dead links are dropped`() {
        val text = blocks("""<p><a href="https://example.com">web</a> <a href="javascript:x()">js</a> <a href="missing.xhtml">dead</a></p>""").single().styled()
        assertEquals(listOf(Link(ExternalTarget("https://example.com"))), text.spans.map { it.style })
    }

    @Test
    fun `page numbers from print are removed`() {
        val blocks = blocks("""<p>end of a page<span epub:type="pagebreak" id="p12" title="12">12</span> and more</p>""")
        assertEquals("end of a page and more", blocks.single().plainText())
    }

    @Test
    fun `foreign language runs are marked`() {
        val paragraph = assertIs<Paragraph>(blocks("""<p>He said <i xml:lang="fr">je ne sais quoi</i>.</p><p lang="de">Guten Tag</p>""")[0])
        assertEquals(listOf("je ne sais quoi"), covered(paragraph.text) { it is Language })
        assertNull(paragraph.lang)
        assertEquals("de", assertIs<Paragraph>(blocks("""<p lang="de">Guten Tag</p>""").single()).lang)
    }

    @Test
    fun `sloppy markup converts like clean markup`() {
        val blocks = blocks("<p>one<p>two<br>still two<div>three</div>four")
        assertEquals(listOf("one", "two\nstill two", "three", "four"), texts(blocks))
    }

    @Test
    fun `math is inline text or a fallback block`() {
        val blocks = blocks("""<p>Let <math alttext="x^2"><mi>x</mi></math> be.</p><math display="block" alttext="E=mc^2"><mi>E</mi></math>""")
        assertEquals("Let x^2 be.", blocks[0].plainText())
        val fallback = assertIs<Fallback>(blocks[1])
        assertEquals(FallbackKind.MATH, fallback.kind)
        assertEquals("E=mc^2", fallback.description)
    }

    @Test
    fun `margin line numbers are dropped`() {
        val css = ".ln { float: right } .tag { position: absolute }"
        val blocks = blocks("""<div>a handful of dust.<span class="ln">30</span></div><div>So intelligent<span class="tag">xii</span></div><div>Kept<span class="ln">note</span></div>""", css)
        assertEquals(listOf("a handful of dust.", "So intelligent", "Keptnote"), texts(blocks))
    }

    @Test
    fun `floated drop caps are kept`() {
        val css = ".letra { float: left } .ln { float: left }"
        val blocks = blocks(
            """<p><span class="letra">I</span>T is a truth.</p><p>“<span class="letra">I</span> said so.”</p><p><span class="ln">5</span>A numbered line</p>""",
            css,
        )
        assertEquals(listOf("IT is a truth.", "“I said so.”", "A numbered line"), texts(blocks))
    }

    @Test
    fun `drop cap pictures read as their letter`() {
        val epub = epub3("ch.xhtml" to """<p><img src="t.png" alt="T"/>he night was dark.</p>""").file("OEBPS/t.png", byteArrayOf(1))
        assertEquals("The night was dark.", epub.convert().chapters.single().blocks.single().plainText())
    }

    @Test
    fun `quotes from q elements`() {
        assertEquals("“hi”", blocks("<p><q>hi</q></p>").single().plainText())
    }

    /** Each reading in the only block of [html], as the characters it covers and what it says. */
    private fun readings(html: String): Pair<String, List<Pair<String, String>>> {
        val text = blocks(html).single().styled()
        return text.text to text.spans.mapNotNull { span -> (span.style as? Reading)?.let { text.text.substring(span.start, span.end) to it.text } }
    }

    @Test
    fun `readings stay beside their characters and out of the text`() {
        assertEquals(
            "吾輩は猫である" to listOf("吾輩" to "わがはい", "猫" to "ねこ"),
            readings("<p><ruby>吾輩<rp>(</rp><rt>わがはい</rt><rp>)</rp></ruby>は<ruby><rb>猫</rb><rt>ねこ</rt></ruby>である</p>"),
        )
    }

    @Test
    fun `readings pair with their characters however the book marks them`() {
        val each = "東京へ" to listOf("東" to "とう", "京" to "きょう")
        assertEquals(each, readings("<p><ruby>東<rt>とう</rt>京<rt>きょう</rt></ruby>へ</p>"))
        assertEquals(each, readings("<p><ruby><rb>東</rb><rb>京</rb><rt>とう</rt><rt>きょう</rt></ruby>へ</p>"))
        assertEquals(each, readings("<p><ruby><rbc><rb>東</rb><rb>京</rb></rbc><rtc><rt>とう</rt><rt>きょう</rt></rtc></ruby>へ</p>"))
        assertEquals(each, readings("<p><ruby>\n  <rb>東</rb>\n  <rb>京</rb>\n  <rt>とう</rt>\n  <rt>きょう</rt>\n</ruby>へ</p>"))
    }

    @Test
    fun `a second set of readings joins the first`() {
        val both = "東南" to listOf("東南" to "とうなん southeast")
        assertEquals(both, readings("<p><ruby><rb>東</rb><rb>南</rb><rt>とう</rt><rt>なん</rt><rtc>southeast</rtc></ruby></p>"))
        assertEquals(both, readings("<p><ruby><ruby>東<rt>とう</rt>南<rt>なん</rt></ruby><rt>southeast</rt></ruby></p>"))
    }

    @Test
    fun `readings survive styles, headings and tables`() {
        assertEquals("very 漢字" to listOf("漢字" to "かんじ"), readings("<h2>very <ruby><em>漢</em>字<rt>かんじ</rt></ruby></h2>"))
        val table = assertIs<Table>(blocks("<table><tr><td>a</td><td><ruby>字<rt>じ</rt></ruby></td></tr></table>").single())
        assertEquals(listOf(Reading("じ")), table.rows[0].cells[1].text.spans.map { it.style })
    }

    @Test
    fun `readings without characters are words, empty and hidden ones are nothing`() {
        assertEquals("a b" to emptyList(), readings("<p>a <ruby><rt>b</rt></ruby></p>"))
        assertEquals("字" to emptyList(), readings("<p><ruby>字<rt> </rt></ruby></p>"))
        assertEquals("字" to emptyList(), readings("""<p><ruby>字<rt style="display:none">じ</rt></ruby></p>"""))
    }
}
