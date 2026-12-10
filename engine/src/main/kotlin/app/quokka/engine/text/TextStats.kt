package app.quokka.engine.text

/** Word counts for reading-time estimates ("6 min left in chapter"). */
object TextStats {
    /**
     * How fast Quokka assumes people read: 230 words a minute, a common average for adults reading
     * prose silently on a screen. One constant for everyone, because a speed setting is a decision
     * we didn't make, and time left only needs to be about right.
     */
    const val WORDS_PER_MINUTE = 230

    /** Minutes it takes to read [words] words, rounded up, so anything left to read takes at least a minute. */
    fun minutes(words: Int): Int = if (words <= 0) 0 else (words + WORDS_PER_MINUTE - 1) / WORDS_PER_MINUTE

    /**
     * Counts the words that start between [start] and [end] in [text]. Scripts written without
     * spaces (Chinese, Japanese, Thai) count each character as a word, which matches how their
     * reading speed is usually measured.
     */
    fun wordCount(text: CharSequence, start: Int = 0, end: Int = text.length): Int {
        var count = 0
        scan(text, start, end) {
            count++
            true
        }
        return count
    }

    /** Where word [n] of [text] starts, counting from zero; the text's length when it has no word [n]. */
    fun wordStart(text: CharSequence, n: Int): Int {
        var seen = 0
        var found = text.length
        scan(text, 0, text.length) { offset ->
            if (seen++ == n) {
                found = offset
                false
            } else {
                true
            }
        }
        return found
    }

    /** Calls [wordStarts] with the offset of each word that starts between [start] and [end], until it returns false. */
    private inline fun scan(text: CharSequence, start: Int, end: Int, wordStarts: (Int) -> Boolean) {
        var inWord = false
        var i = start
        while (i < end) {
            val codePoint = Character.codePointAt(text, i)
            when {
                isUnspaced(codePoint) -> {
                    if (!wordStarts(i)) return
                    inWord = false
                }
                Character.isLetterOrDigit(codePoint) -> {
                    if (!inWord && !wordStarts(i)) return
                    inWord = true
                }
                Character.isWhitespace(codePoint) || Character.isSpaceChar(codePoint) -> inWord = false
            }
            i += Character.charCount(codePoint)
        }
    }

    /**
     * Whether [codePoint] is in a script written without spaces between words. Every such script
     * starts at Thai (U+0E00) or later, so most letters skip the script lookup.
     */
    internal fun isUnspaced(codePoint: Int): Boolean = codePoint >= 0x0E00 && when (Character.UnicodeScript.of(codePoint)) {
        Character.UnicodeScript.HAN,
        Character.UnicodeScript.HIRAGANA,
        Character.UnicodeScript.KATAKANA,
        Character.UnicodeScript.THAI,
        Character.UnicodeScript.LAO,
        Character.UnicodeScript.KHMER,
        Character.UnicodeScript.MYANMAR,
        -> true
        else -> false
    }
}
