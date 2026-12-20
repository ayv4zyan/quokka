package app.quokka.dictionary

import app.quokka.dictionary.SequenceEncoder.ROW
import app.quokka.dictionary.SequenceEncoder.SIZE
import app.quokka.dictionary.compiler.backwardStep
import java.nio.ByteBuffer
import kotlin.math.tanh
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SequenceEncoderTest {
    @Test
    fun `the three gate gradients and the previous state agree with finite differences`() {
        val input = FloatArray(ROW) { 0.3f }
        val recurrent = FloatArray(ROW) { -0.65f }
        val state = FloatArray(Format.WIDTH) { 0.4f }
        val gates = FloatArray(ROW + SIZE)
        SequenceEncoder.step(input, recurrent, state.copyOf(), SIZE, gates)
        val inputDelta = FloatArray(ROW)
        val recurrentDelta = FloatArray(ROW)
        val gradient = FloatArray(Format.WIDTH)
        gradient[SIZE] = 1f
        backwardStep(gates, recurrent, inputDelta, recurrentDelta, gradient, SIZE)

        fun output(): Float = state.copyOf().also { SequenceEncoder.step(input, recurrent, it, SIZE) }[SIZE]

        fun derivative(values: FloatArray, index: Int): Float {
            val initial = values[index]
            val step = 0.001f
            values[index] = initial + step
            val plus = output()
            values[index] = initial - step
            val minus = output()
            values[index] = initial
            return (plus - minus) / (2f * step)
        }
        for (i in listOf(0, SIZE, 2 * SIZE)) {
            assertEquals(derivative(input, i), inputDelta[i], 0.0001f)
            assertEquals(derivative(recurrent, i), recurrentDelta[i], 0.0001f)
        }
        assertEquals(derivative(state, SIZE), gradient[SIZE], 0.0001f)
        assertEquals(0f, gradient[0])
    }

    @Test
    fun `both directions end at the selection and skip unknown words`() {
        val data = ByteBuffer.allocate(Format.HEADER_SIZE + ROW + 4 + 2 * (4 + ROW))
        data.putInt(Format.SEQUENCE, Format.HEADER_SIZE)
        data.position(Format.HEADER_SIZE + ROW)
        data.putInt(2)
        for (word in listOf("a", "b")) {
            data.putInt(word.hashCode())
            val bytes = ByteArray(ROW)
            bytes[2 * SIZE] = (if (word == "a") SequenceEncoder.SCALE else -SequenceEncoder.SCALE).toByte()
            data.put(bytes)
        }
        val model = ContextModel(data.asReadOnlyBuffer())
        assertNull(model.sequence(listOf("unknown"), emptyList()))
        val state = assertNotNull(model.sequence(listOf("a", "unknown", "b"), listOf("b", "a")))
        // Zero update logits halve the contribution with every subsequent step.
        assertEquals(0.25f * tanh(1f), state[0], 0.00001f)
        assertEquals(-state[0], state[SIZE])
    }

    @Test
    fun `concept and definition vectors are independently optional`() {
        val data = ByteBuffer.allocate(3 + 2 * Format.WIDTH)
        val state = FloatArray(Format.WIDTH) { if (it == 0) 1f else 0f }
        val model = ContextModel(data)
        data.put(3, Format.VECTOR_SCALE.toByte())
        data.put(3 + Format.WIDTH, (-Format.VECTOR_SCALE).toByte())
        for (flags in 0..3) {
            data.put(2, flags.toByte())
            assertEquals(if (flags and 1 == 0) null else 1.0, model.semantic(0, state))
            assertEquals(listOf(null, null, 1.0, -1.0)[flags], model.definition(0, state))
        }
    }

    @Test
    fun `ordered context distinguishes a telephone call from giving someone a name`() {
        val dictionary = TestDictionary.dictionary
        val text = "He called me last night."
        val context = WordContext.around(text, 3, 9)
        val plain = checkNotNull(dictionary.lookup("called"))
        val previous = dictionary.rank(plain, context, Ranking.CALIBRATED).entries.first()
        val result = checkNotNull(dictionary.lookup("called", context)).entries.first()
        assertFalse("telephone" in previous.senses.first().definition)
        assertTrue("telephone" in result.senses.first().definition)
        assertEquals(result.senses.first(), result.compactSenses().first())
        val named = WordContext.around("He called her Rose.", 3, 9)
        assertTrue("name" in checkNotNull(dictionary.lookup("called", named)).entries.first().senses.first().definition)
        assertEquals(plain, dictionary.lookup("called"))
    }
}
