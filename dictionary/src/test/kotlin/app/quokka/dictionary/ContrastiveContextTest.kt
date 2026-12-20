package app.quokka.dictionary

import app.quokka.dictionary.PartOfSpeech.ADJECTIVE
import app.quokka.dictionary.PartOfSpeech.NOUN
import app.quokka.dictionary.PartOfSpeech.VERB
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ContrastiveContextTest {
    private val dictionary = TestDictionary.dictionary

    private fun lookup(passage: String): Lookup {
        val word = passage.substringAfter('[').substringBefore(']')
        val start = passage.indexOf('[')
        val text = passage.replace("[", "").replace("]", "")
        return requireNotNull(dictionary.lookup(word, WordContext.around(text, start, start + word.length))) {
            "Expected lookup for $passage"
        }
    }

    private fun firstSense(passage: String): Sense = lookup(passage).entries.first().senses.first()

    private fun expectContains(passage: String, expected: String) {
        val definition = firstSense(passage).definition
        assertTrue(expected in definition, "$passage gave: $definition")
    }

    @Test
    fun `first visible sense in compact sheet matches expanded entry and preserves all senses`() {
        val passages = listOf(
            "The squirrel climbed the thick [trunk] of the oak.",
            "The elephant lifted a log with its [trunk].",
            "She packed two suitcases into the car [trunk].",
            "He felt a sharp pain in his [chest] while breathing.",
            "Grandmother stored old quilts in a cedar [chest].",
            "Bright sunlight made the [pupil] shrink.",
            "The [pupil] raised her hand to answer the teacher.",
            "She signed the contract with a fountain [pen].",
            "The farmer herded the sheep back into the [pen].",
            "He held the warm coin in the [palm] of his hand.",
            "A tall [palm] swayed above the sandy beach.",
            "She spread strawberry [jam] on warm toast.",
            "We were stuck in a traffic [jam] on the highway.",
            "The duck dipped its yellow [bill] into the pond.",
            "The waiter brought the dinner [bill] to our table.",
            "The royal letter bore a red wax [seal].",
            "A gray [seal] balanced on the rocky coast.",
            "She weighed the flour on a kitchen [scale].",
            "The pianist practiced a C-major [scale].",
            "The ferry tied up at the wooden [dock].",
            "The defendant stood silently in the [dock].",
            "She wrote today’s [date] at the top of the letter.",
            "He ate a sweet dried [date] after lunch.",
            "He prayed for [God’s] mercy.",
            "He asked, “[Polish] the brass lantern.”",
            "They approved her mortgage.” The [bank] was nearby.",
            "She never owned a laptop; the [mouse] lived beneath the porch.",
            "The [bow] of the ship rose as the archer drew her bow.",
            "The bow of the ship rose as the archer drew her [bow].",
        )
        for (passage in passages) {
            val word = passage.substringAfter('[').substringBefore(']')
            val plain = requireNotNull(dictionary.lookup(word)) { "Missing plain lookup for $word" }
            val result = lookup(passage)
            val entry = result.entries.first()
            val first = entry.senses.first()
            // SelectionSheet groups compactSenses() by partOfSpeech before rendering lines.
            val renderedFirst = entry.compactSenses().groupBy { it.partOfSpeech }.values.first().first()
            assertTrue(renderedFirst === first, "Compact sheet first sense diverged for: $passage")
            val original = plain.entries.first { it.headword == entry.headword }.senses
            assertEquals(
                original.groupingBy { it }.eachCount(),
                entry.senses.groupingBy { it }.eachCount(),
                "Sense multiset changed for: $passage",
            )
            assertEquals(
                entry.senses,
                entry.senses.groupBy { it.partOfSpeech }.values.flatten(),
                "Expanded senses are not grouped contiguously by part of speech for: $passage",
            )
            assertEquals(result, lookup(passage), "Lookup is not deterministic for: $passage")
        }
    }

    @Test
    fun `likely here never marks multi-headword, bare ambiguous, or conflicting contexts`() {
        val unmarked = listOf(
            "He prayed for [God’s] mercy.",
            "She whispered, “The [Polish] sailors arrived.”",
            "He asked, “[Polish] the brass lantern.”",
            "He was [running] down the trail.",
            "She felt [better] than yesterday.",
            "He used a [saw] on the pine board.",
            "[trunk]",
            "[pupil]",
            "[seal]",
            "[scale]",
            "[dock]",
            "[bow]",
            "[bill]",
            "[bank]",
            "The [bank] is over there.",
            "She took out a mortgage. The river [bank] was muddy.",
            "She bought a laptop; the [mouse] stayed in the cellar.",
            "He loved the river. The [bank] approved the loan. Then he fished.",
        )
        for (passage in unmarked) {
            val result = lookup(passage)
            assertFalse(result.strongMatch, "Unexpected strongMatch for: $passage")
        }
    }

    @Test
    fun `a noun changes meaning with the surrounding words`() {
        expectContains("The squirrel climbed the thick [trunk] of the oak.", "stem")
        expectContains("She packed two suitcases into the car [trunk].", "automobile")
        expectContains("He unloaded the automobile [trunk].", "automobile")
        expectContains("He felt a sharp pain in his [chest] while breathing.", "torso")
        expectContains("Grandmother stored old quilts in a cedar [chest].", "box")
        expectContains("She signed the contract with a fountain [pen].", "writing")
        expectContains("He held the warm coin in the [palm] of his hand.", "hand")
        expectContains("She spread strawberry [jam] on warm toast.", "preserve")
        expectContains("We were stuck in a traffic [jam] on the highway.", "crowd")
        expectContains("The defendant stood silently in the [dock].", "court")
        expectContains("She wrote today’s [date] at the top of the letter.", "day")
        expectContains("She switched on the ceiling [fan] in the bedroom.", "air")
        expectContains("Kids splashed happily in the swimming [pool].", "water")
        expectContains("They played a quiet game of [pool] in the basement.", "pool table")
        expectContains("She bought one [yard] of blue linen fabric.", "length")
        expectContains("He buttered a crisp slice of [toast] for breakfast.", "bread")
        expectContains("She roasted a sweet yellow [squash] in the oven.", "edible fruits")
        expectContains("They booked a court to play [squash] after work.", "game")
        expectContains("He chewed a fresh leaf of garden [mint].", "mint plant")
        expectContains("She smoothed her rough fingernail with a metal [file].", "tool")
        expectContains("He placed the signed invoice inside a paper [file].", "related records")
        expectContains("The violinist drew her [bow] across the strings.", "horsehair")
        expectContains("She tied the ribbon into a neat [bow].", "knot")
        expectContains("The soprano held a steady high [pitch].", "sound")
        expectContains("He hammered an iron [nail] into the oak plank.", "metal")
        expectContains("She chipped a painted [nail] while opening the jar.", "horny plate")
        expectContains("A pebble lodged under the [sole] of his boot.", "foot")
        expectContains("The chef grilled a fillet of fresh [sole].", "fish")
        expectContains("He struck a wooden [match] to light the candle.", "lighter")
        expectContains("The doctor wrapped her broken arm in a plaster [cast].", "bandage")
        expectContains("The entire [cast] bowed after the final curtain.", "actors")
        assertEquals(ADJECTIVE, firstSense("She spun [fine] threads of pale linen.").partOfSpeech)
        assertEquals(NOUN, firstSense("He paid a [fine] to the city.").partOfSpeech)
    }

    @Test
    fun `an adjacent noun can distinguish an adjective from its more common sense`() {
        expectContains("He held a [sharp] knife.", "suitable for cutting")
        expectContains("She wore a [fine] silk dress.", "textures")
    }

    @Test
    fun `negative controls block false category bleed and isolate hard boundaries`() {
        val fog = firstSense("The fog [bank] rolled in while the grocery store was closed.")
        assertFalse("financial institution" in fog.definition, fog.definition)

        val clouds = firstSense("A [bank] of dark clouds blocked the moon while hours passed.")
        assertFalse("financial institution" in clouds.definition, clouds.definition)

        val screenDoor = firstSense("The [mouse] crept behind the screen door before escaping.")
        assertFalse("electronic device" in screenDoor.definition, screenDoor.definition)

        val insect = firstSense("She brushed a [bug] off her sleeve.")
        assertFalse("computer" in insect.definition, insect.definition)

        val glassWindow = firstSense("He closed the [window] and checked his phone.")
        assertFalse("computer" in glassWindow.definition, glassWindow.definition)

        val girder = firstSense("The hospital wing was quiet after the [crane] lifted the girder.")
        assertFalse("wading bird" in girder.definition, girder.definition)

        val semicolon = firstSense("She never owned a laptop; the [mouse] lived beneath the porch.")
        assertFalse("electronic device" in semicolon.definition, semicolon.definition)

        val newline = lookup("She deposited a mortgage payment.\nThe [bank] was nearby.")
        assertEquals(lookup("The [bank] was nearby."), newline)

        val tab = lookup("keyboard laptop browser\tThe [mouse] was tiny.")
        assertEquals(lookup("The [mouse] was tiny."), tab)
    }

    @Test
    fun `direct object and verb complement negative controls do not misfire`() {
        val trick = firstSense("She [played] a trick on him near the piano.")
        assertEquals(VERB, trick.partOfSpeech)
        assertFalse("perform music" in trick.definition, trick.definition)

        val role = firstSense("He [played] the role of a king who owned a guitar.")
        assertEquals(VERB, role.partOfSpeech)
        assertFalse("perform music" in role.definition, role.definition)

        val street = firstSense("They [ran] across the street to reach the business.")
        assertEquals(VERB, street.partOfSpeech)
        assertFalse("direct or control" in street.definition, street.definition)

        val breath = firstSense("She [took] a deep breath before boarding the train.")
        assertEquals(VERB, breath.partOfSpeech)
        assertFalse("transportation" in breath.definition, breath.definition)

        val secret = firstSense("She [told] him the secret to winning the contest.")
        assertEquals(VERB, secret.partOfSpeech)
        assertFalse("give instructions" in secret.definition, secret.definition)
    }

    @Test
    fun `a determiner before an aside cannot force a noun across the punctuation`() {
        val clauses = listOf(
            "It is a theology that (1) [rejects] his claim.",
            "She reached a bedroom that, [judging] by the photos, was empty.",
            "She began to riffle these, [making] quiet sounds.",
            "The audience was warned that [entering] a candidate would divide the party.",
        )
        for (passage in clauses) assertEquals(VERB, firstSense(passage).partOfSpeech, passage)
        assertEquals(NOUN, firstSense("He used a [saw] with a toothed blade.").partOfSpeech)
        assertEquals(NOUN, firstSense("She read a [book] by the fire.").partOfSpeech)
        assertEquals(VERB, firstSense("Please [book] a room.").partOfSpeech)
        assertEquals(ADJECTIVE, firstSense("She noticed the [missing] keys on the table.").partOfSpeech)
    }

    @Test
    fun `verb frames keep a separated particle inside its clause`() {
        fun frame(tail: String) = WordContext.around("He turned$tail", 3, 9).verbFrame()
        val off = requireNotNull(frame(" it off"))
        assertEquals(off, frame(" them off"))
        assertTrue(off != frame(" it down"))
        assertTrue(off != frame(" it"))
        assertEquals(frame(" it"), frame(" it, off in the distance"))
        assertTrue(frame(" the light off") != frame(" the light"))
        assertTrue(frame(" in the room") != frame(" on the table"))
    }

    @Test
    fun `paychecks support a financial reading without overriding a river bank`() {
        expectContains("He deposited his paycheck at the local [bank].", "financial institution")
        expectContains("She wanted to cash a paycheck at the [bank].", "financial institution")
        expectContains("She took her paycheque to the local [bank].", "financial institution")
        expectContains("She carried her paycheck down to the river [bank].", "sloping land")
    }

    @Test
    fun `quotes and possessives preserve the intended headword`() {
        // Real EPUB paragraphs place closing quotes after periods without inserting a semicolon.
        val quoted = firstSense("They approved her mortgage.” The [bank] was nearby.")
        assertTrue("financial institution" in quoted.definition, quoted.definition)

        val god = lookup("He prayed for [God’s] mercy.")
        assertEquals("God", god.entries.first().headword)
        assertEquals("God's", god.query)
        assertFalse(god.strongMatch)

        val lowercaseGod = lookup("The ancient [god’s] temple stood on the hill.")
        assertEquals("god", lowercaseGod.entries.first().headword)

        val command = lookup("He asked, “[Polish] the brass lantern.”")
        assertEquals("polish", command.entries.first().headword)
        assertEquals(VERB, command.entries.first().senses.first().partOfSpeech)
        assertEquals(ADJECTIVE, firstSense("He said, “[Polish] sailors arrived.”").partOfSpeech)

        assertEquals(VERB, firstSense("He said, \"[Polish] the silver spoons.\"").partOfSpeech)
        assertEquals(ADJECTIVE, firstSense("The brothers turned to the “[Polish]” delegation.").partOfSpeech)

        val possessiveBank = firstSense("The [bank’s] mortgage department called twice.")
        assertTrue("financial institution" in possessiveBank.definition, possessiveBank.definition)

        val possessiveMouse = firstSense("The [mouse’s] tail slipped under the baseboard.")
        assertTrue("rodent" in possessiveMouse.definition, possessiveMouse.definition)
    }
}
