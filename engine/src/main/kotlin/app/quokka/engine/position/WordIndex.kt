package app.quokka.engine.position

import app.quokka.engine.text.TextStats

/**
 * The reading stream measured in words. A word count doesn't depend on font, text size or screen,
 * so it measures progress through the book exactly, and reading time with it.
 */
class WordIndex(private val stream: ReadingStream) {
    /** A word-based pace is unsuitable if the reading stream also counts individual characters. */
    var countsCharacters = false
        private set

    /** Words before each stream block; the last entry is the count for the whole stream. */
    private val before = IntArray(stream.size + 1).also { before ->
        var count = 0
        for (i in 0 until stream.size) {
            val text = stream.block(i).plainText()
            TextStats.scan(text, 0, text.length) { _, character ->
                if (character) countsCharacters = true
                count++
                true
            }
            before[i + 1] = count
        }
    }

    val total: Int get() = before[stream.size]

    /** Words that start before character [offset] of stream block [index]; [index] may be the stream's size, its end. */
    fun before(index: Int, offset: Int = 0): Int {
        if (index >= stream.size || offset <= 0) return before[index.coerceIn(0, stream.size)]
        val text = stream.block(index).plainText()
        return before[index] + TextStats.wordCount(text, 0, offset.coerceAtMost(text.length))
    }

    /** Words before [position], a place in the stream. */
    fun before(position: Position): Int {
        val index = stream.indexOf(position.chapter, position.block) ?: return before[stream.indexAtOrAfter(position)]
        return before(index, position.offset)
    }

    /** Where word [word] starts, counting from zero. Words outside the book land on its first or last word. */
    fun start(word: Int): Position {
        if (total == 0) return stream.position(0)
        val target = word.coerceIn(0, total - 1)
        // The block holding the word: the last one with at most [target] words before it. Blocks
        // without words share their count with the block after them, so this skips them.
        var low = 0
        var high = stream.size - 1
        while (low < high) {
            val mid = (low + high + 1) ushr 1
            if (before[mid] <= target) low = mid else high = mid - 1
        }
        return stream.position(low, TextStats.wordStart(stream.block(low).plainText(), target - before[low]))
    }
}
