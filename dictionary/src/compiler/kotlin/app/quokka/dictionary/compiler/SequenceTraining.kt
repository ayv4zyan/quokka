package app.quokka.dictionary.compiler

import app.quokka.dictionary.Format
import app.quokka.dictionary.SequenceEncoder
import app.quokka.dictionary.SequenceEncoder.ROW
import app.quokka.dictionary.SequenceEncoder.SIZE
import app.quokka.dictionary.WordContext
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.random.Random

internal class SequenceWeights(
    val recurrent: ByteArray,
    val tokens: Map<Int, ByteArray>,
    val definitions: Map<String, ByteArray>,
)

/** Only the compiler needs gradients. One token's three input projections share a row. */
private class Parameters(val values: FloatArray) {
    private val squares = FloatArray(ROW) { 0.01f }

    fun update(delta: FloatArray, rate: Float) {
        for (i in values.indices) {
            squares[i] += delta[i] * delta[i]
            values[i] += rate * delta[i] / sqrt(squares[i])
        }
    }

    fun bytes() = ByteArray(ROW) {
        (values[it] * SequenceEncoder.SCALE).roundToInt().coerceIn(-127, 127).toByte()
    }
}

/** Derivatives for one step, in update, reset, candidate order. Replace the
 * incoming state gradient with the one to propagate to the preceding step. */
internal fun backwardStep(
    gates: FloatArray,
    recurrent: FloatArray,
    inputDelta: FloatArray,
    recurrentDelta: FloatArray,
    gradient: FloatArray,
    offset: Int,
) {
    for (i in 0 until SIZE) {
        val z = gates[i]
        val r = gates[SIZE + i]
        val candidate = gates[2 * SIZE + i]
        val h = gates[ROW + i]
        val d = gradient[offset + i]
        val dz = d * (h - candidate) * z * (1f - z)
        val dc = d * (1f - z) * (1f - candidate * candidate)
        val resetPath = dc * recurrent[2 * SIZE + i]
        val dr = resetPath * h * r * (1f - r)
        inputDelta[i] = dz
        inputDelta[SIZE + i] = dr
        inputDelta[2 * SIZE + i] = dc
        recurrentDelta[i] += dz * h
        recurrentDelta[SIZE + i] += dr * h
        recurrentDelta[2 * SIZE + i] += dc * r * h
        gradient[offset + i] = d * z + dz * recurrent[i] + dr * recurrent[SIZE + i] + resetPath * r
    }
}

private class ContextNetwork(counts: Map<Int, Int>, private val random: Random) {
    private val vocabulary = counts.filterValues { it >= 5 }.keys.withIndex().associate { it.value to it.index }
    private val inputs = Array(vocabulary.size) {
        Parameters(FloatArray(ROW) { (random.nextFloat() - 0.5f) * 0.3f + if (it < SIZE) 0.5f else 0f })
    }
    private val recurrent = Parameters(FloatArray(ROW) { if (it >= 2 * SIZE) 0.5f else 0f })
    private val recurrentDelta = FloatArray(ROW)
    private val inputDelta = FloatArray(ROW)
    private val history = Array(2 * WordContext.WINDOW) { FloatArray(ROW + SIZE) }
    private val active = IntArray(history.size)
    private var size = 0
    private var middle = 0
    val state = FloatArray(Format.WIDTH)
    val gradient = FloatArray(Format.WIDTH)

    fun index(tokens: IntArray) {
        for (i in tokens.indices) tokens[i] = vocabulary[tokens[i]] ?: -1
    }

    fun forward(left: IntArray, right: IntArray) {
        state.fill(0f)
        gradient.fill(0f)
        size = 0
        encode(left, 0)
        middle = size
        encode(right, SIZE)
    }

    private fun encode(side: IntArray, offset: Int) {
        for (i in side.indices.reversed()) {
            val token = side[i]
            if (token < 0 || random.nextInt(8) == 0) continue
            active[size] = token
            SequenceEncoder.step(inputs[token].values, recurrent.values, state, offset, history[size++])
        }
    }

    fun backward(rate: Float) {
        recurrentDelta.fill(0f)
        for (i in size - 1 downTo 0) {
            backwardStep(history[i], recurrent.values, inputDelta, recurrentDelta, gradient, if (i < middle) 0 else SIZE)
            inputs[active[i]].update(inputDelta, rate)
        }
        recurrent.update(recurrentDelta, rate * 0.2f)
    }

    fun export(definitions: Map<String, ByteArray>) =
        SequenceWeights(recurrent.bytes(), vocabulary.mapValues { inputs[it.value].bytes() }, definitions)
}

/** Definition tokens, graph neighbours and a synset-specific residual share
 * gradients across occurrences. Project once per batch and once at export. */
private class Component(random: Random) {
    val vector = Vector(random)
    val gradient = FloatArray(Format.WIDTH)
    var active = false

    fun update(rate: Float) {
        vector.update(gradient, rate)
        gradient.fill(0f)
        active = false
    }
}

private class Definition(val parts: List<Pair<Component, Float>>) {
    private val values = FloatArray(Format.WIDTH)
    private var batch = -1

