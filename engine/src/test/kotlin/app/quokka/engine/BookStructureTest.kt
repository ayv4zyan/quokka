package app.quokka.engine

import app.quokka.engine.TestEpub.Companion.CONTAINER
import app.quokka.engine.TestEpub.Companion.epub3
import app.quokka.engine.TestEpub.Companion.xhtml
import app.quokka.engine.convert.EpubConverter
import app.quokka.engine.epub.EpubException
import app.quokka.engine.model.Author
import app.quokka.engine.model.BlockRange
import app.quokka.engine.model.Image
import app.quokka.engine.model.Series
import app.quokka.engine.model.TextDirection
import app.quokka.engine.model.TocEntry
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull

class BookStructureTest {
    @Test
    fun `EPUB 3 metadata`() {
        val book = epub3(
            "ch.xhtml" to "<p>Hi</p>",
            metadata = """
                <dc:title id="t1">The Book</dc:title>
                <meta refines="#t1" property="title-type">main</meta>
                <dc:title id="t2">A Subtitle</dc:title>
                <dc:creator id="a1">Ann Author</dc:creator>
                <meta refines="#a1" property="role" scheme="marc:relators">aut</meta>
                <meta refines="#a1" property="file-as">Author, Ann</meta>
                <dc:creator id="i1">Ian Illustrator</dc:creator>
                <meta refines="#i1" property="role" scheme="marc:relators">ill</meta>
                <dc:language>en-GB</dc:language>
                <dc:publisher>Pub</dc:publisher>
                <dc:description>&lt;p&gt;A &lt;b&gt;great&lt;/b&gt; book.&lt;/p&gt;</dc:description>
                <meta property="belongs-to-collection" id="s1">The Saga</meta>
                <meta refines="#s1" property="collection-type">series</meta>
                <meta refines="#s1" property="group-position">2</meta>
            """,
            extraManifest = """<item id="cov" href="images/cover.jpg" media-type="image/jpeg" properties="cover-image"/>""",
            spineAttributes = """page-progression-direction="ltr"""",
        ).file("OEBPS/images/cover.jpg", byteArrayOf(1)).convert()

        val metadata = book.metadata
        assertEquals("The Book", metadata.title)
        assertEquals(listOf(Author("Ann Author", "Author, Ann")), metadata.authors)
        assertEquals("en-GB", metadata.language)
        assertEquals("urn:uuid:test", metadata.identifier)
        assertEquals("Pub", metadata.publisher)
        assertEquals("A great book.", metadata.description)
        assertEquals(Series("The Saga", "2"), metadata.series)
        assertEquals("OEBPS/images/cover.jpg", metadata.coverImage)
        assertEquals(TextDirection.LTR, metadata.direction)
    }

    private fun epub2(opfMetadata: String, extraFiles: TestEpub.() -> Unit = {}): TestEpub {
        val epub = TestEpub()
            .file("META-INF/container.xml", CONTAINER)
            .file(
                "OEBPS/content.opf",
                """<?xml version="1.0"?>
<opf:package xmlns:opf="http://www.idpf.org/2007/opf" xmlns:dc="http://purl.org/dc/elements/1.1/" version="2.0" unique-identifier="id">
  <opf:metadata>
    $opfMetadata
  </opf:metadata>
  <opf:manifest>
    <opf:item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/>
    <opf:item id="one" href="Text/one.html" media-type="application/xhtml+xml"/>
    <opf:item id="two" href="Text/two.html" media-type="application/xhtml+xml"/>
    <opf:item id="coverimg" href="Images/Cover.JPG" media-type="image/jpeg"/>
  </opf:manifest>
  <opf:spine toc="ncx">
    <opf:itemref idref="one"/>
    <opf:itemref idref="two"/>
  </opf:spine>
</opf:package>""",
            )
            .file(
                "OEBPS/toc.ncx",
                """<?xml version="1.0"?>
<ncx xmlns="http://www.daisy.org/z3986/2005/ncx/" version="2005-1"><navMap>
  <navPoint id="p1"><navLabel><text>Chapter One</text></navLabel><content src="Text/one.html"/>
    <navPoint id="p1a"><navLabel><text>A Section</text></navLabel><content src="Text/one.html#sec"/></navPoint>
  </navPoint>
  <navPoint id="p2"><navLabel><text>Chapter Two</text></navLabel><content src="Text/two.html"/></navPoint>
</navMap></ncx>""",
            )
            .file("OEBPS/Text/one.html", xhtml("<h1>One</h1><p>First.</p><h2 id=\"sec\">Section</h2><p>Second.</p>"))
            .file("OEBPS/Text/two.html", xhtml("<h1>Two</h1><p>Third.</p>"))
            .file("OEBPS/Images/Cover.JPG", byteArrayOf(1))
        epub.extraFiles()
        return epub
    }

