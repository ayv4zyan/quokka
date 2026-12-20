package app.quokka.dictionary.compiler

import app.quokka.dictionary.Format
import app.quokka.dictionary.PartOfSpeech
import app.quokka.dictionary.SentenceVector
import app.quokka.dictionary.SequenceEncoder
import app.quokka.dictionary.code
import app.quokka.dictionary.keyOf
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import kotlin.math.roundToInt

/** Writes [wordNet] in the layout that [Format] describes. */
internal fun writeDictionary(wordNet: WordNet, learned: Model, sentences: SentenceWeights): ByteArray =
    writeDictionary(wordNet, learned, sentences, null)

/** Same lookup and morphology as production. Instead of training the old models,
 * store a single row id per synset and the training count in each usage record. */
internal fun writeEncoderLexicon(wordNet: WordNet, counts: Map<Pair<String, String>, Int>): ByteArray {
    val empty = Weights(0.0, emptyMap())
    val usage = UsageModel(
        List(PartOfSpeech.entries.size) { empty }, counts.mapValues { empty }, counts, emptyMap(), LanguageWeights(emptyMap(), emptyMap()),
    )
    val sequence = SequenceWeights(ByteArray(SequenceEncoder.ROW), emptyMap(), emptyMap())
    val model = Model(usage, SemanticWeights(emptyMap(), emptyMap(), sequence))
    val rows = wordNet.synsets.keys.withIndex().associate { it.value to it.index }
    return writeDictionary(wordNet, model, SentenceWeights(emptyMap(), emptyMap()), rows)
}

private fun writeDictionary(
    wordNet: WordNet,
    learned: Model,
    sentences: SentenceWeights,
    rows: Map<String, Int>?,
): ByteArray {
    val model = learned.usageModel
    val headwords = headwords(wordNet)
    val keys = keys(wordNet, headwords)
    val writtenForms = wordNet.entries.mapValues { it.value.writtenForm }
    val context = if (rows == null) contextWords(wordNet) else emptyMap()
    val codebook = Codebook(wordNet.synsets.values.flatMap { listOf(it.definition) + it.examples })
    val out = Output()
    out.write(ByteArray(Format.HEADER_SIZE))

    val tags = ByteBuffer.allocate(4 + 6 * model.tags.size)
    tags.putInt(model.tags.size)
    for ((word, tag) in model.tags.toSortedMap()) tags.putInt(word).putShort(tag.toShort())
    out.write(tags.array())
    val grammar = model.grammar.map(out::weights)
    fun table(embeddings: Map<Int, ByteArray>, width: Int = Format.WIDTH): Int {
        val start = out.size()
        val rows = ByteBuffer.allocate(4 + (4 + width) * embeddings.size)
        rows.putInt(embeddings.size)
        for ((token, vector) in embeddings.toSortedMap()) rows.putInt(token).put(vector)
        out.write(rows.array())
        return start
    }
    val sentence = table(sentences.tokens, SentenceVector.PACKED)
    val language = table(model.language.embeddings)
    val semantic = table(learned.semantics.inputs)
    val sequence = out.size()
    val weights = learned.semantics.sequence
    out.write(weights.recurrent)
    table(weights.tokens, SequenceEncoder.ROW)
    val usage = model.usage.mapValues { (sense, weights) ->
        val offset = out.weights(weights)
        val vector = model.language.meanings[sense]
        out.write(Format.usageFlags(model.observations[sense] ?: 0, vector != null))
        if (vector != null) out.write(vector)
        offset
    }
    val tokens = codebook.tokens.map { it.toByteArray(Charsets.UTF_8) }
    val tokenStarts = IntArray(tokens.size + 1)
    for ((index, token) in tokens.withIndex()) {
        tokenStarts[index] = out.size()
        out.write(token)
    }
    tokenStarts[tokens.size] = out.size()
    val tokenTable = out.size()
    out.ints(tokenStarts)

    val strings = HashMap<String, Int>()
    for (string in keys.keys + headwords.keys) {
        if (string !in strings) {
            strings[string] = out.size()
            out.string(string)
        }
    }

    val synsets = HashMap<String, Int>()
    for ((id, synset) in wordNet.synsets) {
        synsets[id] = out.size()
        out.text(codebook, synset.definition)
        out.varint(synset.examples.size)
        for (example in synset.examples) out.text(codebook, example)
        out.varint(synset.members.size)
        for (member in synset.members) out.varint(strings.getValue(checkNotNull(writtenForms[member]) { "$id lists unknown member $member" }))
        if (rows != null) {
            out.write(0)
            out.write(1)
            out.ints(intArrayOf(rows.getValue(id)))
            out.write(0)
            continue
        }
        val clues = clueTable(synset, synset.members.map(writtenForms::getValue), context[id].orEmpty()) { word ->
            keys[word]?.inflections.orEmpty().map { keyOf(it.second) }
        }
        check(clues.size <= 0xFFFF)
        out.write(clues.size ushr 8)
        out.write(clues.size)
        out.ints(clues)
        val concept = learned.semantics.concepts[id]
        val definition = weights.definitions[id]
        val meaning = sentences.meanings[id]
        val flags = (if (concept == null) 0 else 1) or (if (definition == null) 0 else 2)
        out.write(flags or (if (meaning == null) 0 else 4))
        if (concept != null) out.write(concept)
        if (definition != null) out.write(definition)
        if (meaning != null) out.write(meaning)
    }

    val sortedKeys = keys.keys.map { it.toByteArray(Charsets.UTF_8) to it }.sortedWith { a, b -> compareUnsigned(a.first, b.first) }
    val records = IntArray(sortedKeys.size)
    for ((index, key) in sortedKeys.withIndex()) {
        val record = keys.getValue(key.second)
        records[index] = out.size()
        out.varint(strings.getValue(key.second))
        out.varint(record.headwords.size)
        for (headword in record.headwords) {
            out.varint(strings.getValue(headword))
            val groups = headwords.getValue(headword)
            out.varint(groups.size)
            for ((partOfSpeech, senses) in groups) {
                out.write(partOfSpeech.code)
                out.varint(senses.size)
                for (synset in senses) {
                    out.varint(synsets.getValue(synset))
                    out.varint(usage[headword to synset] ?: 0)
                }
            }
        }
        out.varint(record.inflections.size)
        for ((partOfSpeech, base) in record.inflections) {
            out.write(partOfSpeech.code)
            out.varint(strings.getValue(base))
        }
    }

    val keyTable = out.size()
    out.ints(records)

    val bytes = out.toByteArray()
    ByteBuffer.wrap(bytes).putInt(Format.MAGIC).putInt(Format.VERSION).putInt(records.size).putInt(keyTable).putInt(tokenTable)
    ByteBuffer.wrap(bytes).position(Format.GRAMMAR).apply { grammar.forEach { putInt(it) } }
    ByteBuffer.wrap(bytes).putInt(Format.LANGUAGE, language).putInt(Format.SEMANTIC, semantic).putInt(Format.SEQUENCE, sequence)
    ByteBuffer.wrap(bytes).putInt(Format.SENTENCE, sentence)
    return bytes
}

