package app.quokka.engine.text

/** Word counts for reading-time estimates ("6 min left in chapter"). */
object TextStats {
    /**
     * Counts words. Scripts written without spaces (Chinese, Japanese, Thai) count each
     * character as a word, which matches how their reading speed is usually measured.
     */
    fun wordCount(text: String): Int {
        var count = 0
        var inWord = false
        var i = 0
        while (i < text.length) {
            val codePoint = text.codePointAt(i)
            when {
                isUnspaced(codePoint) -> {
                    count++
                    inWord = false
                }
                Character.isLetterOrDigit(codePoint) -> {
                    if (!inWord) count++
                    inWord = true
                }
                Character.isWhitespace(codePoint) || Character.isSpaceChar(codePoint) -> inWord = false
            }
            i += Character.charCount(codePoint)
        }
        return count
    }

    private fun isUnspaced(codePoint: Int): Boolean = when (Character.UnicodeScript.of(codePoint)) {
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
