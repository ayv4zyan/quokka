package app.quokka.dictionary

import app.quokka.dictionary.compiler.packWord
import java.nio.ByteBuffer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SentenceVectorTest {
    @Test
    fun `signed nibbles round trip including opposite signs and saturation`() {
        val token = FloatArray(SentenceVector.WIDTH) { (it % 17 - 8) / 24f }
        val bytes = packWord(token)
        val decoded = FloatArray(token.size)
        SentenceVector.unpack(decoded, bytes::get)
        for (i in decoded.indices) assertEquals((i % 17 - 8).coerceIn(-7, 7).toFloat(), decoded[i])
    }

    @Test
    fun `skip unknown and target words and weight by distance on both sides`() {
        val left = listOf("savings", "bank")
        val right = listOf("unknown", "the", "river")
        fun read(term: String, vector: FloatArray): Boolean {
            if (term == "unknown") return false
            vector.fill(0f)
            vector[if (term == "savings") 0 else 1] = 1f
            return true
        }
        val vector = assertNotNull(SentenceVector.encode(left, right, listOf("bank"), ::read))
        assertEquals(0.8164966f, vector[0], 0.00001f)
        assertEquals(0.5773503f, vector[1], 0.00001f)
        assertNull(SentenceVector.encode(listOf("unknown"), listOf("the", "bank"), listOf("bank"), ::read))
    }

    @Test
    fun `sentence vector follows every combination of optional sense vectors`() {
        val data = ByteBuffer.allocate(3 + 2 * Format.WIDTH + SentenceVector.WIDTH)
        val model = ContextModel(data.asReadOnlyBuffer())
        val vector = FloatArray(SentenceVector.WIDTH)
        vector[0] = 1f
        for (flags in 0..7) {
            data.put(2, flags.toByte())
            val start = 3 + (flags and 3).countOneBits() * Format.WIDTH
            data.put(start, (-SentenceVector.SCALE / 2).toByte())
            assertEquals(if (flags and 4 == 0) null else -0.5, model.similarity(0, vector))
            data.put(start, 0)
        }
    }

    @Test
    fun `sentence evidence can recover noun meanings without displacing their common alternatives`() {
        val dictionary = TestDictionary.dictionary
        fun checkReading(text: String, expected: String, changed: Boolean) {
            val word = text.substringAfter('[').substringBefore(']')
            val start = text.indexOf('[')
            val passage = text.replace("[", "").replace("]", "")
            val context = WordContext.around(passage, start, start + word.length)
            val plain = assertNotNull(dictionary.lookup(word))
            val previous = dictionary.rank(plain, context, Ranking.HYBRID).entries.first().senses.first()
            val entry = assertNotNull(dictionary.lookup(word, context)).entries.first()
            val first = entry.senses.first()
            assertTrue(expected in first.definition, "$text gave ${first.definition}")
            if (changed) assertFalse(expected in previous.definition) else assertEquals(previous, first)
            assertEquals(first, entry.compactSenses().first())
            assertEquals(plain, dictionary.lookup(word))
        }
        checkReading("Bright sunlight made the [pupil] shrink.", "iris", true)
        checkReading("The [pupil] raised her hand to answer the teacher.", "learner", false)
        checkReading("The farmer herded the sheep back into the [pen].", "livestock", true)
        checkReading("She signed her name with a [pen].", "writing", false)
        checkReading("The waiter brought the dinner [bill] to our table.", "money owed", true)
        checkReading("Congress passed the [bill] unanimously.", "statute", false)
    }
}
