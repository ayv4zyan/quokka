package app.quokka.dictionary

import java.nio.ByteBuffer
import kotlin.math.sqrt
import kotlin.math.tanh

/** Additional evidence when several headwords can produce the same printed word. */
internal fun formFeature(word: String) = "form:${keyOf(word)}".hashCode()

/** The compiler and reader must describe a selection in exactly the same way. */
internal class Features(word: String, val left: List<String>, val right: List<String>, tag: (String) -> Int) {
    val grammar: IntArray
    val usage: IntArray
    val local: IntArray
    val masked: IntArray
    val semantic: IntArray

    init {
        val before = left.firstOrNull().orEmpty()
        val after = right.firstOrNull().orEmpty()
        val prior = left.getOrNull(1).orEmpty()
        val following = right.getOrNull(1).orEmpty()
        val leftTag = tag(before)
        val rightTag = tag(after)
        val priorTag = tag(prior)
        val followingTag = tag(following)
        // The low byte describes grammar. The full tag also distinguishes semantic classes.
        val leftPart = leftTag and 255
        val rightPart = rightTag and 255
        val patterns = listOf(
            "p<$leftPart", "p>$rightPart", "p<$leftPart|$rightPart",
            "p<${priorTag and 255} $leftPart", "p>$rightPart ${followingTag and 255}",
            "p<$before|$rightPart", "p>$leftPart|$after",
            "p<${priorTag and 255} $leftPart|$rightPart", "p>$leftPart|$rightPart ${followingTag and 255}",
            "p:${priorTag and 255}|$before", "p:$after|${followingTag and 255}",
        )
        val neighbours = listOf(
            "<$before", ">$after", "<2$prior", ">2$following",
            "$before|$after", "$prior $before|", "|$after $following",
        )
        val cues = neighbours + listOf(
            "=$word", "<s${before.takeLast(3)}", ">s${after.takeLast(3)}",
            "<e${before.takeLast(2)}", ">e${after.takeLast(2)}",
            "<3${left.getOrNull(2).orEmpty()}", ">3${right.getOrNull(2).orEmpty()}",
        )
        grammar = (patterns + cues + listOf(
            "s1${word.takeLast(1)}", "s2${word.takeLast(2)}", "s3${word.takeLast(3)}",
            "s4${word.takeLast(4)}", "$before=${word.takeLast(2)}", "${word.takeLast(2)}=$after",
        )).map { it.hashCode() }.toIntArray()
        val categories = listOf(
            "c<$leftTag", "c>$rightTag", "c<<$priorTag", "c>>$followingTag", "c<$before|$rightTag", "c>$leftTag|$after",
        )
        local = (cues + (left + right).filter { it.length >= 3 }.distinct())
            .map { it.hashCode() }.toIntArray()
        // No selected word, suffix or gold grammatical tag in the masked window.
        masked = (neighbours.take(4) + listOf(
            "<3${left.getOrNull(2).orEmpty()}", ">3${right.getOrNull(2).orEmpty()}",
            "l$leftTag", "r$rightTag", "ll$priorTag", "rr$followingTag",
        ) + (left + right).filter { it.length >= 3 && it !in WordContext.common }.distinct().map { "*$it" })
            .map { it.hashCode() }.toIntArray()
        semantic = masked + intArrayOf("=$word".hashCode(), ":${word.takeLast(3)}".hashCode(), "$before|$after".hashCode())
        val combinations = listOf("v>$following|$leftPart", "v:$before|${followingTag and 255}", "v:${priorTag and 255}|$after")
        usage = local + (patterns + categories + combinations).map { it.hashCode() }.toIntArray()
    }
}

/** Each class has a bias and a sorted sparse vector of quantized feature weights. */
internal class ContextModel(private val buffer: ByteBuffer) {
    fun tag(word: String): Int {
        if (word.isEmpty()) return 0
        val start = Format.HEADER_SIZE
        val at = find(start + 4, buffer.getInt(start), 6, word.hashCode())
        return if (at < 0) 0 else buffer.getShort(at + 4).toInt() and 0xFFFF
    }

    fun contains(offset: Int, key: Int): Boolean =
        find(offset + 2, buffer.getShort(offset).toInt() and 0xFFFF, 4, key) >= 0

    fun grammar(part: PartOfSpeech, features: Features) =
        score(buffer.getInt(Format.GRAMMAR + 4 * part.code), features.grammar)

    fun score(offset: Int, features: IntArray): Double {
        if (offset == 0) return 0.0
        var sum = buffer.getShort(offset).toInt()
        val count = buffer.getInt(offset + 2)
        for (feature in features) {
            val at = find(offset + 6, count, 5, feature)
            if (at >= 0) sum += buffer.get(at + 4)
        }
        return sum.toDouble() / Format.SCALE
    }

    fun weight(offset: Int, feature: Int): Double {
        if (offset == 0) return 0.0
        val row = find(offset + 6, buffer.getInt(offset + 2), 5, feature)
        return if (row < 0) 0.0 else buffer.get(row + 4).toDouble() / Format.SCALE
    }

