package app.quokka.dictionary.compiler

import app.quokka.dictionary.PartOfSpeech
import app.quokka.dictionary.WordContext
import app.quokka.dictionary.code
import app.quokka.dictionary.formFeature
import app.quokka.dictionary.keyOf
import java.nio.file.Path
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.random.Random

internal class Weights(val bias: Double, val terms: Map<Int, Double>)
internal class Model(val usageModel: UsageModel, val semantics: SemanticWeights)
internal class UsageModel(
    val grammar: List<Weights>,
    val usage: Map<Pair<String, String>, Weights>,
    val observations: Map<Pair<String, String>, Int>,
    val tags: Map<Int, Int>,
    val language: LanguageWeights,
)

private class Observation(val label: Int, val features: IntArray)

/** Learn general grammar across words, and the sense distinctions specific to each headword. */
internal fun train(net: WordNet, corpus: Path, glosses: List<Path>, passages: Set<String>): Model {
    val base = trainUsage(net, corpus)
    val semantics = trainSemantics(net, corpus, glosses, base.tags, passages)
    return Model(base, semantics)
}

private fun trainUsage(net: WordNet, corpus: Path): UsageModel {
    val frequencies = mutableMapOf<String, Int>()
    val tags = neighbourTags(corpus) { sample ->
        net.labels[sample.sense]?.let { frequencies.merge(it.headword, 1, Int::plus) }
    }
    val language = LanguageTraining()
    val forms = mutableMapOf<Pair<String, String>, MutableMap<Int, Int>>()
    val complements = mutableMapOf<String, VerbFrames>()
    val grammar = ArrayList<Observation>()
    val usage = HashMap<String, MutableList<Observation>>()
    val senses = net.entries.values.groupBy { it.writtenForm }.mapValues { (_, group) -> group.flatMap { it.synsets }.distinct() }
    readSemCor(corpus, Corpus.TRAIN) { sample ->
        val gold = net.labels[sample.sense] ?: return@readSemCor
        val form = formFeature(sample.word)
        forms.getOrPut(gold.headword to gold.synset) { mutableMapOf() }.merge(form, 1, Int::plus)
        val candidates = senses.getValue(gold.headword)
        val context = WordContext.trainingWindow(sample.sentence, sample.start, sample.start + sample.word.length)
        val features = context.features(sample.word) { tags[it.hashCode()] ?: 0 }
        if (!sample.verbOnly) grammar.add(Observation(gold.part.code, features.grammar))
        val label = candidates.indexOf(gold.synset)
        language.add(gold.headword, label, features.masked)
        if (gold.part == PartOfSpeech.VERB && candidates.size > 1 && frequencies.getValue(gold.headword) >= 50) {
            complements.getOrPut(gold.headword) { VerbFrames(candidates.size) }.observe(label, context.complement(features.right))
        }
        if (candidates.size > 1) {
            // Broad classes repeat often enough to drown out a precise clue in a small sample.
            val inputs = if (frequencies.getValue(gold.headword) < 50) features.local else features.usage
            usage.getOrPut(gold.headword) { ArrayList() }.add(Observation(label, inputs))
        }
    }
    check(grammar.size > 100_000) { "Too few SemCor labels mapped to WordNet: ${grammar.size}" }
    val weights = mutableMapOf<Pair<String, String>, Weights>()
    for ((word, samples) in usage) {
        if (samples.size < 3) continue
        val ids = senses.getValue(word)
        val classes = fit(samples, ids.size, usage = true)
        val frames = complements[word]
        ids.forEachIndexed { index, id ->
            val row = classes[index]
            weights[word to id] = frames?.augment(index, row) ?: row
        }
    }
    // Independently trained headwords do not compete during fitting. Count the
    // printed form for each sense, including words with only one sense of their own.
    for ((sense, counts) in forms) {
        val repeated = counts.filterValues { it >= 2 }
        if (repeated.isEmpty()) continue
        val learned = weights[sense]
        val terms = repeated.mapValues { (_, count) -> 0.55 * ln(count.toDouble()) }
        weights[sense] = Weights(learned?.bias ?: 0.0, learned?.terms.orEmpty() + terms)
    }
    val observations = forms.mapValues { (_, counts) -> counts.values.sum() }
    return UsageModel(fit(grammar, PartOfSpeech.entries.size), weights, observations, tags, language.fit(senses))
}

/** Measure how often a sense follows a construction relative to its usual frequency.
 * Count verbs only. Unseen senses and frames with fewer than four examples stay neutral. */
