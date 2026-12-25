package app.quokka

import android.graphics.Bitmap
import android.graphics.Color
import androidx.core.graphics.createBitmap
import java.io.ByteArrayOutputStream
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Corpus books that `scripts/e2e.sh` puts in the emulator's Downloads, by file name and title. */
object Books {
    const val FRANKENSTEIN = "pg84.epub3.epub"
    const val FRANKENSTEIN_TITLE = "Frankenstein"

    /** War and Peace, whose chapters restart in each of its fifteen books. */
    const val WAR_AND_PEACE = "pg2600.epub3.epub"
    const val WAR_AND_PEACE_TITLE = "War and Peace"

    /** An IDPF sample with pictures, a table and footnotes. */
    const val GEORGIA = "georgia-cfi.epub"
    const val GEORGIA_TITLE = "Georgia"

    /** A French guide to wines, with no definitions to look up. */
    const val FRENCH = "GhV-oeb-page.epub"
    const val FRENCH_TITLE = "Guide Hachette"

    /** Project Gutenberg's Calculus Made Easy, whose footnotes wait at the end of each chapter. */
    const val CALCULUS = "pg33283.epub3.epub"
    const val CALCULUS_TITLE = "Calculus Made Easy"

    /** An IDPF sample whose notes are a document of their own. */
    const val INTERNAL_LINKS = "internallinks.epub"
    const val INTERNAL_LINKS_TITLE = "IDに漢字"

    /** The EPUB 3.0 specification, whose terms are defined in a document outside its reading order. */
    const val SPEC = "epub30-spec.epub"
    const val SPEC_TITLE = "EPUB 3.0 Specification"

    /** Pride and Prejudice with Hugh Thomson's illustrations, and decorated initials set in the text. */
    const val PRIDE = "pg1342.epub3.epub"
    const val PRIDE_TITLE = "Pride and Prejudice"

    /** Not a book at all: bytes that only claim to be an EPUB. */
    const val DAMAGED = "damaged.epub"

    /** An IDPF sample made of fixed pages, like a picture book. */
    const val FIXED_LAYOUT = "svg-in-spine.epub"

    /** The Waste Land, locked the way Adobe's DRM locks a book: `scripts/test-books.py` makes it. */
    const val LOCKED = "locked.epub"

    /** A page with a picture printed in black on nothing, made by `scripts/test-books.py`. */
    const val SEE_THROUGH = "see-through.epub"
    const val SEE_THROUGH_TITLE = "A Picture to See Through"

    /** A short poem with a cover picture, quick to read to its end. */
    const val WASTELAND = "wasteland.epub"
    const val WASTELAND_TITLE = "The Waste Land"

    /** A textbook without a cover picture. */
    const val LINEAR_ALGEBRA = "linear-algebra.epub"
    const val LINEAR_ALGEBRA_TITLE = "A First Course in Linear Algebra"

    /** Sōseki's novel The Three-Cornered World, whose characters carry their readings. */
    const val KUSAMAKURA = "kusamakura-japanese-vertical-writing.epub"
    const val KUSAMAKURA_TITLE = "草枕"

    /** A unique short book for tests that need their own copy. */
    fun epub(
        title: String,
        withCover: Boolean,
        contents: String? = null,
        body: String = "<p>The reader returned to the book right where they had left it.</p>",
    ): ByteArray {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            fun write(path: String, contents: String) {
                zip.putNextEntry(ZipEntry(path))
                zip.write(contents.toByteArray())
                zip.closeEntry()
            }
            write("META-INF/container.xml", """
                <container xmlns="urn:oasis:names:tc:opendocument:xmlns:container" version="1.0">
                  <rootfiles><rootfile full-path="book.opf" media-type="application/oebps-package+xml"/></rootfiles>
                </container>
            """.trimIndent())
            val cover = if (withCover) """<item id="cover" href="cover.png" media-type="image/png" properties="cover-image"/>""" else ""
            val nav = if (contents == null) "" else {
                write("nav.xhtml", """
                    <html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops">
                    <body><nav epub:type="toc"><ol>$contents</ol></nav></body></html>
                """.trimIndent())
                """<item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>"""
            }
            write("book.opf", """
                <package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="uid">
                  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                    <dc:identifier id="uid">urn:uuid:${UUID.randomUUID()}</dc:identifier>
                    <dc:title>$title</dc:title><dc:language>en</dc:language>
                  </metadata>
                  <manifest><item id="chapter" href="chapter.xhtml" media-type="application/xhtml+xml"/>$cover$nav</manifest>
                  <spine><itemref idref="chapter"/></spine>
                </package>
            """.trimIndent())
            write("chapter.xhtml", """
                <html xmlns="http://www.w3.org/1999/xhtml">
                  <head><title>$title</title></head>
                  <body>$body</body>
                </html>
            """.trimIndent())
            if (withCover) {
                val bitmap = createBitmap(240, 360)
                bitmap.setPixel(120, 180, Color.BLACK)
                zip.putNextEntry(ZipEntry("cover.png"))
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, zip)
                zip.closeEntry()
                bitmap.recycle()
            }
        }
        return bytes.toByteArray()
    }
}