    @Test
    fun `EPUB 2 with prefixed package, NCX and calibre metadata`() {
        val book = epub2(
            """<dc:title>Old Book</dc:title><dc:creator opf:role="aut" opf:file-as="Writer, Will">Will Writer</dc:creator>
               <dc:identifier id="id">isbn</dc:identifier><meta name="cover" content="coverimg"/>
               <meta name="calibre:series" content="Classics"/><meta name="calibre:series_index" content="3.0"/>""",
        ).convert()
        assertEquals("Old Book", book.metadata.title)
        assertEquals(listOf(Author("Will Writer", "Writer, Will")), book.metadata.authors)
        assertEquals("OEBPS/Images/Cover.JPG", book.metadata.coverImage)
        assertEquals(Series("Classics", "3"), book.metadata.series)
        assertEquals(listOf("Chapter One", "Chapter Two"), book.toc.map { it.title })
        assertEquals(BlockRange(0, 2, 3), book.toc[0].children.single().target)
        assertEquals(BlockRange(1, 0, 1), book.toc[1].target)
        assertEquals(listOf("Chapter One", "Chapter Two"), book.chapters.map { it.title })
    }

    @Test
    fun `table of contents falls back to headings`() {
        val book = epub2("<dc:title>T</dc:title>") { file("OEBPS/toc.ncx", "<ncx><navMap/></ncx>") }.convert()
        assertEquals(listOf("One", "Two"), book.toc.map { it.title })
    }

    /** The table of contents as indented titles. */
    private fun outline(entries: List<TocEntry>, depth: Int = 0): List<String> =
        entries.flatMap { listOf("  ".repeat(depth) + it.title) + outline(it.children, depth + 1) }

    private fun flatNav(vararg links: Pair<String, String>) =
        links.joinToString("", "<nav epub:type=\"toc\"><ol>", "</ol></nav>") { (href, title) -> "<li><a href=\"$href\">$title</a></li>" }

    @Test
    fun `a flat table of contents whose chapters restart goes under the entries that open each run`() {
        // As Project Gutenberg's War and Peace: books and chapters are siblings, and both are h2.
        val book = epub3(
            "title.xhtml" to "<h1>WAR AND PEACE</h1><p>By Leo Tolstoy</p>",
            "b1.xhtml" to """<h2 id="b">BOOK ONE: 1805</h2><h2 id="c">CHAPTER I</h2><p>Well, Prince.</p>""",
            "b1c2.xhtml" to "<h2>CHAPTER II</h2><p>Anna Pávlovna.</p>",
            "b2.xhtml" to """<h2 id="b">BOOK TWO: 1805</h2><h2 id="c">CHAPTER I</h2><p>In October.</p>""",
            "b2c2.xhtml" to "<h2>CHAPTER II</h2><p>The regiment.</p>",
            "epilogue.xhtml" to """<h2 id="b">SECOND EPILOGUE</h2><h2 id="c">CHAPTER I</h2><p>History.</p>""",
            "license.xhtml" to "<h2>THE FULL PROJECT GUTENBERG LICENSE</h2><p>Terms.</p>",
            nav = flatNav(
                "title.xhtml" to "WAR AND PEACE",
                "b1.xhtml#b" to "BOOK ONE: 1805", "b1.xhtml#c" to "CHAPTER I", "b1c2.xhtml" to "CHAPTER II",
                "b2.xhtml#b" to "BOOK TWO: 1805", "b2.xhtml#c" to "CHAPTER I", "b2c2.xhtml" to "CHAPTER II",
                "epilogue.xhtml#b" to "SECOND EPILOGUE", "epilogue.xhtml#c" to "CHAPTER I",
                "license.xhtml" to "THE FULL PROJECT GUTENBERG LICENSE",
            ),
        ).convert()
        assertEquals(
            listOf(
                "WAR AND PEACE",
                "BOOK ONE: 1805", "  CHAPTER I", "  CHAPTER II",
                "BOOK TWO: 1805", "  CHAPTER I", "  CHAPTER II",
                "SECOND EPILOGUE", "  CHAPTER I",
                "THE FULL PROJECT GUTENBERG LICENSE",
            ),
            outline(book.toc),
        )
        assertEquals(BlockRange(3, 1, 2), book.toc[2].children[0].target)
    }

