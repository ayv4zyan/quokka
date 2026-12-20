package app.quokka.dictionary.compiler

import kotlin.math.exp
import kotlin.random.Random

internal class LanguageWeights(
    val embeddings: Map<Int, ByteArray>,
    val meanings: Map<Pair<String, String>, ByteArray>,
)

/**
 * A bidirectional neural language model. Predict the missing headword against
 * random words from the corpus, and the correct sense against the other senses
 * of that word. Both predictions train the same context embeddings. At lookup
 * the reader already knows the word, so only the sense head needs to ship.
 */
internal class LanguageTraining {
    private class Sample(val word: Int, val sense: Int, var context: IntArray)

    private val ids = mutableMapOf<String, Int>()
    private val samples = ArrayList<Sample>()

    fun add(word: String, sense: Int, context: IntArray) {
        samples.add(Sample(ids.getOrPut(word) { ids.size }, sense, context))
    }

    fun fit(senses: Map<String, List<String>>): LanguageWeights {
        check(ids.size > 1) { "Masked prediction requires more than one headword" }
        val observed = ids.keys.map { IntArray(senses.getValue(it).size) }
        val counts = HashMap<Int, Int>()
        val frequency = IntArray(ids.size)
        for (sample in samples) {
            observed[sample.word][sample.sense]++
            frequency[sample.word]++
            for (token in sample.context) counts.merge(token, 1, Int::plus)
        }
        val random = Random(74)
        val encoder = Encoder(counts, minimum = 8, random)
        for (sample in samples) sample.context = encoder.index(sample.context)
        val words = Array(ids.size) { Vector(random) }
        // Rare words need repeated evidence for at least two different meanings.
        // Even without enough sense labels, their contexts still train the encoder.
        val outputs = observed.mapIndexed { id, countsBySense ->
            val supported = frequency[id] >= FULL_SUPPORT || countsBySense.count { it >= 2 } >= 2
            if (countsBySense.size > 1 && supported) Array(countsBySense.size) { Vector(random) } else emptyArray()
        }
        val hidden = encoder.hidden
        val gradient = encoder.gradient
        val negatives = Array(8) { words[0] }
        val logits = DoubleArray(maxOf(negatives.size, outputs.maxOf { it.size }))
        repeat(6) { epoch ->
            samples.shuffle(random)
            val rate = 0.08f / (1f + 0.2f * epoch)
            for (sample in samples) {
                encoder.forward(sample.context)
                // Sample according to observed frequency, without using the target
                // itself as a negative. No held-out words or labels enter this loop.
                negatives[0] = words[sample.word]
                for (i in 1 until negatives.size) {
                    var other: Int
                    do {
                        other = samples[random.nextInt(samples.size)].word
                    } while (other == sample.word)
                    negatives[i] = words[other]
                }
                predict(negatives, 0, hidden, logits, gradient, rate, 0.5f)
                val choices = outputs[sample.word]
                if (choices.isNotEmpty()) predict(choices, sample.sense, hidden, logits, gradient, rate, 1f)
                encoder.backward(rate)
            }
        }
        val meanings = mutableMapOf<Pair<String, String>, ByteArray>()
        for ((word, id) in ids) {
            val labels = senses.getValue(word)
            // Shrink weakly supported predictions before quantization. Leave unseen
            // meanings of infrequent words to the dictionary and sparse model.
            val strength = minOf(1f, frequency[id].toFloat() / FULL_SUPPORT)
            outputs[id].forEachIndexed { i, vector ->
                if (strength == 1f || observed[id][i] > 0) meanings[word to labels[i]] = vector.quantize(strength)
            }
        }
        return LanguageWeights(encoder.quantize(), meanings)
    }

    private fun predict(
        choices: Array<Vector>,
        label: Int,
        hidden: FloatArray,
        logits: DoubleArray,
        gradient: FloatArray,
        rate: Float,
        weight: Float,
    ) {
        var sum = 0.0
        for (j in choices.indices) {
            val values = choices[j].values
            var dot = 0f
            for (i in hidden.indices) dot += hidden[i] * values[i]
            logits[j] = exp(dot.toDouble())
            sum += logits[j]
        }
        for (j in choices.indices) {
            val error = weight * ((if (j == label) 1f else 0f) - (logits[j] / sum).toFloat())
            val values = choices[j].values
            for (i in hidden.indices) gradient[i] += error * values[i]
            choices[j].update(hidden, rate, error)
        }
    }

    private companion object {
        const val FULL_SUPPORT = 50
    }
}