/**
 * Each written form's senses by part of speech. Homographs (two "bass" nouns) merge in file
 * order. Parts of speech run from the most senses to the fewest, WordNet's order breaking ties:
 * OEWN has no usage counts, and a word's commonest part of speech usually has the most senses.
 */
private fun headwords(wordNet: WordNet): Map<String, List<Pair<PartOfSpeech, List<String>>>> {
    val groups = LinkedHashMap<String, MutableMap<PartOfSpeech, LinkedHashSet<String>>>()
    for (entry in wordNet.entries.values) {
        groups.getOrPut(entry.writtenForm) { sortedMapOf() }.getOrPut(entry.partOfSpeech) { LinkedHashSet() } += entry.synsets
    }
    return groups.mapValues { (_, byPartOfSpeech) ->
        byPartOfSpeech.entries.sortedByDescending { it.value.size }.map { it.key to it.value.toList() }
    }
}

private class Key {
    val headwords = ArrayList<String>()
    val inflections = LinkedHashSet<Pair<PartOfSpeech, String>>()
}

/** Every headword and irregular form, lowercased. */
private fun keys(wordNet: WordNet, headwords: Map<String, *>): Map<String, Key> {
    val keys = HashMap<String, Key>()
    for (headword in headwords.keys) keys.getOrPut(keyOf(headword)) { Key() }.headwords += headword
    for (entry in wordNet.entries.values) {
        for (form in entry.forms) {
            if (form != entry.writtenForm) keys.getOrPut(keyOf(form)) { Key() }.inflections += entry.partOfSpeech to entry.writtenForm
        }
    }
    return keys
}

private fun compareUnsigned(a: ByteArray, b: ByteArray): Int {
    for (i in 0 until minOf(a.size, b.size)) {
        val difference = (a[i].toInt() and 0xFF) - (b[i].toInt() and 0xFF)
        if (difference != 0) return difference
    }
    return a.size - b.size
}

/** Definition and example text as tokens, numbered from the most frequent so common words take one byte. */
private class Codebook(texts: List<String>) {
    val tokens: List<String>
    private val indices: Map<String, Int>

    init {
        val counts = texts.flatMap(::tokenize).groupingBy { it }.eachCount()
        tokens = counts.keys.sortedWith(compareByDescending<String> { counts.getValue(it) }.thenBy { it })
        indices = tokens.withIndex().associate { (index, token) -> token to index }
    }

    fun encode(text: String): List<Int> = tokenize(text).map(indices::getValue)

    private companion object {
        val TOKEN = Regex("""\p{L}+ ?|.""", RegexOption.DOT_MATCHES_ALL)

        fun tokenize(text: String): List<String> = TOKEN.findAll(text).map { it.value }.toList()
    }
}

private class Output : ByteArrayOutputStream(1 shl 24) {
    fun weights(weights: Weights): Int {
        val offset = size()
        val bytes = ByteBuffer.allocate(6 + 5 * weights.terms.size)
        bytes.putShort((weights.bias * Format.SCALE).roundToInt().toShort())
        bytes.putInt(weights.terms.size)
        for ((hash, value) in weights.terms.toSortedMap()) {
            bytes.putInt(hash).put((value * Format.SCALE).roundToInt().coerceIn(-127, 127).toByte())
        }
        write(bytes.array())
        return offset
    }

    fun ints(values: IntArray) {
        val buffer = ByteBuffer.allocate(4 * values.size)
        values.forEach(buffer::putInt)
        write(buffer.array())
    }

    fun text(codebook: Codebook, value: String) {
        val tokens = codebook.encode(value)
        varint(tokens.size)
        tokens.forEach(::varint)
    }

    fun varint(value: Int) {
        var rest = value
        while (rest >= 0x80) {
            write((rest and 0x7F) or 0x80)
            rest = rest ushr 7
        }
        write(rest)
    }

    fun string(value: String) {
        val bytes = value.toByteArray(Charsets.UTF_8)
        varint(bytes.size)
        write(bytes)
    }
}
