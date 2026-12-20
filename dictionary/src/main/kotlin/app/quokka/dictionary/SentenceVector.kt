package app.quokka.dictionary

import kotlin.math.sqrt

/** The selected word never votes for its own meaning. Use the same distance
 * weights and normalization for the labelled contexts and the reader. */
internal object SentenceVector {
    const val WIDTH = 100
    const val PACKED = WIDTH / 2
    const val SCALE = 192

    fun normalize(vector: FloatArray): Boolean {
        var sum = 0f
        for (x in vector) sum += x * x
        if (sum == 0f) return false
        val scale = 1f / sqrt(sum)
        for (i in vector.indices) vector[i] *= scale
        return true
    }

    fun encode(
        left: List<String>,
        right: List<String>,
        excluded: Collection<String>,
        read: (String, FloatArray) -> Boolean,
    ): FloatArray? {
        val sentence = FloatArray(WIDTH)
        val token = FloatArray(WIDTH)
        fun collect(words: List<String>) {
            for ((distance, word) in words.withIndex()) {
                if (word.length < 3 || word in WordContext.common || word in excluded) continue
                if (!read(word, token)) continue
                val weight = 1f / sqrt(1f + distance * 0.5f)
                for (i in sentence.indices) sentence[i] += weight * token[i]
            }
        }
        collect(left)
        collect(right)
        return sentence.takeIf(::normalize)
    }

    /** Two signed four-bit components per byte. Their common scale cancels on normalization. */
    inline fun unpack(token: FloatArray, byteAt: (Int) -> Byte) {
        for (i in 0 until PACKED) {
            val pair = byteAt(i).toInt()
            token[2 * i] = (pair shr 4).toFloat()
            token[2 * i + 1] = (pair shl 28 shr 28).toFloat()
        }
    }
}
