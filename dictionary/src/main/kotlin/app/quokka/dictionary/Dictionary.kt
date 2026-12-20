package app.quokka.dictionary

import java.nio.ByteBuffer
import java.nio.ByteOrder

internal enum class Ranking { SPARSE, MASKED, SEMANTIC, CALIBRATED, HYBRID, SENTENCE }

enum class PartOfSpeech { NOUN, VERB, ADJECTIVE, ADVERB }

data class Sense(
    val partOfSpeech: PartOfSpeech,
    val definition: String,
    val examples: List<String>,
    val synonyms: List<String>,
    internal val clues: Int = 0,
    internal val usage: Int = 0,
)

/** A headword and its senses, grouped by part of speech, in WordNet's order unless context favors a sense. */
data class DictionaryEntry(
    val headword: String,
    val senses: List<Sense>,
    internal val suggestions: List<Sense> = emptyList(),
) {
    /** Without a confident context, reserve a place for each part of speech. */
    fun compactSenses(): List<Sense> {
        if (suggestions.isNotEmpty()) return suggestions
        val groups = senses.groupBy { it.partOfSpeech }.values.toList()
        val fromFirst = (COMPACT_SIZE - (groups.size - 1)).coerceAtLeast(1)
        return (groups.first().take(fromFirst) + groups.drop(1).map { it.first() }).take(COMPACT_SIZE)
    }

    internal companion object {
        const val COMPACT_SIZE = 3
    }
}

/** What a selection means. [entries] is never empty and starts with the headword the reader most likely meant. */
data class Lookup(val query: String, val entries: List<DictionaryEntry>, val strongMatch: Boolean = false)

/**
 * The offline English dictionary, read in place from the compiled file (see [Format]).
 *
 * Construction reads only the header, so [data] can be a memory-mapped file. Lookups never
 * change the buffer, so one instance serves any number of threads.
 */
class Dictionary internal constructor(data: ByteBuffer, private val contextual: ((Lookup, WordContext) -> Lookup)?) {
    constructor(data: ByteBuffer) : this(data, null)

    private val buffer: ByteBuffer = data.slice().order(ByteOrder.BIG_ENDIAN)
    private val model = ContextModel(buffer)
    private val keyCount: Int
    private val keyTable: Int
    private val tokenTable: Int

    init {
        require(buffer.capacity() >= Format.HEADER_SIZE && buffer.getInt(0) == Format.MAGIC) { "Not a Quokka dictionary" }
        val version = buffer.getInt(4)
        require(version == Format.VERSION) { "Dictionary format $version, expected ${Format.VERSION}" }
        keyCount = buffer.getInt(8)
        keyTable = buffer.getInt(12)
        tokenTable = buffer.getInt(16)
    }

    /**
     * Looks up a selection from a book: one word, a hyphenated word or a phrase, with any
     * surrounding punctuation, possessive, case or inflection. For a single word, [context] can
     * bring the most likely meaning to the front. Returns null when nothing matches.
     */
    fun lookup(selection: String, context: WordContext? = null): Lookup? {
        val parsed = Selection.parse(selection) ?: return null
        for (spelling in parsed.spellings) {
            val entries = entries(spelling)
            if (entries.isNotEmpty()) {
                val lookup = Lookup(parsed.text, entries)
                if (context == null) return lookup
                if (contextual != null) return contextual(lookup, context)
                // A possessive can be part of a real headword. Strip it for scoring only
                // when the dictionary actually had to fall back to the base spelling.
                if (parsed.text.endsWith("'s", ignoreCase = true) && spelling == parsed.text.dropLast(2)) {
                    return rank(Lookup(spelling, entries), context, Ranking.SENTENCE).copy(query = parsed.text)
                }
                return rank(lookup, context, Ranking.SENTENCE)
            }
        }
        return null
    }

    /** Lets the benchmark score the same candidates with and without the neural model. */
    internal fun rank(lookup: Lookup, context: WordContext, ranking: Ranking): Lookup =
        context.forSelection().rank(lookup, model, ranking) { word -> record(word)?.inflections.orEmpty().map { it.base } }