    @Test
    fun `a flat table of contents stays flat unless its chapters restart under entries that only open them`() {
        // As Pride and Prejudice: the chapters never restart.
        val novel = epub3(
            "title.xhtml" to "<h1>PRIDE. and PREJUDICE</h1>",
            "c1.xhtml" to "<h2>CHAPTER I.</h2><p>It is a truth.</p>",
            "c2.xhtml" to "<h2>CHAPTER II.</h2><p>Mr. Bennet.</p>",
            nav = flatNav("title.xhtml" to "PRIDE. and PREJUDICE", "c1.xhtml" to "CHAPTER I.", "c2.xhtml" to "CHAPTER II."),
        ).convert()
        assertEquals(listOf("PRIDE. and PREJUDICE", "CHAPTER I.", "CHAPTER II."), outline(novel.toc))

        // The chapters restart, but the notes list them again after an introduction that is
        // text of its own, not the opening of a part.
        val notes = epub3(
            "intro.xhtml" to "<h2>Introduction</h2><p>Why this book.</p>",
            "c1.xhtml" to "<h2>Chapter 1</h2><p>One.</p>",
            "c2.xhtml" to "<h2>Chapter 2</h2><p>Two.</p>",
            "notes.xhtml" to """<h2>Notes</h2><h3 id="n1">Chapter 1</h3><p>A note.</p><h3 id="n2">Chapter 2</h3><p>A note.</p>""",
            nav = flatNav(
                "intro.xhtml" to "Introduction", "c1.xhtml" to "Chapter 1", "c2.xhtml" to "Chapter 2",
                "notes.xhtml" to "Notes", "notes.xhtml#n1" to "Chapter 1", "notes.xhtml#n2" to "Chapter 2",
            ),
        ).convert()
        assertEquals(listOf("Introduction", "Chapter 1", "Chapter 2", "Notes", "Chapter 1", "Chapter 2"), outline(notes.toc))
    }

    @Test
    fun `a nested table of contents is left as it is`() {
        val book = epub3(
            "p1.xhtml" to """<h1>Part One</h1><h2 id="c">Chapter 1</h2><p>a</p>""",
            "p1c2.xhtml" to "<h2>Chapter 2</h2><p>b</p>",
            "p2.xhtml" to """<h1>Part Two</h1><h2 id="c">Chapter 1</h2><p>c</p>""",
            nav = """<nav epub:type="toc"><ol>
                <li><a href="p1.xhtml">Part One</a><ol><li><a href="p1.xhtml#c">Chapter 1</a></li><li><a href="p1c2.xhtml">Chapter 2</a></li></ol></li>
                <li><a href="p2.xhtml">Part Two</a><ol><li><a href="p2.xhtml#c">Chapter 1</a></li></ol></li>
            </ol></nav>""",
        ).convert()
        assertEquals(listOf("Part One", "  Chapter 1", "  Chapter 2", "Part Two", "  Chapter 1"), outline(book.toc))
    }

    @Test
    fun `missing container falls back to any package document`() {
        val book = epub2("<dc:title>Found</dc:title>") { file("META-INF/container.xml", "<container/>") }.convert()
        assertEquals("Found", book.metadata.title)
    }

    @Test
    fun `paths with wrong case and percent-encoding still resolve`() {
        val epub = epub3("ch.xhtml" to """<p><img src="IMG/Pic%20One.PNG"/></p>""")
            .file("OEBPS/img/pic one.png", byteArrayOf(1))
        assertEquals(listOf(Image("OEBPS/img/pic one.png")), epub.convert().chapters.single().blocks)
    }

    @Test
    fun `image documents in the spine become image chapters`() {
        val book = epub3(
            "ch.xhtml" to "<p>Text</p>",
            extraManifest = """<item id="plate" href="plate.png" media-type="image/png"/>""",
            spineItems = """<itemref idref="plate"/><itemref idref="c0"/>""",
        ).file("OEBPS/plate.png", byteArrayOf(1)).convert()
        assertEquals(listOf(Image("OEBPS/plate.png")), book.chapters[0].blocks)
        assertEquals("Text", book.chapters[1].blocks.single().plainText())
    }

