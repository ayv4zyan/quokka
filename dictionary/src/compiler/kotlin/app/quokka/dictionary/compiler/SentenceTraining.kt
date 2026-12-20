package app.quokka.dictionary.compiler

import app.quokka.dictionary.SentenceVector
import app.quokka.dictionary.SentenceVector.WIDTH
import app.quokka.dictionary.SentenceVector.normalize
import app.quokka.dictionary.WordContext
import app.quokka.dictionary.keyOf
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.GZIPInputStream
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.sqrt

internal class SentenceWeights(val tokens: Map<Int, ByteArray>, val meanings: Map<String, ByteArray>)

/** Subtract the common direction so unrelated frequent words have a low cosine. */
private fun vocabulary(path: Path): Map<String, FloatArray> {
    val words = LinkedHashMap<String, FloatArray>()
    val mean = FloatArray(WIDTH)
    GZIPInputStream(Files.newInputStream(path)).bufferedReader().use { input ->
        check(input.readLine() == "400000 $WIDTH")
        while (words.size < 72_000) {
            val line = input.readLine() ?: break
            val word = line.substringBefore(' ')
            if (word.length < 3 || !word.all(Char::isLetter) || word in WordContext.common) continue
            val parts = line.split(' ')
            val vector = FloatArray(WIDTH) { parts[it + 1].toFloat() }
            normalize(vector)
            for (i in mean.indices) mean[i] += vector[i]
            words[word] = vector
        }
    }
    for (vector in words.values) {
        for (i in mean.indices) vector[i] -= mean[i] / words.size
        normalize(vector)
    }
    return words
}

internal fun packWord(vector: FloatArray): ByteArray {
    fun nibble(i: Int) = (vector[i] * 24f).roundToInt().coerceIn(-7, 7) and 15
    return ByteArray(SentenceVector.PACKED) { ((nibble(2 * it) shl 4) or nibble(2 * it + 1)).toByte() }
}

private fun FloatArray.add(vector: FloatArray, weight: Float) {
    for (i in indices) this[i] += vector[i] * weight
}

/** Share an anchor between all names of a meaning, including meanings with no labelled prose. */
private class Anchors(private val net: WordNet, private val words: Map<String, FloatArray>, private val excluded: Set<String>) {
    private val children = HashMap<String, MutableList<String>>()

    init {
        for ((id, synset) in net.synsets) {
            for (parent in synset.parents) children.getOrPut(parent) { mutableListOf() }.add(id)
        }
    }

    private fun names(synset: Synset) = synset.members.flatMap { WordContext.words(net.entries.getValue(it).writtenForm) }

    fun vector(id: String): FloatArray {
        val sense = net.synsets.getValue(id)
        val vector = FloatArray(WIDTH)
        fun add(terms: List<String>, weight: Float) {
            val part = FloatArray(WIDTH)
            for (word in terms.distinct()) words[word]?.let { part.add(it, 1f) }
            if (normalize(part)) vector.add(part, weight)
        }
        add(WordContext.words(sense.definition), 1f)
        add(names(sense), 0.7f)
        add(sense.examples.filter { passageKey(it) !in excluded }.flatMap(WordContext::words), 0.8f)
        val parents = (sense.parents + sense.topics).mapNotNull(net.synsets::get)
        add(parents.flatMap { names(it) + WordContext.words(it.definition) }, 0.6f)
        val related = children[id].orEmpty().mapNotNull(net.synsets::get)
        add(related.flatMap { names(it) + WordContext.words(it.definition) }, 0.8f)
        normalize(vector)
        return vector
    }
}

private class Prototype(val anchor: FloatArray) {
    val vector = anchor.copyOf()
    var updates = 0
}

private class Rivals(val ids: List<String>, val choices: List<Prototype>) {
    val counts = IntArray(choices.size)
    val logits = FloatArray(choices.size)
}

/** Online softmax over the other meanings of this word with the same part of
 * speech. The frequency prior is only used in training. Regularization keeps
 * infrequent meanings near their dictionary anchors. */
internal fun trainSentences(net: WordNet, corpus: Path, archives: List<Path>, glove: Path, excluded: Set<String>): SentenceWeights {
    val words = vocabulary(glove)
    val tokens = HashMap<Int, ByteArray>()
    for ((word, vector) in words) {
        val packed = packWord(vector)
        tokens.putIfAbsent(word.hashCode(), packed)
        SentenceVector.unpack(vector, packed::get)
    }
    val anchors = Anchors(net, words, excluded)
    val meanings = mutableMapOf<String, Prototype>()
    val groups = net.entries.values.filter { entry -> entry.writtenForm.all(Char::isLetter) }
        .groupBy { it.writtenForm to it.partOfSpeech }.mapValues { (_, entries) -> entries.flatMap { it.synsets }.distinct() }
        .filterValues { it.size > 1 }.mapValues { (_, ids) ->
            Rivals(ids, ids.map { id -> meanings.getOrPut(id) { Prototype(anchors.vector(id)) } })
        }
    fun rivals(label: SenseLabel) = groups[label.headword to label.part]
    readSemCor(corpus, Corpus.TRAIN) { sample ->
        val label = net.labels[sample.sense] ?: return@readSemCor
        val group = rivals(label) ?: return@readSemCor
        group.counts[group.ids.indexOf(label.synset)]++
    }
    var samples = 0
    fun learn(text: String, start: Int, word: String, key: String, prose: Boolean) {
        val label = net.labels[key] ?: return
        val group = rivals(label) ?: return
        val window = WordContext.trainingWindow(text, start, start + word.length)
        val context = window.sentence(listOf(keyOf(word), keyOf(label.headword))) { term, token ->
            words[term]?.copyInto(token) != null
        } ?: return
        val logits = group.logits
        var best = Float.NEGATIVE_INFINITY
        for ((j, choice) in group.choices.withIndex()) {
            var dot = 0f
            for (i in context.indices) dot += context[i] * choice.vector[i]
            logits[j] = 6f * dot + if (prose) ln(1f + group.counts[j]) else 0f
            best = maxOf(best, logits[j])
        }
        var sum = 0f
        for (j in logits.indices) {
            logits[j] = exp(logits[j] - best)
            sum += logits[j]
        }
        for ((j, choice) in group.choices.withIndex()) {
            val error = (if (group.ids[j] == label.synset) 1f else 0f) - logits[j] / sum
            val rate = (if (prose) 0.32f else 0.15f) / sqrt(1f + choice.updates++ * 0.02f)
            for (i in context.indices) {
                choice.vector[i] += rate * (error * context[i] + 0.025f * (choice.anchor[i] - choice.vector[i]))
            }
        }
        samples++
    }
    readGlosses(archives, excluded) { text, start, word, key -> learn(text, start, word, key, false) }
    readSemCor(corpus, Corpus.TRAIN) { learn(it.sentence, it.start, it.word, it.sense, true) }
    println("Sentence contrasts: $samples contexts, ${tokens.size} words, ${meanings.size} meanings")
    return SentenceWeights(tokens, meanings.mapValues { (_, meaning) ->
        ByteArray(WIDTH) { (meaning.vector[it] * SentenceVector.SCALE).roundToInt().coerceIn(-127, 127).toByte() }
    })
}
