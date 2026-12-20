package app.quokka.dictionary

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.LongBuffer
import kotlin.math.ln
import kotlin.math.sqrt

/** The gloss tower runs only during compilation. One target-token pass
 * scores all headwords, parts of speech, and senses in a common space. */
class ContextualEncoder(threads: Int = 2, open: (String) -> ByteBuffer) : AutoCloseable {
    private val lexicon = open("lexicon.bin").slice().order(ByteOrder.BIG_ENDIAN)
    private val senses = open("senses.bin").slice()
    private val projection = Projection(open("projection.bin"), senses.capacity())
    private val tokenizer = WordPieces(Charsets.UTF_8.decode(open("vocab.txt")).toString())
    private val environment = OrtEnvironment.getEnvironment()
    private val session = OrtSession.SessionOptions().use { options ->
        options.setIntraOpNumThreads(threads)
        options.setInterOpNumThreads(1)
        options.addConfigEntry("session.intra_op.allow_spinning", "0")
        environment.createSession(open("encoder.onnx"), options)
    }
    val dictionary = Dictionary(lexicon, ::rank)

    override fun close() = session.close()

    private fun encode(window: Window): FloatArray {
        val shape = longArrayOf(1, window.ids.size.toLong())
        fun tensor(data: LongArray) = OnnxTensor.createTensor(environment, LongBuffer.wrap(data), shape)
        tensor(window.ids).use { ids ->
            tensor(LongArray(window.ids.size) { 1 }).use { mask ->
                tensor(LongArray(window.ids.size)).use { types ->
                    session.run(mapOf("input_ids" to ids, "attention_mask" to mask, "token_type_ids" to types)).use { result ->
                        val features = FloatArray(FEATURES)
                        for (layer in 0..2) {
                            val buffer = (result[layer] as OnnxTensor).floatBuffer
                            for (pos in window.start until window.end) {
                                for (i in 0 until 256) features[layer * 256 + i] += buffer.get(pos * 256 + i)
                            }
                        }
                        for (i in features.indices) features[i] /= (window.end - window.start).toFloat()
                        return projection.project(features)
                    }
                }
            }
        }
    }

    private class Candidate(val entry: DictionaryEntry, val sense: Sense, val score: Double, val observed: Boolean)

    private fun rank(plain: Lookup, context: WordContext): Lookup {
        if (plain.entries.size == 1 && plain.entries.first().senses.size == 1) return plain
        val window = tokenizer.window(context, plain.query) ?: return plain
        val query = encode(window)
        // Same order of distinct synsets used to form the training negatives.
        val positions = mutableMapOf<Int, Int>()
        val ranked = plain.entries.flatMap { entry ->
            entry.senses.map { sense ->
                val row = lexicon.getInt(sense.clues + 2)
                val index = positions.getOrPut(row) { positions.size }
                val offset = row * STRIDE
                var dot = 0f
                for (i in 0 until WIDTH) dot += query[i] * senses.get(offset + i)
                val prior = (senses.get(offset + WIDTH).toInt() and 255) / 32.0
                val score = dot * (18.0 / 256) + query[WIDTH + sense.partOfSpeech.ordinal] + prior - 0.65 * ln(1.0 + index)
                Candidate(entry, sense, score, prior > 0)
            }
        }.sortedByDescending { it.score }
        val best = ranked.first()
        val entries = ranked.map { it.entry }.distinct().map { entry ->
            val ordered = ranked.filter { it.entry === entry }.map { it.sense }
            val grouped = ordered.groupBy { it.partOfSpeech }.values.flatten()
            val top = ordered.take(DictionaryEntry.COMPACT_SIZE)
            entry.copy(senses = grouped, suggestions = grouped.filter { it in top })
        }
        return plain.copy(entries = entries, strongMatch = best.observed && best.score - ranked[1].score >= projection.threshold)
    }

    private class Projection(source: ByteBuffer, size: Int) {
        private val data = source.slice().order(ByteOrder.LITTLE_ENDIAN)
        private val rows = data.getInt(4)
        val threshold = data.getFloat(8)

        init {
            require(data.getInt(0) == 0x31454251 && rows > 0 && rows.toLong() * STRIDE == size.toLong())
            data.position(12)
        }

        private fun read(length: Int) = FloatArray(length).also {
            data.asFloatBuffer().get(it)
            data.position(data.position() + 4 * length)
        }
        private val mean = read(FEATURES)
        private val std = read(FEATURES)
        private val hidden = read(384 * FEATURES)
        private val hiddenBias = read(384)
        private val output = read((WIDTH + 4) * 384)
        private val outputBias = read(WIDTH + 4)

        private fun linear(x: FloatArray, weights: FloatArray, bias: FloatArray): FloatArray =
            FloatArray(bias.size) { row ->
                var y = bias[row]
                for (i in x.indices) y += x[i] * weights[row * x.size + i]
                y
            }

        fun project(x: FloatArray): FloatArray {
            for (i in x.indices) x[i] = (x[i] - mean[i]) / std[i]
            val h = linear(x, hidden, hiddenBias)
            for (i in h.indices) h[i] = maxOf(0f, h[i])
            val y = linear(h, output, outputBias)
            var squared = 0f
            for (i in 0 until WIDTH) squared += y[i] * y[i]
            val norm = sqrt(squared).coerceAtLeast(1e-12f)
            for (i in 0 until WIDTH) y[i] /= norm
            return y
        }
    }

    private companion object {
        const val FEATURES = 768
        const val WIDTH = 128
        const val STRIDE = WIDTH + 1
    }
}