internal class VerbFrames(private val size: Int) {
    private val totals = IntArray(size)
    private val counts = mutableMapOf<Int, IntArray>()

    fun observe(sense: Int, frame: Int?) {
        totals[sense]++
        if (frame != null) counts.getOrPut(frame) { IntArray(size) }[sense]++
    }

    fun augment(sense: Int, row: Weights): Weights {
        if (totals[sense] == 0) return row
        val prior = totals[sense].toDouble() / totals.sum()
        val terms = row.terms.toMutableMap()
        for ((key, observations) in counts) {
            val count = observations.sum()
            if (count < 4) continue
            // Smooth the observed and expected counts equally to limit the effect of rare patterns.
            val shift = ln((observations[sense] + 2.0) / (prior * count + 2.0))
            if (abs(shift) >= 0.1) terms[key] = shift
        }
        return Weights(row.bias, terms)
    }
}

/**
 * Multinomial logistic regression by stochastic gradient descent. Omit singletons and shrink
 * coefficients on each update so an isolated phrase cannot dominate the frequency prior.
 */
private fun fit(samples: MutableList<Observation>, classes: Int, usage: Boolean = false): List<Weights> {
    val counts = HashMap<Int, Int>()
    for (sample in samples) for (key in sample.features) counts.merge(key, 1, Int::plus)
    val vectors = counts.filterValues { it >= 2 }.mapValues { DoubleArray(classes) }
    // For common words, shrink a rare pattern more than one supported by many examples.
    // Only features that occur in a sample are updated, so decay is per occurrence.
    val adaptive = usage && samples.size >= 50
    val decay = vectors.keys.associateWith { key -> if (adaptive) 0.005 + 0.5 / counts.getValue(key) else 0.015 }
    val bias = DoubleArray(classes)
    val logits = DoubleArray(classes)
    val random = Random(42)
    val averages = vectors.mapValues { DoubleArray(classes) }
    val intercept = DoubleArray(classes)
    // Average the second half of training to reduce dependence on the last few sentences.
    val rounds = 4
    repeat(rounds * 2) { epoch ->
        samples.shuffle(random)
        val rate = 0.32 / (1.0 + epoch * 0.5)
        for (sample in samples) {
            bias.copyInto(logits)
            for (key in sample.features) {
                val vector = vectors[key] ?: continue
                for (i in logits.indices) logits[i] += vector[i]
            }
            val max = logits.max()
            var total = 0.0
            for (i in logits.indices) {
                logits[i] = exp(logits[i] - max)
                total += logits[i]
            }
            for (i in logits.indices) {
                logits[i] = rate * ((if (i == sample.label) 1.0 else 0.0) - logits[i] / total)
                bias[i] += logits[i]
            }
            for (key in sample.features) {
                val vector = vectors[key] ?: continue
                val shrink = rate * decay.getValue(key)
                for (i in logits.indices) vector[i] += logits[i] - shrink * vector[i]
            }
        }
        if (epoch >= rounds) {
            for ((key, vector) in vectors) {
                val average = averages.getValue(key)
                for (i in vector.indices) average[i] += vector[i] / rounds
            }
            for (i in bias.indices) intercept[i] += bias[i] / rounds
        }
    }
    return bias.indices.map { i ->
        Weights(intercept[i], averages.filterValues { abs(it[i]) >= 0.1 }.mapValues { it.value[i] })
    }
}

/** The reader only has the printed words. Estimate their usual grammatical and semantic
 * classes from the training books and use those same estimates during training. */
private fun neighbourTags(corpus: Path, count: (Example) -> Unit): Map<Int, Int> {
    val parts = mutableMapOf<String, Int>()
    val counts = mutableMapOf<Int, MutableMap<Int, Int>>()
    val meanings = mutableMapOf<Int, MutableMap<Int, Int>>()
    readSemCor(corpus, Corpus.TRAIN, observe = { word, pos, key ->
        val hash = keyOf(word).hashCode()
        val part = parts.getOrPut(pos) { parts.size + 1 }
        counts.getOrPut(hash) { mutableMapOf() }.merge(part, 1, Int::plus)
        val category = key?.substringAfter(':')?.substringBefore(':')?.toIntOrNull()
        if (category != null) meanings.getOrPut(hash) { mutableMapOf() }.merge(category, 1, Int::plus)
    }, consume = count)
    check(parts.size < 256)
    return counts.mapValues { (hash, tags) ->
        val category = meanings[hash]?.maxBy { it.value }?.key ?: 0
        tags.maxBy { it.value }.key + (category shl 8)
    }
}
