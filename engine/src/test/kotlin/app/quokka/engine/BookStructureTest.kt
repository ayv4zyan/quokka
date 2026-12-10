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
