package app.quokka.dictionary

import app.quokka.dictionary.PartOfSpeech.ADJECTIVE
import app.quokka.dictionary.PartOfSpeech.ADVERB
import app.quokka.dictionary.PartOfSpeech.NOUN
import app.quokka.dictionary.PartOfSpeech.VERB
import java.nio.ByteBuffer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DictionaryTest {
    private val dictionary = TestDictionary.dictionary

    private fun headwords(selection: String): List<String>? = dictionary.lookup(selection)?.entries?.map { it.headword }

    private fun partsOfSpeech(selection: String, headword: String): List<PartOfSpeech> =
        dictionary.lookup(selection)!!.entries.single { it.headword == headword }.senses.map { it.partOfSpeech }.distinct()

    @Test
    fun `senses keep WordNet's order inside each part of speech`() {
        val run = dictionary.lookup("run")!!.entries.single()
        assertEquals("run", run.headword)
        assertEquals("move fast by using one's feet, with one foot off the ground at any given time", run.senses.first { it.partOfSpeech == VERB }.definition)
        assertEquals("a score in baseball made by a runner touching all four bases safely", run.senses.first { it.partOfSpeech == NOUN }.definition)
    }

    @Test
    fun `senses are grouped by part of speech, the part with the most senses first`() {
        val parts = dictionary.lookup("run")!!.entries.single().senses.map { it.partOfSpeech }
        assertEquals(41, parts.count { it == VERB })
        assertEquals(16, parts.count { it == NOUN })
        assertEquals(List(41) { VERB } + List(16) { NOUN }, parts)
        assertEquals(listOf(ADVERB, NOUN, ADJECTIVE, VERB), partsOfSpeech("well", "well"))
    }

    @Test
    fun `a sense has its examples and its synonyms, without the headword`() {
        val car = dictionary.lookup("car")!!.entries.single().senses.first()
        assertEquals(NOUN, car.partOfSpeech)
        assertEquals("a motor vehicle with four wheels; usually propelled by an internal combustion engine", car.definition)
        assertEquals(listOf("he needs a car to get to work"), car.examples)
        assertEquals(listOf("auto", "automobile", "machine", "motorcar"), car.synonyms)
    }

    @Test
    fun `another spelling of the headword is not a synonym`() {
        val synonyms = dictionary.lookup("ice cream")!!.entries.first().senses.flatMap { it.synonyms }
        assertTrue("icecream" !in synonyms, "$synonyms")
    }

    @Test
    fun `capitals at the start of a sentence or in a heading still find the word`() {
        assertEquals(listOf("run"), headwords("Run"))
        assertEquals(listOf("run"), headwords("RUN"))
        assertEquals(listOf("run", "running"), headwords("Running"))
    }

    @Test
    fun `a capitalized word finds the proper noun first, then the common word`() {
        assertEquals(listOf("Polish", "polish"), headwords("Polish"))
        assertEquals(listOf("polish"), headwords("polish"))
    }

    @Test
    fun `lowercase text never finds an acronym or a symbol`() {
        assertNull(dictionary.lookup("who"))
        assertEquals(listOf("WHO"), headwords("WHO"))
        assertEquals(listOf("be"), headwords("was"))
    }

    @Test
    fun `typographic apostrophes, possessives and surrounding punctuation are ignored`() {
        assertEquals(listOf("o'clock"), headwords("o’clock"))
        assertEquals(listOf("dog"), headwords("dog’s"))
        assertEquals(listOf("dog"), headwords("dog's"))
        assertEquals(listOf("Napoleon", "napoleon"), headwords("Napoleon’s"))
        assertEquals(listOf("dog"), headwords("dogs’"))
        assertEquals(listOf("hello"), headwords("“Hello,”"))
        assertEquals(listOf("end"), headwords("end."))
        assertEquals("Hello", dictionary.lookup("  “Hello,”  ")!!.query)
    }

    @Test
    fun `an abbreviation keeps its period`() {
        assertEquals(listOf("A.D."), headwords("A.D."))
    }

    @Test
    fun `soft hyphens and zero-width characters inside a word are ignored`() {
        assertEquals(listOf("beautiful"), headwords("beau­ti­ful"))
        assertEquals(listOf("beautiful"), headwords("beau​tiful"))
    }

    @Test
    fun `hyphenated words and phrases are found in any of their spellings`() {
        assertEquals(listOf("well-known"), headwords("well-known"))
        assertEquals(listOf("well-known"), headwords("well‐known"))
        assertEquals(listOf("ice cream"), headwords("ice cream"))
        assertEquals(listOf("ice cream"), headwords("ice\ncream"))
        assertEquals(listOf("ice cream"), headwords("ice-cream"))
        assertEquals(listOf("today"), headwords("to-day"))
    }

    @Test
    fun `inflected phrases find their base phrase`() {
        assertEquals(listOf("ice cream"), headwords("ice creams"))
        assertEquals(listOf("mother-in-law"), headwords("mothers-in-law"))
        assertEquals(listOf("look up"), headwords("looked up"))
    }

    @Test
    fun `irregular forms find their base word`() {
        assertEquals(listOf("child"), headwords("children"))
        assertEquals(listOf("mouse"), headwords("mice"))
        assertEquals(listOf("goose"), headwords("geese"))
        assertEquals(listOf("goose"), headwords("Geese"))
        assertEquals(listOf("be"), headwords("was"))
    }

    @Test
    fun `regular inflections find their base word`() {
        assertEquals(listOf("walk"), headwords("walked"))
        assertEquals(listOf("berry"), headwords("berries"))
        assertEquals(listOf("box"), headwords("boxes"))
        assertEquals(listOf("handful"), headwords("handsful"))
        assertEquals(listOf("big"), headwords("biggest"))
    }

    @Test
    fun `a word that is chiefly a form of a common verb leads with that verb`() {
        assertEquals(listOf("run", "running"), headwords("running"))
        assertEquals(listOf("see", "saw"), headwords("saw"))
        assertEquals(listOf("find", "found"), headwords("found"))
        assertEquals(listOf("think", "thought"), headwords("thought"))
        assertEquals(listOf("go", "going"), headwords("going"))
    }

    @Test
    fun `an exact headword with more meanings of its own than the verb comes first`() {
        assertEquals(listOf("ground", "grind"), headwords("ground"))
        assertEquals(listOf("lay", "lie"), headwords("lay"))
        assertEquals(listOf("evening", "even"), headwords("evening"))
        assertEquals(listOf("painting", "paint"), headwords("painting"))
    }

    @Test
    fun `an exact headword stays first when its base isn't chiefly a verb`() {
        assertEquals(listOf("better", "good", "well"), headwords("better"))
        assertEquals(listOf("glasses", "glass"), headwords("glasses"))
    }

    @Test
    fun `a word with no entry of its own lists its base words`() {
        assertEquals(listOf("be"), headwords("was"))
        assertEquals(listOf("leave", "leaf"), headwords("leaves"))
        assertEquals(listOf("child"), headwords("children’s"))
    }

    @Test
    fun `of two base words, the one with more senses in the inflected part of speech comes first`() {
        assertEquals(listOf("do", "doe"), headwords("does"))
    }

    @Test
    fun `an inflection brings only the parts of speech it inflects`() {
        assertEquals(listOf(VERB), partsOfSpeech("running", "run"))
        assertEquals(listOf(ADJECTIVE), partsOfSpeech("better", "good"))
        assertEquals(listOf(ADVERB, ADJECTIVE), partsOfSpeech("better", "well"))
        assertEquals(listOf(NOUN), partsOfSpeech("leaves", "leaf"))
    }

    @Test
    fun `accented spellings find the plain headword`() {
        assertEquals(listOf("cafe"), headwords("café"))
        assertEquals(listOf("naive"), headwords("naïve"))
        assertEquals(listOf("role"), headwords("rôle"))
        assertEquals(listOf("encyclopaedia"), headwords("encyclopædia"))
        assertEquals(listOf("Señor"), headwords("Señor"))
    }

    @Test
    fun `text that isn't an English word finds nothing`() {
        assertNull(dictionary.lookup("qwertyuiop"))
        assertNull(dictionary.lookup("dictionnaire"))
        assertNull(dictionary.lookup("It was the best of times"))
        assertNull(dictionary.lookup(""))
        assertNull(dictionary.lookup(" “—” "))
    }

    @Test
    fun `a file that isn't a dictionary is rejected`() {
        assertFailsWith<IllegalArgumentException> { Dictionary(ByteBuffer.wrap(ByteArray(3))) }
        assertFailsWith<IllegalArgumentException> { Dictionary(ByteBuffer.wrap(ByteArray(64))) }
    }
}
