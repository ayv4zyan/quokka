package app.quokka.dictionary.compiler

import app.quokka.dictionary.WordContext
import java.nio.file.Path
import kotlin.math.exp
import kotlin.random.Random

internal class SemanticWeights(
    val inputs: Map<Int, ByteArray>,
    val concepts: Map<String, ByteArray>,
    val sequence: SequenceWeights,
)

private class Category(val vector: Vector, var error: Float = 0f)
private class Concept(val sense: Vector, val category: Category)
private class Case(val choices: Array<Concept>, val target: Int, var context: IntArray)

/** Share evidence across synonyms (one vector per synset) and across related
 * senses (one vector per WordNet lexical category). Fold the two vectors together
 * at build time so scoring a candidate takes a single dot product. */
internal fun trainSemantics(net: WordNet, corpus: Path, archives: List<Path>, tags: Map<Int, Int>, passages: Set<String>): SemanticWeights {
    val sequence = SequenceTraining(net)
    val random = Random(81)
    val classes = mutableMapOf<String, Category>()
    val concepts = mutableMapOf<String, Concept>()
    val options = mutableMapOf<String, Array<Concept>>()
    val senses = net.entries.values.groupBy { it.writtenForm }.mapValues { (_, group) -> group.flatMap { it.synsets }.distinct() }
    val counts = HashMap<Int, Int>()
    val glosses = ArrayList<Case>()
    val prose = ArrayList<Case>()
    fun add(samples: MutableList<Case>, text: String, start: Int, word: String, key: String) {
        val gold = net.labels[key] ?: return
        val ids = senses.getValue(gold.headword)
        if (ids.size <= 1) return
        val choices = options.getOrPut(gold.headword) {
            Array(ids.size) { index ->
                val id = ids[index]
                concepts.getOrPut(id) {
                    val category = classes.getOrPut(net.synsets.getValue(id).lexfile) { Category(Vector(random)) }
                    Concept(Vector(random), category)
                }
            }
        }
        val window = WordContext.trainingWindow(text, start, start + word.length)
        val context = window.features(word) { tags[it.hashCode()] ?: 0 }
        sequence.add(gold, context.left, context.right, samples === glosses)
        val features = context.semantic
        for (token in features) counts.merge(token, 1, Int::plus)
        samples.add(Case(choices, ids.indexOf(gold.synset), features))
    }
    val duplicates = readGlosses(archives, passages) { text, start, word, key ->
        add(glosses, text, start, word, key)
    }
    println("Excluded $duplicates repeated gloss passages")
    readSemCor(corpus, Corpus.TRAIN) { add(prose, it.sentence, it.start, it.word, it.sense) }
    println("Semantic training: ${glosses.size} gloss examples, ${prose.size} prose examples, ${concepts.size} concepts")
    check(glosses.size > 100_000)
    val encoder = Encoder(counts, minimum = 12, random)
    val hidden = encoder.hidden
    val gradient = encoder.gradient
    val logits = DoubleArray(options.values.maxOf { it.size })

    fun fit(samples: MutableList<Case>, epochs: Int, initialRate: Float) {
        for (sample in samples) sample.context = encoder.index(sample.context)
        repeat(epochs) { epoch ->
            samples.shuffle(random)
            val rate = initialRate / (1f + epoch * 0.2f)
            for (sample in samples) {
                encoder.forward(sample.context)
                var total = 0.0
                for ((j, candidate) in sample.choices.withIndex()) {
                    val sense = candidate.sense.values
                    val category = candidate.category.vector.values
                    var dot = 0f
                    for (i in hidden.indices) dot += hidden[i] * (sense[i] + SHARED * category[i])
                    logits[j] = exp(dot.toDouble())
                    total += logits[j]
                }
                for ((j, candidate) in sample.choices.withIndex()) {
                    val error = (if (j == sample.target) 1f else 0f) - (logits[j] / total).toFloat()
                    val sense = candidate.sense.values
                    val category = candidate.category.vector.values
                    for (i in hidden.indices) gradient[i] += error * (sense[i] + SHARED * category[i])
                    candidate.sense.update(hidden, rate, error)
                    candidate.category.error += error * SHARED
                }
                // Competing senses can share a category. Apply their combined
                // gradient once, after computing all logits against the same weights.
                for (candidate in sample.choices) {
                    val category = candidate.category
                    if (category.error == 0f) continue
                    category.vector.update(hidden, rate, category.error)
                    category.error = 0f
                }
                encoder.backward(rate)
            }
        }
    }
    fit(glosses, 2, 0.06f)
    fit(prose, 6, 0.09f)
    val outputs = concepts.mapValues { (_, concept) ->
        val values = concept.sense.values
        for (i in values.indices) values[i] += concept.category.vector.values[i] * SHARED
        concept.sense.quantize()
    }
    return SemanticWeights(encoder.quantize(), outputs, sequence.fit())
}

private const val SHARED = 0.4f
