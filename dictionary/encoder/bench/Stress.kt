package app.quokka.dictionary

import app.quokka.dictionary.PartOfSpeech.NOUN
import app.quokka.dictionary.PartOfSpeech.VERB

private data class ChallengeCase(
    val category: String,
    val passage: String,
    val expectedPos: PartOfSpeech? = null,
    val expectedHeadword: String? = null,
    val expectedSub: String? = null,
    val forbiddenSub: String? = null,
)

internal fun stressCases(dict: Dictionary): Int {
    val cases = listOf(
        ChallengeCase("clue-bleed", "She obeyed the dress code before brushing a [bug] off her sleeve.", NOUN, forbiddenSub = "computer"),
        ChallengeCase("clue-bleed", "She put the [bat] back inside its leather bag after the ball rolled away.", NOUN, forbiddenSub = "mammal"),
        ChallengeCase("eval-parity", "They approved her mortgage . ”; The [bank] was nearby .", NOUN, expectedSub = "financial institution"),
        ChallengeCase("possessive-case", "He prayed for [God’s] mercy.", NOUN, expectedHeadword = "God"),
        ChallengeCase("quote-capital", "He asked, “[Polish] the brass lantern.”", VERB, expectedHeadword = "polish"),
        ChallengeCase("quote-capital", "She shouted, “[March] forward together!”", VERB, expectedHeadword = "march"),
        ChallengeCase("modified-noun-pos", "We cheered throughout the soccer [match].", NOUN),
        ChallengeCase("modified-noun-pos", "He paid a heavy parking [fine] to the city.", NOUN),
        ChallengeCase("polysemy", "The elephant lifted a log with its [trunk].", NOUN, expectedSub = "proboscis"),
        ChallengeCase("polysemy", "She packed two suitcases into the car [trunk].", NOUN, expectedSub = "compartment"),
        ChallengeCase("polysemy", "Bright sunlight made the [pupil] shrink.", NOUN, expectedSub = "eye"),
        ChallengeCase("polysemy", "The farmer herded the sheep back into the [pen].", NOUN, expectedSub = "enclosure"),
        ChallengeCase("polysemy", "A tall [palm] swayed above the sandy beach.", NOUN, expectedSub = "tree"),
        ChallengeCase("polysemy", "The duck dipped its yellow [bill] into the pond.", NOUN, expectedSub = "beak"),
        ChallengeCase("polysemy", "The waiter brought the dinner [bill] to our table.", NOUN, expectedSub = "money"),
        ChallengeCase("polysemy", "A gray [seal] balanced on the rocky coast.", NOUN, expectedSub = "mammal"),
        ChallengeCase("polysemy", "She weighed the flour on a kitchen [scale].", NOUN, expectedSub = "weigh"),
        ChallengeCase("polysemy", "A shiny silver [scale] flaked off the fish.", NOUN, expectedSub = "fish"),
        ChallengeCase("polysemy", "The pianist practiced a C-major [scale].", NOUN, expectedSub = "notes"),
        ChallengeCase("polysemy", "The ferry tied up at the wooden [dock].", NOUN, expectedSub = "landing"),
        ChallengeCase("polysemy", "He ate a sweet dried [date] after lunch.", NOUN, expectedSub = "fruit"),
        ChallengeCase("polysemy", "The devoted [fan] cheered from the stadium seats.", NOUN, expectedSub = "admirer"),
        ChallengeCase("polysemy", "Children played soccer in the back [yard].", NOUN, expectedSub = "ground"),
        ChallengeCase("polysemy", "She raised her glass to offer a [toast].", NOUN, expectedSub = "drink"),
        ChallengeCase("polysemy", "Silver coins are struck at the national [mint].", NOUN, expectedSub = "coin"),
        ChallengeCase("polysemy", "Waves splashed over the [bow] of the sailboat.", NOUN, expectedSub = "vessel"),
        ChallengeCase("polysemy", "Thick black [pitch] sealed the wooden boat seams.", NOUN, expectedSub = "tar"),
        ChallengeCase("polysemy", "A cold [draft] blew under the wooden door.", NOUN, expectedSub = "air"),
        ChallengeCase("polysemy", "She revised the first [draft] of her novel.", NOUN, expectedSub = "version"),
        ChallengeCase("polysemy", "He deposited his paycheck at the local [bank].", NOUN, expectedSub = "financial institution"),
        ChallengeCase("polysemy", "Dr. Adams examined the dilated [pupil].", NOUN, expectedSub = "eye"),
        ChallengeCase("abbrev-break", "He deposited his paycheck at the U.S. [bank].", NOUN, expectedSub = "financial institution"),
    )

    var pass = 0
    for (c in cases) {
        val word = c.passage.substringAfter('[').substringBefore(']')
        val start = c.passage.indexOf('[')
        val text = c.passage.replace("[", "").replace("]", "")
        val result = dict.lookup(word, WordContext.around(text, start, start + word.length))!!
        val entry = result.entries.first()
        val first = entry.senses.first()
        val ok = (c.expectedPos == null || first.partOfSpeech == c.expectedPos) &&
            (c.expectedHeadword == null || entry.headword == c.expectedHeadword) &&
            (c.expectedSub == null || first.definition.contains(c.expectedSub, ignoreCase = true)) &&
            (c.forbiddenSub == null || !first.definition.contains(c.forbiddenSub, ignoreCase = true))
        if (ok) {
            pass++
        } else {
            println("FAIL [${c.category}] ${c.passage} -> hw=${entry.headword} pos=${first.partOfSpeech} def=${first.definition.take(70)}")
        }
    }
    check(cases.size == 32)
    println("Challenge summary: $pass/${cases.size} passed")
    return pass
}