    private fun vector(offset: Int) = offset + 6 + buffer.getInt(offset + 2) * 5

    private fun flags(offset: Int) = if (offset == 0) 0 else buffer.get(vector(offset)).toInt() and 255

    fun hasVector(offset: Int) = flags(offset) and 1 != 0

    fun observations(offset: Int) = flags(offset) ushr 1

    fun bias(offset: Int) = if (offset == 0) 0.0 else buffer.getShort(offset).toDouble() / Format.SCALE

    /** Pool the vectors on either side of the selection, using the training normalization. */
    fun encode(tokens: IntArray, table: Int): FloatArray? {
        val start = buffer.getInt(table)
        val hidden = FloatArray(Format.WIDTH)
        var size = 0
        for (token in tokens) {
            val row = find(start + 4, buffer.getInt(start), 4 + Format.WIDTH, token)
            if (row < 0) continue
            size++
            for (i in hidden.indices) hidden[i] += buffer.get(row + 4 + i).toFloat()
        }
        if (size == 0) return null
        val scale = 1f / (Format.VECTOR_SCALE * sqrt(size.toFloat()))
        for (i in hidden.indices) hidden[i] = tanh(hidden[i] * scale)
        return hidden
    }

    fun predict(offset: Int, hidden: FloatArray): Double? {
        if (!hasVector(offset)) return null
        return dot(vector(offset), hidden)
    }

    private fun flagsAt(clues: Int) = clues + 2 + (buffer.getShort(clues).toInt() and 0xFFFF) * 4

    fun semantic(clues: Int, hidden: FloatArray): Double? {
        val row = flagsAt(clues)
        return if (buffer.get(row).toInt() and 1 != 0) dot(row, hidden) else null
    }

    fun definition(clues: Int, state: FloatArray): Double? {
        val row = flagsAt(clues)
        val flags = buffer.get(row).toInt()
        if (flags and 2 == 0) return null
        return dot(row + (flags and 1) * Format.WIDTH, state)
    }

    fun readWord(word: String, token: FloatArray): Boolean {
        val table = buffer.getInt(Format.SENTENCE)
        val count = buffer.getInt(table)
        val stride = 4 + SentenceVector.PACKED
        var row = find(table + 4, count, stride, word.hashCode())
        if (row < 0) {
            for (base in WordContext.forms(word).drop(1)) {
                row = find(table + 4, count, stride, base.hashCode())
                if (row >= 0) break
            }
        }
        if (row < 0) return false
        SentenceVector.unpack(token) { buffer.get(row + 4 + it) }
        return true
    }

    fun similarity(clues: Int, sentence: FloatArray): Double? {
        val row = flagsAt(clues)
        val flags = buffer.get(row).toInt()
        if (flags and 4 == 0) return null
        val at = row + 1 + (flags and 3).countOneBits() * Format.WIDTH
        var sum = 0f
        for (i in sentence.indices) sum += sentence[i] * buffer.get(at + i)
        return sum.toDouble() / SentenceVector.SCALE
    }

    /** Both sides of Features are nearest first. Run towards the selection,
     * omitting unknown tokens exactly as in training. No mutable lookup state is shared. */
    fun sequence(left: List<String>, right: List<String>): FloatArray? {
        val start = buffer.getInt(Format.SEQUENCE)
        val recurrent = FloatArray(SequenceEncoder.ROW) { buffer.get(start + it).toFloat() / SequenceEncoder.SCALE }
        val table = start + SequenceEncoder.ROW
        val count = buffer.getInt(table)
        val input = FloatArray(SequenceEncoder.ROW)
        val state = FloatArray(Format.WIDTH)
        var found = false
        fun encode(words: List<String>, offset: Int) {
            for (i in words.indices.reversed()) {
                val row = find(table + 4, count, 4 + SequenceEncoder.ROW, words[i].hashCode())
                if (row < 0) continue
                found = true
                for (k in input.indices) input[k] = buffer.get(row + 4 + k).toFloat() / SequenceEncoder.SCALE
                SequenceEncoder.step(input, recurrent, state, offset)
            }
        }
        encode(left, 0)
        encode(right, SequenceEncoder.SIZE)
        return if (found) state else null
    }

    private fun dot(row: Int, hidden: FloatArray): Double {
        var dot = 0f
        for (i in hidden.indices) dot += hidden[i] * buffer.get(row + 1 + i)
        return dot.toDouble() / Format.VECTOR_SCALE
    }

    /** All tables start each record with a signed, sorted hash. */
    private fun find(offset: Int, count: Int, stride: Int, key: Int): Int {
        var low = 0
        var high = count
        while (low < high) {
            val mid = (low + high) ushr 1
            val at = offset + stride * mid
            val value = buffer.getInt(at)
            when {
                value < key -> low = mid + 1
                value > key -> high = mid
                else -> return at
            }
        }
        return -1
    }
}
