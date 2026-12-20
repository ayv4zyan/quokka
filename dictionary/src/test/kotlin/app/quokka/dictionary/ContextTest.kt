package app.quokka.dictionary

import app.quokka.dictionary.PartOfSpeech.NOUN
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ContextTest {
    private val dictionary = TestDictionary.dictionary

    /** Brackets mark the exact occurrence the reader selected. */
    private fun lookup(passage: String): Lookup? {
        val word = passage.substringAfter('[').substringBefore(']')
        val start = passage.indexOf('[')
        val text = passage.replace("[", "").replace("]", "")
        return dictionary.lookup(word, WordContext.around(text, start, start + word.length))
    }

    private fun expect(passage: String, definition: String) {
        val sense = lookup(passage)!!.entries.first().senses.first()
        assertEquals(NOUN, sense.partOfSpeech, passage)
        assertTrue(definition in sense.definition, "$passage gave ${sense.definition}")
    }

    @Test
    fun `initials retain clues on either side without joining separate sentences`() {
        expect("He deposited his paycheck at the U.S. [bank].", "financial institution")
        expect("The [bank] offered U.K. mortgages.", "financial institution")
        fun before(text: String): List<String> {
            val start = text.indexOf("bank")
            return WordContext.around(text, start, start + 4).features("bank") { 0 }.left
        }
        assertEquals(listOf("s", "u", "the"), before("The U.S. bank opened."))
        assertEquals(listOf("the"), before("She left the U.S. The bank opened."))
        assertEquals(emptyList(), before("She left the U.S.\nbank"))
    }

    @Test
    fun `the neural window masks the selected word and preserves direction`() {
        fun window(target: String, left: String, right: String) = Features(target, listOf(left), listOf(right)) { 0 }.masked
        val tokens = window("bank", "river", "collapsed")
        assertContentEquals(tokens, window("shore", "river", "collapsed"))
        assertFalse(tokens.contentEquals(window("bank", "collapsed", "river")))
    }

    @Test
    fun `the installed sense vectors can change the winner within one part of speech`() {
        val text = "She was certain he would return."
        val start = text.indexOf("certain")
        val context = WordContext.around(text, start, start + "certain".length)
        val plain = dictionary.lookup("certain")!!
        val baseline = dictionary.rank(plain, context, Ranking.SPARSE)
        val result = dictionary.lookup("certain", context)!!
        val answer = result.entries.first().senses.first()
        assertTrue("feeling no doubt" in answer.definition)
        assertFalse(answer == baseline.entries.first().senses.first())
        assertEquals(plain.entries.first().senses.toSet(), result.entries.first().senses.toSet())
        assertEquals(result, dictionary.lookup("certain", context))

        val unspecified = lookup("A [certain] person called.")!!
        assertTrue("not specified" in unspecified.entries.first().senses.first().definition)
        assertTrue(unspecified.strongMatch)
    }

    @Test
    fun `shared concepts resolve a stable and a laugh without a literal definition clue`() {
        val text = "We heard a noise from the stable."
        val start = text.indexOf("stable")
        val context = WordContext.around(text, start, start + "stable".length)
        val plain = dictionary.lookup("stable")!!
        val earlier = dictionary.rank(plain, context, Ranking.MASKED).entries.first().senses.first()
        val result = dictionary.lookup("stable", context)!!.entries.first()
        assertTrue("farm building" in result.senses.first().definition)
        assertFalse(result.senses.first() == earlier)
        assertEquals(plain.entries.first().senses.toSet(), result.senses.toSet())
        assertEquals(PartOfSpeech.ADJECTIVE, lookup("The economy remained [stable].")!!.entries.first().senses.first().partOfSpeech)
        assertEquals(PartOfSpeech.VERB, lookup("She did not [laugh].")!!.entries.first().senses.first().partOfSpeech)
        expect("I heard a [laugh].", "sound of laughing")
    }

    @Test
    fun `a printed form can favor its own entry over a competing base form`() {
        val result = lookup("She felt [better] today.")!!
        assertEquals("better", result.entries.first().headword)
        assertTrue("health or fitness" in result.entries.first().senses.first().definition)
        assertTrue(result.entries.any { it.headword == "good" })
        assertFalse(result.strongMatch)
    }

    @Test
    fun `only a clear learned and contextual lead gets marked and alternatives remain available`() {
        val plain = dictionary.lookup("sky")!!
        val sky = lookup("She looked up at the [sky].")!!
        assertTrue(sky.strongMatch)
        assertTrue("atmosphere" in sky.entries.first().senses.first().definition)
        assertEquals(plain.entries.single().senses.toSet(), sky.entries.single().senses.toSet())
        assertFalse(plain.strongMatch)
        assertFalse(lookup("The [bank] was nearby.")!!.strongMatch)
        assertFalse(lookup("The food [bank] is closed.")!!.strongMatch)
        assertFalse(lookup("They had applied for a mortgage. The [bank] was nearby.")!!.strongMatch)
    }

    @Test
    fun `the selected occurrence has its own context on either side`() {
        expect("She deposited cash at the [bank]. Then she sat on the bank of the river.", "financial institution")
        expect("She deposited cash at the bank. Then she sat on the [bank] of the river.", "sloping land")
        expect("The [bank] approved her loan.", "financial institution")
        expect("He withdrew money from the [bank].", "financial institution")
        expect("The river [bank] was steep.", "sloping land")
        expect("She opened an account at the [bank].", "financial institution")
        expect("Her [bank] account was empty.", "financial institution")
        expect("The [bank] raised interest rates.", "financial institution")
        expect("She glanced at her [bank] statement.", "financial institution")
        expect("He kept his savings at the [bank].", "financial institution")
        expect("Both [banks] accepted deposits.", "financial institution")
    }

    @Test
    fun `an adjacent sentence can resolve an ambiguous noun on either side`() {
        expect("I have a loan. The [bank] is around the corner.", "financial institution")
        expect("She had to deposit her paycheck. The [bank] was nearby.", "financial institution")
        expect("He reached the [bank]. The teller counted out the cash.", "financial institution")
        expect("They had just applied for a mortgage. They walked into the [bank].", "financial institution")
        expect("I plugged in the keyboard and restarted the computer. The [mouse] was missing.", "electronic device")
        expect("The [mouse] was missing. She clicked the cursor with the trackpad instead.", "electronic device")
    }

    @Test
    fun `the local meaning and paragraph boundaries take precedence over distant clues`() {
        expect("She took out a mortgage. They sat on the river [bank].", "sloping land")
        expect("He fished by the river. He went to the [bank] to withdraw some cash.", "financial institution")
        expect("The river flooded the shore. The [bank] was muddy. His mortgage application had been approved.", "sloping land")
        val plain = lookup("The [bank] was nearby.")
        assertEquals(plain, lookup("She took out a mortgage.\nThe [bank] was nearby."))
        assertEquals(plain, lookup("She took out a mortgage. She whispered. The [bank] was nearby."))
        val longSentence = "quiet ".repeat(30) + "The [bank] was nearby."
        assertEquals(lookup(longSentence), lookup("She took out a mortgage. $longSentence"))
        val flight = lookup("The plane began to [bank]. She had paid the mortgage.")!!
        assertTrue("tip laterally" in flight.entries.first().senses.first().definition)
    }

    @Test
    fun `a named compound takes precedence over nearby clues about opening hours`() {
        expect("The food [bank] is closed.", "supply or stock")
        expect("The blood [bank] needs more donations.", "supply or stock")
        expect("The [bank] is closed.", "financial institution")
        expect("She made a deposit at the [bank] near the river.", "financial institution")
        expect("We listened to [rock] music.", "genre of popular music")
        expect("I saw a [rock] in the river.", "mineral matter")
        expect("The [spring] water was cold.", "ground water")
        expect("Flowers bloom in [spring].", "season")
        expect("We watched a tennis [match].", "formal contest")
    }

    @Test
    fun `syntax and irregular forms resolve meanings outside the first few definitions`() {
        expect("The pipes were made of [lead].", "metallic element")
        expect("She wore a gold [ring].", "jewelry")
        expect("She went to [bed].", "furniture")
        for (text in listOf("The plane began to [bank].", "The plane will [bank] left.")) {
            val sense = lookup(text)!!.entries.first().senses.first()
            assertEquals(PartOfSpeech.VERB, sense.partOfSpeech)
            assertTrue("tip laterally" in sense.definition, text)
        }
        assertEquals(PartOfSpeech.VERB, lookup("They [train] athletes every morning.")!!.entries.first().senses.first().partOfSpeech)
        expect("We caught the last [train].", "railway")
    }

    @Test
    fun `banking clues and places of work distinguish institutions from land`() {
        expect("The [bank] charged me an overdraft fee.", "financial institution")
        expect("The [bank] sent me a fraud alert.", "financial institution")
        expect("The [bank] denied my mortgage application.", "financial institution")
        expect("She deposited her savings in the [bank] beside the river.", "financial institution")
        expect("I called my [bank].", "financial institution")
        expect("The [bank] app was down.", "financial institution")
        expect("She works at a [bank].", "financial institution")
        expect("He worked for the [bank].", "financial institution")
        expect("He crossed the river to reach the opposite [bank].", "sloping land")
    }

    @Test
    fun `computing contexts also work for words with everyday senses`() {
        expect("The [virus] infected his laptop.", "software program")
        expect("A [virus] was spreading between patients.", "infectious agent")
        expect("The browser [window] was blank.", "computer screen")
        expect("Rain ran down the glass [window].", "windowpane")
        expect("I plugged the cable into the USB [port].", "computer circuit")
        expect("The ship sailed into [port].", "seaport")
        expect("I fixed a [bug] in the code.", "defect in a computer program")
        expect("A [bug] crawled across the leaf.", "insect")
    }

    @Test
    fun `the compact sheet can use all three slots for the likely part of speech`() {
        val entry = lookup("She deposited money at the [bank].")!!.entries.first()
        val compact = entry.compactSenses()
        assertEquals(3, compact.size)
        assertEquals(entry.senses.first(), compact.first())
        assertTrue(compact.all { it.partOfSpeech == NOUN })
        assertEquals(compact, entry.senses.filter { it in compact })
        assertTrue(entry.senses.any { it.partOfSpeech == PartOfSpeech.VERB })
    }

    @Test
    fun `a conjugated verb can describe managing a company or moving on foot`() {
        val company = lookup("He [ran] a business.")!!.entries.first().senses.first()
        val race = lookup("He [ran] a marathon.")!!.entries.first().senses.first()
        assertTrue("direct or control" in company.definition)
        assertTrue("using one's feet" in race.definition)
    }

    @Test
    fun `the object of an inflected verb can identify its meaning`() {
        fun verb(text: String, expected: String) {
            val result = lookup(text)!!
            val sense = result.entries.first().senses.first()
            assertEquals(PartOfSpeech.VERB, sense.partOfSpeech, text)
            assertTrue(expected in sense.definition, "$text gave ${sense.definition}")
        }
        verb("She [played] the piano every night.", "perform music")
        verb("She [played] the guitar.", "perform music")
        verb("We [played] football after school.", "participate in games")
        verb("They [ran] a small business.", "direct or control")
        verb("We [took] the afternoon train.", "transportation")
        verb("She [took] a bus.", "transportation")
        // A distant noun or the object of a preposition cannot fill this slot.
        verb("She [played] the game and sold the piano.", "participate in games")
        verb("He [ran] past the business.", "using one's feet")
    }

    @Test
    fun `calibration can correct a close choice within one part of speech`() {
        val text = "They finally managed to meet their goal."
        val start = text.indexOf("meet")
        val context = WordContext.around(text, start, start + 4)
        val plain = dictionary.lookup("meet")!!
        val previous = dictionary.rank(plain, context, Ranking.SEMANTIC)
        val ranked = dictionary.lookup("meet", context)!!
        val senses = ranked.entries.first().senses
        assertTrue("get together" in previous.entries.first().senses.first().definition)
        assertTrue("satisfy" in senses.first().definition)
        assertEquals(plain.entries.first().senses.toSet(), senses.toSet())
        expect("The [light] at the end of the corridor went out.", "source of illumination")
    }

    @Test
    fun `a command and a report put different meanings of the same verb first`() {
        val command = lookup("He [told] her to go.")!!.entries.first()
        val report = lookup("She [told] him the news.")!!.entries.first()
        assertTrue("give instructions" in command.senses.first().definition)
        assertTrue("let something be" in report.senses.first().definition)
        assertEquals(command.senses.toSet(), report.senses.toSet())
        assertEquals(command.senses.first(), command.compactSenses().first())
    }

    @Test
    fun `a linking verb can locate someone or describe a quality`() {
        val place = lookup("They [were] here.")!!.entries.first().senses.first()
        val quality = lookup("He [was] sick.")!!.entries.first().senses.first()
        assertTrue("occupy a certain" in place.definition)
        assertTrue("have the quality" in quality.definition)
    }

    @Test
    fun `verb complements respect punctuation and use pronouns interchangeably`() {
        fun frame(tail: String) = WordContext.around("He told$tail", 3, 7).verbFrame()
        val command = frame(" them to go")
        assertTrue(command != null)
        assertEquals(command, frame(" her to leave"))
        assertEquals(frame(" him"), frame(" him, to my surprise"))
        assertTrue(command != frame(" him that it was late"))
        assertNull(frame(", in a whisper"))
        assertNull(frame(" “you must go”"))
        assertNull(frame(". He left."))
    }

    @Test
    fun `a mid-sentence capital helps distinguish a name from an ordinary noun`() {
        val named = lookup("He prayed to [God].")!!
        assertEquals("God", named.entries.first().headword)
        assertTrue(named.entries.any { it.headword == "god" })
        assertEquals("god", lookup("The ancient [god] of thunder.")!!.entries.first().headword)
        assertFalse(named.strongMatch)
    }

    @Test
    fun `opening hours and particles can change the meaning without a money word`() {
        expect("The [bank] was closed today.", "financial institution")
        expect("The [bank] opens at nine.", "financial institution")
        expect("The canoe reached the [bank] of the river.", "sloping land")
        val deposit = lookup("She will [bank] the check on Monday.")!!.entries.first().senses.first()
        assertEquals(PartOfSpeech.VERB, deposit.partOfSpeech)
        assertTrue("put into a bank account" in deposit.definition)
        val depend = lookup("Can I [bank] on your help?")!!.entries.first().senses.first()
        assertEquals(PartOfSpeech.VERB, depend.partOfSpeech)
        assertTrue("confidence" in depend.definition)
    }

    @Test
    fun `syntax can move another part of speech first while preserving the full entry`() {
        val passages = listOf(
            "Please [book] a room." to PartOfSpeech.VERB,
            "She read a [book] by the fire." to NOUN,
            "The suitcase was [light]." to PartOfSpeech.ADJECTIVE,
            "The plane began to [bank] to the left." to PartOfSpeech.VERB,
            "She went for a [run]." to NOUN,
        )
        for ((text, part) in passages) {
            val result = lookup(text)!!
            val senses = result.entries.first().senses
            assertEquals(part, senses.first().partOfSpeech, text)
            val original = dictionary.lookup(result.query)!!.entries.first().senses
            assertEquals(original.groupingBy { it }.eachCount(), senses.groupingBy { it }.eachCount())
            assertEquals(senses, senses.groupBy { it.partOfSpeech }.values.flatten())
        }
        expect("She went for a [run].", "traveling on foot")
    }

    @Test
    fun `specific evidence can outweigh the most frequent training sense`() {
        expect("She clicked the [mouse].", "electronic device")
        expect("The [mouse] ran back to its nest.", "rodents")
        expect("I heard the dog’s [bark].", "dog")
        expect("He picked up a baseball [bat].", "club")
        expect("A [bat] flew out of the cave.", "mammal")
        expect("The [crane] spread its wings.", "bird")
        expect("The [crane] lifted a steel beam.", "heavy objects")
        expect("The [seal] swam to the shore.", "marine mammals")
        expect("They caught a [bass] in the lake.", "fish")
    }

    @Test
    fun `nearby clues count more than distant ones in the same sentence`() {
        expect("She left the river to deposit money at the [bank].", "financial institution")
        expect("She deposited money before walking along the river [bank].", "sloping land")
        expect("She deposited money at the [bank] by the river bank.", "financial institution")
        expect("She deposited money at the bank by the river [bank].", "sloping land")
        expect("She withdrew cash from the [bank] by the river.", "financial institution")
        expect("I took my money out of the [bank] and sat by the river.", "financial institution")
        expect("A deposit at the [bank] near my house.", "financial institution")
    }

    @Test
    fun `a clue can bring a less common sense or another headword to the front`() {
        expect("A [crane] is a wading bird.", "bird")
        expect("The [bark] of the tree came off in strips.", "woody")
        expect("He used a [saw] with a toothed blade.", "tool")
        expect("The [bank] of switches was dark.", "arrangement")
    }

    @Test
    fun `no clue keeps the complete original order and unknown words stay unknown`() {
        val plain = dictionary.lookup("bank")
        assertEquals(plain, lookup("[bank]"))
        assertEquals(plain, lookup("She was at the [bank] and so was he."))
        assertEquals(plain, lookup("The [bank] is near my house."))
        assertEquals(plain, lookup("Money! The [bank]? Deposits."))
        assertEquals(plain, lookup("cash\t[bank]\nloan"))
        assertNull(lookup("Deposits at the [qwertyuiop]."))
    }

    @Test
    fun `promotion keeps the other senses in order and leaves later lookups alone`() {
        val original = dictionary.lookup("bank")!!
        val ranked = lookup("She deposited her money in the [bank].")!!
        val senses = original.entries.single().senses
        assertEquals(listOf(senses[1], senses[0]) + senses.drop(2), ranked.entries.single().senses)
        assertEquals(original, dictionary.lookup("bank"))
    }
}