    /**
     * Exact headwords first. Then the base forms morphy finds, each limited to the parts of
     * speech it inflects, the base with the most senses first ("does" is "do" before "doe").
     *
     * A word that is also a form of a common verb usually means the verb in a book: "saw" is "see"
     * before the tool, "running" is "run" before the adjective. That verb leads when it is chiefly
     * a verb and has more senses than the word's own entries. "Glasses" stays the spectacles,
     * because "glass" is chiefly a noun, and "ground" stays the ground, because it has more senses
     * than "grind".
     */
    private fun entries(text: String): List<DictionaryEntry> {
        val exact = headwords(text)
        val inflected = LinkedHashMap<Int, Int>()
        for (token in tokens(text)) {
            val word = text.substring(token)
            val irregular = record(word)?.inflections.orEmpty()
            for (partOfSpeech in PartOfSpeech.entries) {
                for (base in baseForms(word, partOfSpeech, irregular)) {
                    for (headword in headwords(text.replaceRange(token, base))) {
                        if (headword.mask and partOfSpeech.bit != 0) inflected.merge(headword.offset, partOfSpeech.bit, Int::or)
                    }
                }
            }
        }
        exact.forEach { inflected.remove(it.offset) }
        val own = exact.map { entry(it.offset, ALL) }
        val bases = inflected.map { (offset, mask) -> entry(offset, mask) }.sortedByDescending { it.senses.size }
        val ownSenses = own.sumOf { it.senses.size }
        val verb = bases.firstOrNull { base ->
            val verbSenses = base.senses.count { it.partOfSpeech == PartOfSpeech.VERB }
            verbSenses > base.senses.size - verbSenses && verbSenses > ownSenses
        }
        return if (verb == null || own.isEmpty()) own + bases else listOf(verb) + own + (bases - verb)
    }

    /** WordNet's morphy: a listed irregular form wins, otherwise the detachment rules apply. */
    private fun baseForms(word: String, partOfSpeech: PartOfSpeech, irregular: List<Inflection>): List<String> {
        val listed = irregular.filter { it.partOfSpeech == partOfSpeech }
        if (listed.isNotEmpty()) return listed.map { it.base }
        if (partOfSpeech == PartOfSpeech.NOUN && word.length > FUL.length && word.endsWith(FUL, ignoreCase = true)) {
            val stem = word.dropLast(FUL.length)
            return baseForms(stem, partOfSpeech, record(stem)?.inflections.orEmpty()).map { it + word.takeLast(FUL.length) }
        }
        return Morphy.bases(word, partOfSpeech)
    }

    /** Headwords that [text] spells, exact spelling first. */
    private fun headwords(text: String): List<Headword> =
        record(text)?.headwords.orEmpty().filter { spells(text, it.text) }.sortedBy { it.text != text }

    private fun entry(offset: Int, mask: Int): DictionaryEntry {
        val cursor = Cursor(offset)
        val headword = string(cursor.varint())
        val senses = ArrayList<Sense>()
        repeat(cursor.varint()) {
            val partOfSpeech = partOfSpeech(cursor.byte())
            repeat(cursor.varint()) {
                val synset = cursor.varint()
                val usage = cursor.varint()
                if (mask and partOfSpeech.bit != 0) senses += sense(partOfSpeech, synset, headword, usage)
            }
        }
        return DictionaryEntry(headword, senses)
    }

    private fun sense(partOfSpeech: PartOfSpeech, offset: Int, headword: String, usage: Int): Sense {
        val cursor = Cursor(offset)
        val definition = cursor.text()
        val examples = List(cursor.varint()) { cursor.text() }
        val synonyms = List(cursor.varint()) { string(cursor.varint()) }.filterNot { sameSpelling(it, headword) }
        return Sense(partOfSpeech, definition, examples, synonyms, cursor.position, usage)
    }

