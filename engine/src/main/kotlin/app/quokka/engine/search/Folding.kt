package app.quokka.engine.search

import java.text.Normalizer
import java.util.Locale

/**
 * How search compares text: it forgives what a reader doesn't type. Folded text is lower case and
 * without accents, spells out ligatures, reads typographic quotes and apostrophes as straight ones,
 * has every run of whitespace as one space, and drops soft hyphens and zero-width characters.
 *
 * The book's text and the reader's query fold the same way, so they compare character for character.
 */
internal object Folding {
    /**
     * Appends [text] folded to [out], with no space at its start. When [sources] is given, it gets,
     * for each character appended, the index in [text] of the character it came from.
     */
    fun fold(text: String, out: StringBuilder, sources: IntList? = null) {
        val begin = out.length
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c < '\u0080') {
                // ASCII, nearly all of most books: only letter case and whitespace change.
                when {
                    c <= ' ' -> space(out, begin, sources, i)
                    c in 'A'..'Z' -> append(out, sources, c + 32, i)
                    else -> append(out, sources, c, i)
                }
                i++
                continue
            }
            val codePoint = text.codePointAt(i)
            when {
                isSpace(codePoint) -> space(out, begin, sources, i)
                isIgnored(codePoint) -> Unit
                else -> {
                    val folded = of(codePoint)
                    for (f in folded) if (f == ' ') space(out, begin, sources, i) else append(out, sources, f, i)
                }
            }
            i += Character.charCount(codePoint)
        }
    }

    /** [text] folded, without a space at its end either. */
    fun fold(text: String): String = StringBuilder(text.length).also { fold(text, it) }.trimEnd().toString()

    /**
     * Where a match whose last folded character came from [text]'s character at [last] ends in
     * [text]: after that character and the accents that belong to it, which folding dropped.
     */
    fun endAfter(text: String, last: Int): Int {
        var end = last + Character.charCount(text.codePointAt(last))
        while (end < text.length && text.codePointAt(end).let { isDiacritic(it) || isVariationSelector(it) }) end += Character.charCount(text.codePointAt(end))
        return end
    }

    private fun append(out: StringBuilder, sources: IntList?, c: Char, source: Int) {
        out.append(c)
        sources?.add(source)
    }

    /** One space for a run of whitespace, and none at the start. */
    private fun space(out: StringBuilder, begin: Int, sources: IntList?, source: Int) {
        if (out.length > begin && out[out.length - 1] != ' ') append(out, sources, ' ', source)
    }

    /** What each character of the Basic Multilingual Plane folds to, filled in as characters are met. Any thread may fill it: every thread computes the same strings. */
    private val cache = arrayOfNulls<String>(0x10000)

    private fun of(codePoint: Int): String {
        if (codePoint >= cache.size) return compute(codePoint)
        return cache[codePoint] ?: compute(codePoint).also { cache[codePoint] = it }
    }

    private fun compute(codePoint: Int): String {
        SPECIAL[codePoint]?.let { return it }
        // Compatibility decomposition splits accents from letters and spells out ligatures, the long s and full-width forms.
        val decomposed = Normalizer.normalize(String(Character.toChars(codePoint)), Normalizer.Form.NFKD)
        // Lower case can bring a dot back ("İ" becomes "i" and a combining dot), so marks go after it too.
        return withoutDiacritics(withoutDiacritics(decomposed).lowercase(Locale.ROOT)).map { SPECIAL[it.code]?.singleOrNull() ?: it }.joinToString("")
    }

    private fun withoutDiacritics(text: String): String {
        val out = StringBuilder(text.length)
        text.codePoints().forEach { if (!isDiacritic(it) && !isVariationSelector(it)) out.appendCodePoint(it) }
        return out.toString()
    }

    private fun isSpace(codePoint: Int) =
        Character.isWhitespace(codePoint) || Character.isSpaceChar(codePoint) || codePoint == OBJECT_REPLACEMENT

    /** Characters nobody types: soft hyphens, zero-width spaces and joiners, direction marks and variation selectors. */
    private fun isIgnored(codePoint: Int) =
        Character.getType(codePoint) == Character.FORMAT.toInt() || isVariationSelector(codePoint) || isDiacritic(codePoint)

    private fun isVariationSelector(codePoint: Int) = codePoint in 0xFE00..0xFE0F || codePoint in 0xE0100..0xE01EF

    /**
     * Accents a reader leaves out: the combining marks of Latin, Greek and Cyrillic, and the vowel
     * points of Hebrew and Arabic. Marks that change a letter in other scripts, such as Japanese
     * voicing marks and Indic vowel signs, stay.
     */
    private fun isDiacritic(codePoint: Int) = Character.getType(codePoint) == Character.NON_SPACING_MARK.toInt() && DIACRITICS.any { codePoint in it }

    private val DIACRITICS = arrayOf(
        0x0300..0x036F, 0x1AB0..0x1AFF, 0x1DC0..0x1DFF, 0x20D0..0x20FF, 0xFE20..0xFE2F,
        0x0591..0x05C7,
        0x0610..0x061A, 0x064B..0x065F, 0x0670..0x0670,
    )

    private const val OBJECT_REPLACEMENT = 0xFFFC

    /** Characters that fold to something decomposition doesn't give. */
    private val SPECIAL: Map<Int, String> = buildMap {
        // Typographic apostrophes and quotes are typed straight.
        for (c in "\u2018\u2019\u201A\u201B\u2032\u2035\u02BC\u00B4\u2039\u203A") put(c.code, "'")
        for (c in "\u201C\u201D\u201E\u201F\u2033\u2036\u00AB\u00BB") put(c.code, "\"")
        // Hyphens and the minus sign are typed as the hyphen-minus.
        for (c in "\u2010\u2011\u2212") put(c.code, "-")
        // Letters that decomposition leaves whole, as readers type them.
        put('æ'.code, "ae"); put('Æ'.code, "ae")
        put('œ'.code, "oe"); put('Œ'.code, "oe")
        put('ø'.code, "o"); put('Ø'.code, "o")
        put('ł'.code, "l"); put('Ł'.code, "l")
        put('đ'.code, "d"); put('Đ'.code, "d")
        put('ß'.code, "ss"); put('ẞ'.code, "ss")
        put('ı'.code, "i")
        // Greek's word-final sigma is the same letter as sigma.
        put('ς'.code, "σ")
        // Russian's й is its own letter, not и with an accent.
        put('й'.code, "й"); put('Й'.code, "й")
    }
}

/** A growable list of ints, without boxing. */
internal class IntList(capacity: Int = 16) {
    private var values = IntArray(capacity)

    var size = 0
        private set

    fun add(value: Int) {
        if (size == values.size) values = values.copyOf(size * 2)
        values[size++] = value
    }

    operator fun get(index: Int) = values[index]

    fun clear() {
        size = 0
    }

    fun toArray(): IntArray = values.copyOf(size)
}