    @Test
    fun `empty documents are dropped and links to them land on the next chapter`() {
        val book = epub3(
            "a.xhtml" to """<p><a href="blank.xhtml">go</a></p>""",
            "blank.xhtml" to "<div> </div>",
            "b.xhtml" to "<p>Next</p>",
        ).convert()
        assertEquals(2, book.chapters.size)
        assertEquals(listOf("a", "b"), book.toc.map { it.title })
        assertEquals(1, book.toc[1].target?.chapter)
    }

    @Test
    fun `non-linear documents are marked`() {
        val book = epub3(
            "a.xhtml" to "<p>A</p>",
            "notes.xhtml" to "<p>B</p>",
            spineItems = """<itemref idref="c0"/><itemref idref="c1" linear="no"/>""",
        ).convert()
        assertEquals(listOf(true, false), book.chapters.map { it.linear })
    }

    @Test
    fun `untitled books take the first chapter title`() {
        val book = epub3("a.xhtml" to "<h1>Real Title</h1><p>x</p>", metadata = "<dc:language>en</dc:language>", nav = "<nav epub:type=\"toc\"><ol></ol></nav>").convert()
        assertEquals("Real Title", book.metadata.title)
    }

    @Test
    fun `word counts drive reading time`() {
        val book = epub3("a.xhtml" to "<p>one two three</p><p>four</p>").convert()
        assertEquals(4, book.chapters.single().wordCount)
    }

    @Test
    fun `fixed-layout books are refused`() {
        assertFailsWith<EpubException.FixedLayout> {
            epub3("a.xhtml" to "<p>x</p>", metadata = """<dc:title>T</dc:title><meta property="rendition:layout">pre-paginated</meta>""").convert()
        }
    }

    @Test
    fun `DRM books are refused`() {
        val encryption = """<encryption xmlns="urn:oasis:names:tc:opendocument:xmlns:container" xmlns:enc="http://www.w3.org/2001/04/xmlenc#">
            <enc:EncryptedData><enc:EncryptionMethod Algorithm="http://www.w3.org/2001/04/xmlenc#aes128-cbc"/>
            <enc:CipherData><enc:CipherReference URI="OEBPS/a.xhtml"/></enc:CipherData></enc:EncryptedData></encryption>"""
        val error = assertFailsWith<EpubException.DrmProtected> {
            epub3("a.xhtml" to "<p>x</p>").file("META-INF/encryption.xml", encryption).file("META-INF/rights.xml", "<rights/>").convert()
        }
        assertEquals("Adobe ADEPT", error.scheme)
    }

    @Test
    fun `font obfuscation is not DRM`() {
        val encryption = """<encryption xmlns="urn:oasis:names:tc:opendocument:xmlns:container" xmlns:enc="http://www.w3.org/2001/04/xmlenc#">
            <enc:EncryptedData><enc:EncryptionMethod Algorithm="http://www.idpf.org/2008/embedding"/>
            <enc:CipherData><enc:CipherReference URI="OEBPS/font.otf"/></enc:CipherData></enc:EncryptedData></encryption>"""
        val book = epub3("a.xhtml" to "<p>x</p>").file("META-INF/encryption.xml", encryption).convert()
        assertEquals("x", book.chapters.single().blocks.single().plainText())
    }

    @Test
    fun `files that are not EPUBs are refused`() {
        val file = Files.createTempFile("quokka", ".epub").toFile().apply { writeText("hello"); deleteOnExit() }
        assertFailsWith<EpubException.NotAnEpub> { EpubConverter.convert(file) }
        assertFailsWith<EpubException.NotAnEpub> { TestEpub().file("readme.txt", "hi").convert() }
    }

    @Test
    fun `books with nothing to read are refused`() {
        assertFailsWith<EpubException.Empty> { epub3("a.xhtml" to "<div></div>").convert() }
    }

    @Test
    fun `books without metadata still open`() {
        val book = epub3("a.xhtml" to "<p>x</p>", metadata = "").convert()
        assertNull(book.metadata.language)
        assertEquals("a", book.metadata.title)
    }
}
