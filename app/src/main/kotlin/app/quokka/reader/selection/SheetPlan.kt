package app.quokka.reader.selection

import app.quokka.dictionary.DictionaryEntry
import app.quokka.dictionary.Sense
import java.util.Locale

/**
 * The senses a definition shows before the reader asks for more: the first sense of each part of
 * speech, so "temper" shows the mood as well as the metalwork, then more of the first part of
 * speech, [count] in all.
 */
fun DictionaryEntry.compactSenses(count: Int = 3): List<Sense> {
    val groups = senses.groupBy { it.partOfSpeech }.values.toList()
    val fromFirst = (count - (groups.size - 1)).coerceAtLeast(1)
    return (groups.first().take(fromFirst) + groups.drop(1).map { it.first() }).take(count)
}

/** What the reader can do with a selection. */
enum class Action { TRANSLATE, HIGHLIGHT, REMOVE_HIGHLIGHT, COPY, SHARE }

/** Whether the selection sheet looks the selection up in the English dictionary. */
enum class LookUp {
    /** Not English, or longer than a phrase: no definition is attempted. */
    NEVER,

    /** A few words, which may be a phrase like "ice cream": its definition shows only if the dictionary has one. */
    PHRASE,

    /** One English word: its definition comes first, or one line saying the dictionary doesn't have it. */
    WORD,
}

/** What the selection sheet offers for one selection, the reader's most likely wish first. */
data class SheetPlan(val lookUp: LookUp, val actions: List<Action>) {
    companion object {
        /** Selections up to this many words may be a dictionary phrase. */
        const val PHRASE_WORDS = 4

        /**
         * A word is looked up; a passage is kept or passed on. Text in another language than the
         * phone's leads with Translate. [language] is the selection's BCP 47 tag, null when the book
         * doesn't say, which reads as English. [highlighted] offers to remove the highlight instead
         * of adding one. [canTranslate] is false when no app on the phone translates, and
         * [canHighlight] is false for text outside the reading stream, such as a note in a sheet.
         */
        fun of(words: Int, language: String?, phone: Locale, highlighted: Boolean, canTranslate: Boolean, canHighlight: Boolean = true): SheetPlan {
            val spoken = language?.let { Locale.forLanguageTag(it).language }
            val lookUp = when {
                spoken != null && spoken != ENGLISH -> LookUp.NEVER
                words == 1 -> LookUp.WORD
                words in 2..PHRASE_WORDS -> LookUp.PHRASE
                else -> LookUp.NEVER
            }
            val keep = listOfNotNull(
                if (!canHighlight) null else if (highlighted) Action.REMOVE_HIGHLIGHT else Action.HIGHLIGHT,
                Action.COPY,
                Action.SHARE,
            )
            val actions = when {
                !canTranslate -> keep
                spoken != null && spoken != phone.language -> listOf(Action.TRANSLATE) + keep
                else -> keep + Action.TRANSLATE
            }
            return SheetPlan(lookUp, actions)
        }

        private const val ENGLISH = "en"
    }
}
