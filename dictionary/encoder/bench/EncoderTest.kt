package app.quokka.dictionary

import java.nio.channels.FileChannel
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EncoderTest {
    private val pieces = WordPieces(
        (List(100) { "unused$it" } + listOf("[UNK]", "[CLS]", "[SEP]", "bank", "cafe", "##s", ",", "a")).joinToString("\n"),
    )

    @Test
    fun unicodeAndSubwordsPreserveTheSelectedOccurrence() {
        val text = "BANK, cafés bank"
        val last = assertNotNull(pieces.window(WordContext.around(text, 12, 16), "bank"))
        assertContentEquals(longArrayOf(101, 103, 106, 104, 105, 103, 102), last.ids)
        assertEquals(5 until 6, last.start until last.end)
        val middle = assertNotNull(pieces.window(WordContext.around(text, 6, 11), "cafés"))
        assertEquals(3 until 5, middle.start until middle.end)
    }

    @Test
    fun longWindowsKeepTheEntireTargetAndBothSpecialTokens() {
        val side = "a ".repeat(100)
        val text = side + "cafés " + side
        val window = assertNotNull(pieces.window(WordContext.around(text, side.length, side.length + 5), "cafés"))
        assertEquals(48, window.ids.size)
        assertEquals(101L, window.ids.first())
        assertEquals(102L, window.ids.last())
        assertContentEquals(longArrayOf(104, 105), window.ids.sliceArray(window.start until window.end))
        assertNull(pieces.window(WordContext.around("bank", 0, 4), "bank"))
    }

    @Test
    fun bundledEncoderKeepsAllChoicesAndRanksRepeatedSelectionsIndependently() {
        val root = Path.of(System.getProperty("encoderBundle"))
        ContextualEncoder(1) { name ->
            FileChannel.open(root.resolve(name)).use { it.map(FileChannel.MapMode.READ_ONLY, 0, it.size()) }
        }.use { encoder ->
            val dictionary = encoder.dictionary
            val text = "She deposited money at the bank by the river bank."
            val plain = assertNotNull(dictionary.lookup("bank"))
            assertEquals(plain, dictionary.lookup("bank", WordContext.around("bank", 0, 4)))
            for ((start, meaning) in listOf(text.indexOf("bank") to "financial institution", text.lastIndexOf("bank") to "sloping land")) {
                val result = assertNotNull(dictionary.lookup("bank", WordContext.around(text, start, start + 4)))
                assertEquals(plain.entries.flatMap { it.senses }.toSet(), result.entries.flatMap { it.senses }.toSet())
                val first = result.entries.first().compactSenses().first()
                assertTrue(meaning in first.definition, first.definition)
            }
        }
    }
}
