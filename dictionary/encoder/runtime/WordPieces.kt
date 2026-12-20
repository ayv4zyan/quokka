package app.quokka.dictionary

import java.text.Normalizer
import java.util.Locale

internal class Window(val ids: LongArray, val start: Int, val end: Int)

/** Uncased WordPiece. Tokenize the exact selected span separately so a
 * second occurrence of the same word cannot steal the target position. */
internal class WordPieces(vocab: String) {
    private val index = vocab.lineSequence().withIndex().associate { it.value to it.index.toLong() }
    private val basic = Regex("""[\p{L}\p{N}]+|[^\s\p{Z}\p{C}]""")
    private val accents = Regex("""\p{Mn}+""")

    init {
        require(index["[CLS]"] == 101L && index["[SEP]"] == 102L && index["[UNK]"] == 100L)
    }

    private fun pieces(text: String): List<Long> = buildList {
        val cleaned = Normalizer.normalize(text.lowercase(Locale.ROOT), Normalizer.Form.NFD).replace(accents, "")
        for (item in basic.findAll(cleaned)) {
            val word = item.value
            val initial = size
            var start = 0
            while (start < word.length) {
                var end = if (word.length > 100) 0 else word.length
                var id: Long? = null
                while (end > start) {
                    val part = word.substring(start, end)
                    id = index[if (start == 0) part else "##$part"]
                    if (id != null) break
                    end--
                }
                if (id == null) {
                    while (size > initial) removeAt(lastIndex)
                    add(100L)
                    break
                }
                add(id)
                start = end
            }
        }
    }

    // Repeated words can refer to different things in one sentence. When both
    // occurrences have modifiers, keep the words nearest the selected occurrence.
    private fun local(text: String, selection: String, before: Boolean): String {
        if (!text.contains(selection, ignoreCase = true)) return text
        val words = basic.findAll(text).filter { it.value.first().isLetterOrDigit() }.toList()
        val near = if (before) words.asReversed() else words
        val distance = near.indexOfFirst { it.value.equals(selection, ignoreCase = true) }
        if (distance < 2) return text
        val edge = near[(distance - 1) / 2].range
        return if (before) text.substring(edge.first) else text.substring(0, edge.last + 1)
    }

    fun window(context: WordContext, selection: String): Window? {
        val left = pieces(local(context.before, selection, before = true))
        val target = pieces(selection)
        val right = pieces(local(context.after, selection, before = false))
        if (target.size !in 1..46 || left.isEmpty() && right.isEmpty()) return null
        val words = left + target + right
        val base = (left.size - (46 - target.size + 1) / 2).coerceIn(0, (words.size - 46).coerceAtLeast(0))
        val ids = LongArray(minOf(46, words.size) + 2)
        ids[0] = 101
        ids[ids.lastIndex] = 102
        for (i in 1 until ids.lastIndex) ids[i] = words[base + i - 1]
        val start = left.size - base + 1
        return Window(ids, start, start + target.size)
    }
}
