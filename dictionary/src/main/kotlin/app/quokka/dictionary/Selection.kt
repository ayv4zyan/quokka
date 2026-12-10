package app.quokka.dictionary

import java.text.Normalizer

/**
 * Text selected in a book, cleaned of typography, with the spellings to try for it.
 *
 * [spellings] runs from the most literal reading to the loosest: the text as selected, then with
 * a kept abbreviation period or leading apostrophe, then without a possessive, then with other
 * word separators, then without diacritics.
 */
internal class Selection private constructor(val text: String, val spellings: List<String>) {
    companion object {
        private const val APOSTROPHES = "’‘ʼ′`´"
        private const val HYPHENS = "‐‑"

        fun parse(raw: String): Selection? {
            val cleaned = clean(raw)
            val start = cleaned.indexOfFirst { it.isLetterOrDigit() }
            if (start < 0) return null
            val end = cleaned.indexOfLast { it.isLetterOrDigit() } + 1
            val text = cleaned.substring(start, end)
            val readings = buildList {
                add(text)
                if (cleaned.getOrNull(end) == '.') add("$text.")
                if (cleaned.getOrNull(start - 1) == '\'') add("'$text")
                if (text.length > 2 && text.endsWith("'s", ignoreCase = true)) add(text.dropLast(2))
            }
            val spellings = LinkedHashSet<String>()
            for (reading in readings) spellings += separated(reading)
            for (spelling in spellings.toList()) spellings += folded(spelling)
            return Selection(text, spellings.toList())
        }

        /** One apostrophe, one hyphen and single spaces; no soft hyphens, zero-width characters or compatibility forms. */
        private fun clean(raw: String): String {
            val mapped = buildString(raw.length) {
                for (c in raw) {
                    when {
                        c.category == CharCategory.FORMAT -> {}
                        c in APOSTROPHES -> append('\'')
                        c in HYPHENS -> append('-')
                        else -> append(c)
                    }
                }
            }
            val normalized = Normalizer.normalize(mapped, Normalizer.Form.NFKC)
            return buildString(normalized.length) {
                for (c in normalized) {
                    if (!c.isWhitespace()) append(c) else if (isNotEmpty() && last() != ' ') append(' ')
                }
            }.trimEnd()
        }

        /** "ice-cream", "ice cream" and "icecream" name the same thing; "to-day" is "today". */
        private fun separated(text: String): List<String> =
            if (text.none { it == ' ' || it == '-' }) listOf(text)
            else listOf(text, text.replace('-', ' '), text.replace(' ', '-'), text.filterNot { it == ' ' || it == '-' })

        /** "café" is "cafe", "rôle" is "role" and "encyclopædia" is "encyclopaedia". */
        private fun folded(text: String): String {
            val stripped = buildString(text.length) {
                for (c in Normalizer.normalize(text, Normalizer.Form.NFD)) {
                    when (c) {
                        'æ' -> append("ae")
                        'Æ' -> append("Ae")
                        'œ' -> append("oe")
                        'Œ' -> append("Oe")
                        else -> if (c.category != CharCategory.NON_SPACING_MARK) append(c)
                    }
                }
            }
            return Normalizer.normalize(stripped, Normalizer.Form.NFC)
        }
    }
}
