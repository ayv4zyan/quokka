package app.quokka.dictionary.compiler

import app.quokka.dictionary.Format
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.math.tanh
import kotlin.random.Random

/** Shared training code for the masked and semantic encoders. Each has its own vocabulary and weights. */
internal class Encoder(counts: Map<Int, Int>, minimum: Int, private val random: Random) {
    private val vocabulary = counts.filterValues { it >= minimum }.keys.withIndex().associate { it.value to it.index }
    private val inputs = Array(vocabulary.size) { Vector(random) }
    private var active = IntArray(0)
    private var size = 0
    private var scale = 0f
    val hidden = FloatArray(Format.WIDTH)
    val gradient = FloatArray(Format.WIDTH)

    /** Drop infrequent features and replace hashes with dense indices before training. */
    fun index(tokens: IntArray): IntArray {
        var n = 0
        for (key in tokens) vocabulary[key]?.let { tokens[n++] = it }
        if (n > active.size) active = IntArray(n)
        return tokens.copyOf(n)
    }

    fun forward(context: IntArray) {
        hidden.fill(0f)
        gradient.fill(0f)
        size = 0
        for (token in context) {
            if (random.nextInt(5) == 0) continue
            active[size++] = token
            val row = inputs[token].values
            for (i in hidden.indices) hidden[i] += row[i]
        }
        scale = 1f / sqrt(size.coerceAtLeast(1).toFloat())
        for (i in hidden.indices) hidden[i] = tanh(hidden[i] * scale)
    }

    fun backward(rate: Float) {
        for (i in hidden.indices) gradient[i] *= scale * (1f - hidden[i] * hidden[i])
        for (i in 0 until size) inputs[active[i]].update(gradient, rate)
    }

    fun quantize() = vocabulary.mapValues { inputs[it.value].quantize() }
}

/** Per-coordinate AdaGrad keeps frequent context tokens from dominating the updates. */
internal class Vector(random: Random) {
    val values = FloatArray(Format.WIDTH) { (random.nextFloat() - 0.5f) * 0.2f }
    private val squares = FloatArray(Format.WIDTH) { 0.01f }

    fun update(gradient: FloatArray, rate: Float, factor: Float = 1f) {
        for (i in values.indices) {
            val delta = factor * gradient[i]
            squares[i] += delta * delta
            values[i] += rate * delta / sqrt(squares[i])
        }
    }

    fun quantize(strength: Float = 1f) = values.quantize(strength)
}

internal fun FloatArray.quantize(strength: Float = 1f) = ByteArray(size) {
    (this[it] * strength * Format.VECTOR_SCALE).roundToInt().coerceIn(-127, 127).toByte()
}