    private fun record(text: String): Record? {
        val offset = find(keyOf(text).toByteArray(Charsets.UTF_8))
        if (offset < 0) return null
        val cursor = Cursor(offset)
        cursor.varint()
        val headwords = List(cursor.varint()) {
            val start = cursor.position
            val written = string(cursor.varint())
            var mask = 0
            repeat(cursor.varint()) {
                mask = mask or partOfSpeech(cursor.byte()).bit
                repeat(cursor.varint()) {
                    cursor.varint() // synset
                    cursor.varint() // usage vector
                }
            }
            Headword(start, written, mask)
        }
        val inflections = List(cursor.varint()) { Inflection(partOfSpeech(cursor.byte()), string(cursor.varint())) }
        return Record(headwords, inflections)
    }

    /** Binary search of the key table. Returns the key record's offset, or -1. */
    private fun find(key: ByteArray): Int {
        var low = 0
        var high = keyCount - 1
        while (low <= high) {
            val middle = (low + high) ushr 1
            val record = buffer.getInt(keyTable + 4 * middle)
            val comparison = compare(Cursor(record).varint(), key)
            when {
                comparison < 0 -> low = middle + 1
                comparison > 0 -> high = middle - 1
                else -> return record
            }
        }
        return -1
    }

    private fun compare(stringOffset: Int, key: ByteArray): Int {
        val cursor = Cursor(stringOffset)
        val length = cursor.varint()
        for (i in 0 until minOf(length, key.size)) {
            val difference = cursor.byte() - (key[i].toInt() and 0xFF)
            if (difference != 0) return difference
        }
        return length - key.size
    }

    private fun string(offset: Int): String = Cursor(offset).string()

    private inner class Cursor(var position: Int) {
        fun byte(): Int = buffer.get(position++).toInt() and 0xFF

        fun varint(): Int {
            var result = 0
            var shift = 0
            while (true) {
                val byte = byte()
                result = result or ((byte and 0x7F) shl shift)
                if (byte < 0x80) return result
                shift += 7
            }
        }

        fun string(): String {
            val length = varint()
            val start = position
            position += length
            return String(ByteArray(length) { buffer.get(start + it) }, Charsets.UTF_8)
        }

        fun text(): String {
            val count = varint()
            val starts = IntArray(count)
            val ends = IntArray(count)
            var length = 0
            for (i in 0 until count) {
                val entry = tokenTable + 4 * varint()
                starts[i] = buffer.getInt(entry)
                ends[i] = buffer.getInt(entry + 4)
                length += ends[i] - starts[i]
            }
            val bytes = ByteArray(length)
            var at = 0
            for (i in 0 until count) {
                for (byte in starts[i] until ends[i]) bytes[at++] = buffer.get(byte)
            }
            return String(bytes, Charsets.UTF_8)
        }
    }

    private class Record(val headwords: List<Headword>, val inflections: List<Inflection>)

    private class Headword(val offset: Int, val text: String, val mask: Int)

    private class Inflection(val partOfSpeech: PartOfSpeech, val base: String)

    private companion object {
        const val FUL = "ful"
        val ALL = PartOfSpeech.entries.fold(0) { mask, partOfSpeech -> mask or partOfSpeech.bit }
        val PartOfSpeech.bit: Int get() = 1 shl ordinal

        /** Word ranges of a phrase, split at spaces and hyphens. */
        fun tokens(text: String): List<IntRange> {
            val ranges = ArrayList<IntRange>()
            var start = 0
            for (i in 0..text.length) {
                if (i == text.length || text[i] == ' ' || text[i] == '-') {
                    if (i > start) ranges += start until i
                    start = i + 1
                }
            }
            return ranges
        }

        /** The reader's text may capitalize more than the headword ("Running" is "running"), never less ("was" isn't "WA"). */
        fun spells(text: String, headword: String): Boolean =
            text.length != headword.length || headword.indices.all { !headword[it].isUpperCase() || text[it].isUpperCase() }

        /** Spellings that differ only in case, spaces or hyphens are the same word, not synonyms. */
        fun sameSpelling(a: String, b: String): Boolean {
            var i = 0
            var j = 0
            while (true) {
                while (i < a.length && (a[i] == ' ' || a[i] == '-')) i++
                while (j < b.length && (b[j] == ' ' || b[j] == '-')) j++
                if (i == a.length || j == b.length) return i == a.length && j == b.length
                if (a[i++].lowercaseChar() != b[j++].lowercaseChar()) return false
            }
        }
    }
}
