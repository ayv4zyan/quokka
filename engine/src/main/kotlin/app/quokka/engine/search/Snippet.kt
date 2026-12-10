package app.quokka.engine.search

/**
 * A short piece of text around a match, as a list of results shows it: [text], with the match at
 * characters [start] until [end]. It starts and ends at whole words, with an ellipsis where it cuts
 * the text, and reads as one line: line breaks are spaces, and soft hyphens are gone.
 */
class Snippet(val text: String, val start: Int, val end: Int) {
    companion object {
        /** Characters kept before the match, so it shows near the start of the snippet's first line. */
        const val BEFORE = 40

        /** Characters the whole snippet holds at most, about three lines of a phone's list. */
        const val LENGTH = 150

        private const val ELLIPSIS = '\u2026'

        /** The snippet for characters [start] until [end] of [text]. */
        fun around(text: String, start: Int, end: Int): Snippet {
            var from = (start - BEFORE).coerceAtLeast(0)
            if (from > 0) {
                // Starts at the next word, unless the match is that word.
                val space = text.indexOfFirst(from, start) { it.isWhitespace() }
                from = if (space < 0) start else space + 1
            }
            var to = (from + LENGTH).coerceAtLeast(end).coerceAtMost(text.length)
            if (to < text.length) {
                val space = text.lastIndexOfIn(end, to) { it.isWhitespace() }
                if (space >= 0) to = space
            }
            val out = StringBuilder()
            if (from > 0) out.append(ELLIPSIS)
            clean(text, from, start, out)
            val matchStart = out.length
            clean(text, start, end, out)
            val matchEnd = out.length
            clean(text, end, to, out)
            while (out.length > matchEnd && out.last().isWhitespace()) out.setLength(out.length - 1)
            if (to < text.length) out.append(ELLIPSIS)
            return Snippet(out.toString(), matchStart, matchEnd)
        }

        /** Appends [text] from [from] until [to] as one line: whitespace runs are one space, and invisible characters go. */
        private fun clean(text: String, from: Int, to: Int, out: StringBuilder) {
            for (i in from until to) {
                val c = text[i]
                when {
                    c.isWhitespace() || c == '\u00A0' -> if (out.isNotEmpty() && !out.last().isWhitespace() && out.last() != ELLIPSIS) out.append(' ')
                    Character.getType(c) == Character.FORMAT.toInt() || c == '\uFFFC' -> Unit
                    else -> out.append(c)
                }
            }
        }

        private inline fun String.indexOfFirst(from: Int, to: Int, predicate: (Char) -> Boolean): Int {
            for (i in from until to) if (predicate(this[i])) return i
            return -1
        }

        private inline fun String.lastIndexOfIn(from: Int, to: Int, predicate: (Char) -> Boolean): Int {
            for (i in to - 1 downTo from) if (predicate(this[i])) return i
            return -1
        }
    }
}
