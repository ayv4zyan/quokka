package app.quokka.reader.selection

import java.text.BreakIterator
import java.util.Locale

/** Characters [start] up to [end] of a block's text. */
data class Word(val start: Int, val end: Int)

/**
 * The words of one block's text, as the platform's word breaker for the block's language finds
 * them. Spaces and punctuation are never part of a word, and each of [wholes] is one, whatever is in it.
 */
class Words(private val text: String, locale: Locale, private val wholes: List<Word> = emptyList()) {
    private val breaker = BreakIterator.getWordInstance(locale).also { it.setText(text) }

    /**
     * The word a finger at [offset] means: the word on either side of it, or when the finger is on
     * punctuation, the word that punctuation clings to. The search stays inside the line from
     * [lineStart] to [lineEnd] and never crosses a space, so a press on an empty margin selects nothing.
     */
    fun at(offset: Int, lineStart: Int = 0, lineEnd: Int = text.length): Word? {
        if (offset < lineEnd) segment(offset)?.takeIf(::isWord)?.let { return it }
        if (offset > lineStart) segment(offset - 1)?.takeIf(::isWord)?.let { return it }
        val before = nearest(offset, lineStart, lineEnd, forward = false)
        val after = nearest(offset, lineStart, lineEnd, forward = true)
        return when {
            before == null -> after
            after == null -> before
            after.start - offset < offset - before.end -> after
            else -> before
        }
    }

    /** Where a selection starting at [offset] starts: at the nearer edge of a word it cuts, and never on a space. */
    fun snapStart(offset: Int): Int {
        var at = toWordEdge(offset, tieToEnd = false)
        while (at < text.length && text[at].isWhitespace()) at++
        return at
    }

    /** Where a selection ending at [offset] ends: at the nearer edge of a word it cuts, and never after a space. */
    fun snapEnd(offset: Int): Int {
        var at = toWordEdge(offset, tieToEnd = true)
        while (at > 0 && text[at - 1].isWhitespace()) at--
        return at
    }

    /** How many words lie between [start] and [end]. */
    fun count(start: Int = 0, end: Int = text.length): Int {
        var words = 0
        var from = breaker.first()
        var to = breaker.next()
        while (to != BreakIterator.DONE && from < end) {
            if (to > start && isWord(Word(maxOf(from, start), minOf(to, end)))) words++
            from = to
            to = breaker.next()
        }
        return words
    }

    /** The segment of text between two word boundaries that holds character [index]. */
    private fun segment(index: Int): Word? {
        if (index !in text.indices) return null
        whole(index)?.let { return it }
        val start = if (breaker.isBoundary(index)) index else breaker.preceding(index)
        return Word(start, breaker.following(index))
    }

    /** The first word from [offset] in one direction, across punctuation but not across a space or the line's ends. */
    private fun nearest(offset: Int, lineStart: Int, lineEnd: Int, forward: Boolean): Word? {
        var at = offset
        while (if (forward) at < lineEnd else at > lineStart) {
            val segment = segment(if (forward) at else at - 1) ?: return null
            if (isWord(segment)) return segment
            if ((segment.start until segment.end).any { text[it].isWhitespace() }) return null
            at = if (forward) segment.end else segment.start
        }
        return null
    }

    /** [offset], or the nearer edge of the word it falls inside; a tie goes to the end when [tieToEnd]. */
    private fun toWordEdge(offset: Int, tieToEnd: Boolean): Int {
        if (offset <= 0 || offset >= text.length) return offset
        val whole = whole(offset)
        if (whole?.start == offset || whole == null && breaker.isBoundary(offset)) return offset
        val start = whole?.start ?: breaker.preceding(offset)
        val end = whole?.end ?: breaker.following(offset)
        if (!isWord(Word(start, end))) return offset
        val toStart = offset - start
        val toEnd = end - offset
        return when {
            toStart < toEnd -> start
            toEnd < toStart -> end
            tieToEnd -> end
            else -> start
        }
    }

    private fun whole(index: Int) = wholes.firstOrNull { index >= it.start && index < it.end }

    private fun isWord(word: Word): Boolean {
        if (word in wholes) return true
        var i = word.start
        while (i < word.end) {
            val codePoint = text.codePointAt(i)
            if (Character.isLetterOrDigit(codePoint)) return true
            i += Character.charCount(codePoint)
        }
        return false
    }
}
