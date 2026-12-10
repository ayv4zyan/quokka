package app.quokka.engine

import app.quokka.engine.convert.EpubConverter
import app.quokka.engine.model.Block
import app.quokka.engine.model.Book
import java.io.File
import java.nio.file.Files
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Builds EPUB files for tests, file by file. */
class TestEpub {
    private val files = LinkedHashMap<String, ByteArray>()
    var includeMimetype = true

    fun file(path: String, content: String) = apply { files[path] = content.toByteArray() }

    fun file(path: String, content: ByteArray) = apply { files[path] = content }

    fun build(): File {
        val file = Files.createTempFile("quokka-test", ".epub").toFile()
        file.deleteOnExit()
        ZipOutputStream(file.outputStream()).use { zip ->
            if (includeMimetype) {
                val bytes = "application/epub+zip".toByteArray()
                val entry = ZipEntry("mimetype").apply {
                    method = ZipEntry.STORED
                    size = bytes.size.toLong()
                    crc = CRC32().apply { update(bytes) }.value
                }
                zip.putNextEntry(entry)
                zip.write(bytes)
                zip.closeEntry()
            }
            for ((path, bytes) in files) {
                zip.putNextEntry(ZipEntry(path))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return file
    }

    fun convert(): Book = EpubConverter.convert(build())

    companion object {
        const val CONTAINER = """<?xml version="1.0"?>
<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
  <rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles>
</container>"""

        fun xhtml(body: String, head: String = "", lang: String? = null) = """<?xml version="1.0" encoding="utf-8"?>
<!DOCTYPE html>
<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"${lang?.let { " xml:lang=\"$it\" lang=\"$it\"" } ?: ""}>
<head><title>Test</title>$head</head>
<body>$body</body>
</html>"""

        /**
         * An EPUB 3 book with one document per entry of [chapters] (file name to body markup),
         * a shared stylesheet and a navigation document listing every chapter.
         */
        fun epub3(
            vararg chapters: Pair<String, String>,
            css: String = "",
            metadata: String = "<dc:title>Test Book</dc:title><dc:language>en</dc:language>",
            extraManifest: String = "",
            spineAttributes: String = "",
            /** Replaces the generated spine items. */
            spineItems: String? = null,
            nav: String? = null,
        ): TestEpub {
            val epub = TestEpub().file("META-INF/container.xml", CONTAINER)
            val head = """<link rel="stylesheet" type="text/css" href="style.css"/>"""
            chapters.forEach { (name, body) -> epub.file("OEBPS/$name", xhtml(body, head)) }
            epub.file("OEBPS/style.css", css)
            val navBody = nav ?: chapters.joinToString("", "<nav epub:type=\"toc\"><ol>", "</ol></nav>") { (name, _) ->
                "<li><a href=\"$name\">${name.substringBefore('.')}</a></li>"
            }
            epub.file("OEBPS/nav.xhtml", xhtml(navBody))
            val manifest = chapters.withIndex().joinToString("\n") { (i, chapter) ->
                """<item id="c$i" href="${chapter.first}" media-type="application/xhtml+xml"/>"""
            }
            val spine = spineItems ?: chapters.indices.joinToString("\n") { """<itemref idref="c$it"/>""" }
            epub.file(
                "OEBPS/content.opf",
                """<?xml version="1.0" encoding="utf-8"?>
<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="uid">
  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
    <dc:identifier id="uid">urn:uuid:test</dc:identifier>
    $metadata
  </metadata>
  <manifest>
    <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
    <item id="css" href="style.css" media-type="text/css"/>
    $manifest
    $extraManifest
  </manifest>
  <spine $spineAttributes>
    $spine
  </spine>
</package>""",
            )
            return epub
        }

        /** Converts a single chapter with the given body and CSS and returns its reading stream. */
        fun blocks(body: String, css: String = ""): List<Block> = epub3("ch.xhtml" to body, css = css).convert().chapters.single().blocks
    }
}
