package app.quokka.engine

import app.quokka.engine.convert.EpubConverter
import app.quokka.engine.epub.EpubArchive
import app.quokka.engine.epub.EpubException
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class ImportSafetyTest {
    @Test
    fun oversizedDocumentIsRejectedBeforeParsing() {
        val epub = TestEpub.epub3("chapter.xhtml" to "Text").file("OEBPS/chapter.xhtml", ByteArray(8 * 1024 * 1024 + 1))
        assertFailsWith<EpubException.NotAnEpub> { epub.convert() }
    }

    @Test
    fun tooManyEntriesAreRejectedEvenIfUnused() {
        val epub = TestEpub.epub3("chapter.xhtml" to "Text")
        repeat(16_384) { epub.file("unused/$it", "") }
        assertFailsWith<EpubException.NotAnEpub> { epub.convert() }
    }

    @Test
    fun aSmallIndexCannotHideUnboundedPathNames() {
        val epub = TestEpub.epub3("chapter.xhtml" to "Text")
        val name = "x".repeat(50_000)
        repeat(41) { epub.file("$it/$name", "") }
        assertFailsWith<EpubException.NotAnEpub> { epub.convert() }
    }

    @Test
    fun aFalseSizeCannotBypassTheLimitOrSilentlyTruncateContent() {
        val file = TestEpub().file("chapter", "Quite a bit longer than four bytes").build()
        val bytes = file.readBytes()
        val directory = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val header = (bytes.size - 4 downTo 0).first { directory.getInt(it) == 0x02014b50 }
        for (size in listOf(4, 100, Int.MAX_VALUE)) {
            directory.putInt(header + 24, size)
            file.writeBytes(bytes)
            EpubArchive(file).use { archive ->
                assertFailsWith<EpubException.NotAnEpub> { archive.read("chapter") }
            }
        }
    }

    @Test
    fun aDamagedStylesheetOrContentsLeavesTheWordsReadable() {
        val epub = TestEpub.epub3("one.xhtml" to "<h1>One</h1><p>First words</p>", "two.xhtml" to "<h1>Two</h1><p>More words</p>", css = "p { font-style: italic }")
        for (path in listOf("OEBPS/style.css", "OEBPS/nav.xhtml", "META-INF/container.xml")) {
            val book = EpubConverter.convert(damaged(epub, path))
            assertEquals(listOf("One", "First words", "Two", "More words"), book.chapters.flatMap { it.blocks }.map { it.plainText() }, path)
            assertEquals(2, book.toc.size, path)
        }
    }

    @Test
    fun aDamagedChapterIsNeverSilentlyLeftOut() {
        val epub = TestEpub.epub3("one.xhtml" to "<p>First words</p>", "two.xhtml" to "<p>More words</p>")
        assertFailsWith<EpubException.NotAnEpub> { EpubConverter.convert(damaged(epub, "OEBPS/two.xhtml")) }
    }

    @Test
    fun damagedFilesCountAgainstTheReadBudget() {
        val file = damaged(TestEpub().file("one", "abc").file("two", "def"), "one", atStart = false)
        EpubArchive(file, remaining = 4).use { archive ->
            assertNull(archive.readOptional("one"))
            assertFailsWith<EpubException.NotAnEpub> { archive.read("two") }
        }
    }

    /** [epub] with the entry at [path] damaged: unreadable from its first byte, or only longer than it says it is. */
    private fun damaged(epub: TestEpub, path: String, atStart: Boolean = true): File {
        val file = epub.build()
        val bytes = file.readBytes()
        val view = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val header = (0..bytes.size - 46).first {
            view.getInt(it) == 0x02014b50 && String(bytes, it + 46, view.getShort(it + 28).toInt()) == path
        }
        if (atStart) {
            val local = view.getInt(header + 42)
            // 0xFF opens a deflate block of a type that doesn't exist.
            bytes[local + 30 + view.getShort(local + 26) + view.getShort(local + 28)] = -1
        } else {
            view.putInt(header + 24, 2)
        }
        file.writeBytes(bytes)
        return file
    }

    @Test
    fun conversionCountsRepeatedReadsButRevisitingPicturesDoesNotUseUpABook() {
        val file = TestEpub().file("one", "abc").file("two", "def").build()
        EpubArchive(file, remaining = 6).use { archive ->
            repeat(2) { assertEquals("abc", archive.read("one")!!.decodeToString()) }
            assertFailsWith<EpubException.NotAnEpub> { archive.read("two") }
        }
        EpubArchive(file).use { archive ->
            repeat(10) { assertEquals("abc", archive.read("one")!!.decodeToString()) }
        }
    }

    @Test
    fun malformedBooksEitherConvertOrRaiseAnEpubException() {
        val random = Random(378)
        val file = TestEpub.epub3("chapter.xhtml" to "<p>Text</p>").build()
        val original = file.readBytes()
        repeat(100) {
            val bytes = original.copyOf()
            repeat(random.nextInt(1, 6)) { bytes[random.nextInt(bytes.size)] = random.nextInt().toByte() }
            file.writeBytes(bytes)
            try {
                EpubConverter.convert(file)
            } catch (_: EpubException) {
                // Damaged inputs are expected. Any other exception fails this test.
            }
        }
    }

    @Test
    fun deeplyNestedNavigationCannotCrashConversion() {
        val nav = "<nav>" + "<ol><li><span>Nested</span>".repeat(12_000) + "</li></ol>".repeat(12_000) + "</nav>"
        try {
            TestEpub.epub3("chapter.xhtml" to "<p>Text</p>", nav = nav).convert()
        } catch (_: EpubException.NotAnEpub) {
            // A parser may also safely truncate the nesting.
        }
    }
}