    fun project(step: Int): FloatArray {
        if (batch != step) {
            batch = step
            values.fill(0f)
            for ((component, scale) in parts) {
                val input = component.vector.values
                for (i in values.indices) values[i] += scale * input[i]
            }
        }
        return values
    }
}

private class Contrast(val definitions: Array<Definition>) {
    val counts = IntArray(definitions.size)
    val prior = FloatArray(definitions.size)
}

private class SequenceSample(val group: Contrast, val target: Int, val left: IntArray, val right: IntArray)

/** Contrast the labelled definition against every competing sense of the
 * same headword and part of speech. A smoothed prior absorbs corpus frequency
 * so the reader can add the context evidence to its existing frequency score. */
internal class SequenceTraining(private val net: WordNet) {
    private val random = Random(391)
    private val definitions = mutableMapOf<String, Definition>()
    private val components = mutableMapOf<String, Component>()
    private val candidates = net.entries.values.groupBy { it.writtenForm to it.partOfSpeech }
        .mapValues { (_, entries) -> entries.flatMap { it.synsets }.distinct() }
    private val groups = mutableMapOf<List<String>, Contrast>()
    private val counts = HashMap<Int, Int>()
    private val glosses = ArrayList<SequenceSample>()
    private val prose = ArrayList<SequenceSample>()

    private fun definition(id: String): Definition {
        val synset = net.synsets.getValue(id)
        val terms = WordContext.words(synset.definition).filter { it.length >= 3 && it !in WordContext.common }.distinct()
        val links = (synset.parents + synset.topics).distinct()
        fun component(key: String) = components.getOrPut(key) { Component(random) }
        val parts = buildList {
            add(component("sense:$id") to 1f)
            for (term in terms) add(component("word:$term") to 0.65f / sqrt(terms.size.toFloat()))
            for (parent in links) add(component("sense:$parent") to 0.35f / sqrt(links.size.toFloat()))
        }
        return Definition(parts)
    }

    fun add(gold: SenseLabel, left: List<String>, right: List<String>, isGloss: Boolean) {
        val peers = candidates.getValue(gold.headword to gold.part)
        if (peers.size < 2) return
        val group = groups.getOrPut(peers) {
            Contrast(Array(peers.size) { i -> definitions.getOrPut(peers[i]) { definition(peers[i]) } })
        }
        val target = peers.indexOf(gold.synset)
        check(target >= 0) { "Missing sense ${gold.synset} for ${gold.headword}" }
        val examples = if (isGloss) glosses else prose
        fun tokens(words: List<String>) = IntArray(words.size) { index ->
            words[index].hashCode().also { counts.merge(it, 1, Int::plus) }
        }
        examples.add(SequenceSample(group, target, tokens(left), tokens(right)))
        if (!isGloss) group.counts[target]++
    }

    fun fit(): SequenceWeights {
        val network = ContextNetwork(counts, random)
        for (samples in listOf(glosses, prose)) {
            for (sample in samples) {
                network.index(sample.left)
                network.index(sample.right)
            }
        }
        val logits = FloatArray(groups.values.maxOfOrNull { it.definitions.size } ?: 0)
        val pending = ArrayList<Component>()
        var batch = 0
        fun flush(rate: Float) {
            for (component in pending) component.update(rate)
            pending.clear()
            batch++
        }
        fun epoch(samples: MutableList<SequenceSample>, rate: Float) {
            samples.shuffle(random)
            for ((index, sample) in samples.withIndex()) {
                network.forward(sample.left, sample.right)
                val choices = sample.group.definitions
                var best = Float.NEGATIVE_INFINITY
                for (j in choices.indices) {
                    val values = choices[j].project(batch)
                    var score = sample.group.prior[j]
                    for (i in values.indices) score += values[i] * network.state[i]
                    logits[j] = score
                    best = maxOf(best, score)
                }
                var sum = 0f
                for (j in choices.indices) {
                    logits[j] = exp(logits[j] - best)
                    sum += logits[j]
                }
                for (j in choices.indices) {
                    val error = (if (j == sample.target) 1f else 0f) - logits[j] / sum
                    val values = choices[j].project(batch)
                    for (i in values.indices) network.gradient[i] += error * values[i]
                    for ((component, scale) in choices[j].parts) {
                        if (!component.active) {
                            pending.add(component)
                            component.active = true
                        }
                        val grad = component.gradient
                        val weight = scale * error
                        for (i in grad.indices) grad[i] += weight * network.state[i]
                    }
                }
                network.backward(rate)
                // Adjacent definitions can share words or a parent. Apply their
                // combined gradient once per batch, after scoring every competitor.
                if ((index + 1) % 128 == 0) flush(rate)
            }
            flush(rate)
        }
        epoch(glosses, 0.08f)
        for (group in groups.values) {
            for (i in group.counts.indices) group.prior[i] = ln(1f + group.counts[i])
        }
        repeat(4) { epoch(prose, 0.10f / (1f + 0.2f * it)) }
        println("Definition contrasts: ${glosses.size} annotated glosses, ${prose.size} prose examples, ${definitions.size} senses")
        return network.export(definitions.mapValues { (_, definition) -> definition.project(batch).quantize() })
    }
}
