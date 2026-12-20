package app.quokka.dictionary

import kotlin.math.exp
import kotlin.math.tanh

/**
 * A bidirectional GRU read at the selected word. Each half walks from the edge
 * of the window towards the selection. Token rows contain the three projected
 * inputs. Diagonal recurrent weights keep a step linear in the hidden width.
 * The compiler uses this same step and retains its gates for backpropagation.
 */
internal object SequenceEncoder {
    const val SIZE = Format.WIDTH / 2
    const val ROW = 3 * SIZE
    const val SCALE = 32

    fun step(
        input: FloatArray,
        recurrent: FloatArray,
        state: FloatArray,
        offset: Int,
        gates: FloatArray? = null,
    ) {
        for (i in 0 until SIZE) {
            val h = state[offset + i]
            val z = sigmoid(input[i] + recurrent[i] * h)
            val r = sigmoid(input[SIZE + i] + recurrent[SIZE + i] * h)
            val candidate = tanh(input[2 * SIZE + i] + recurrent[2 * SIZE + i] * r * h)
            state[offset + i] = z * h + (1f - z) * candidate
            if (gates != null) {
                gates[i] = z
                gates[SIZE + i] = r
                gates[2 * SIZE + i] = candidate
                gates[ROW + i] = h
            }
        }
    }

    private fun sigmoid(x: Float) = 1f / (1f + exp(-x))
}
