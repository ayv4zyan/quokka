package app.quokka.dictionary

/** WordNet morphy's detachment rules: the inflectional endings it strips, per part of speech. */
internal object Morphy {
    private val NOUN = listOf("s" to "", "ses" to "s", "xes" to "x", "zes" to "z", "ches" to "ch", "shes" to "sh", "men" to "man", "ies" to "y")
    private val VERB = listOf("s" to "", "ies" to "y", "es" to "e", "es" to "", "ed" to "e", "ed" to "", "ing" to "e", "ing" to "")
    private val ADJECTIVE = listOf("er" to "", "est" to "", "er" to "e", "est" to "e")

    /** Candidate base forms of [word]. The caller keeps the ones the dictionary has. */
    fun bases(word: String, partOfSpeech: PartOfSpeech): List<String> {
        val rules = when (partOfSpeech) {
            PartOfSpeech.NOUN -> if (word.length <= 2 || word.endsWith("ss", ignoreCase = true)) return emptyList() else NOUN
            PartOfSpeech.VERB -> VERB
            PartOfSpeech.ADJECTIVE -> ADJECTIVE
            PartOfSpeech.ADVERB -> return emptyList()
        }
        return rules.mapNotNull { (ending, replacement) ->
            if (word.length > ending.length && word.endsWith(ending, ignoreCase = true)) word.dropLast(ending.length) + replacement else null
        }.distinct()
    }
}
