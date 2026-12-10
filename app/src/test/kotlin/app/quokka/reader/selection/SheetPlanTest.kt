package app.quokka.reader.selection

import app.quokka.dictionary.DictionaryEntry
import app.quokka.dictionary.PartOfSpeech
import app.quokka.dictionary.PartOfSpeech.ADJECTIVE
import app.quokka.dictionary.PartOfSpeech.ADVERB
import app.quokka.dictionary.PartOfSpeech.NOUN
import app.quokka.dictionary.PartOfSpeech.VERB
import app.quokka.dictionary.Sense
import app.quokka.reader.selection.Action.COPY
import app.quokka.reader.selection.Action.HIGHLIGHT
import app.quokka.reader.selection.Action.REMOVE_HIGHLIGHT
import app.quokka.reader.selection.Action.SHARE
import app.quokka.reader.selection.Action.TRANSLATE
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals

class SheetPlanTest {
    private val englishPhone = Locale.US

    @Test
    fun `one English word is defined first, with keeping and sharing below`() {
        val plan = SheetPlan.of(words = 1, language = "en", phone = englishPhone, highlighted = false, canTranslate = true)
        assertEquals(LookUp.WORD, plan.lookUp)
        assertEquals(listOf(HIGHLIGHT, COPY, SHARE, TRANSLATE), plan.actions)
    }

    @Test
    fun `a sentence is kept or shared first and never looked up`() {
        val plan = SheetPlan.of(words = 12, language = "en-GB", phone = englishPhone, highlighted = false, canTranslate = true)
        assertEquals(LookUp.NEVER, plan.lookUp)
        assertEquals(listOf(HIGHLIGHT, COPY, SHARE, TRANSLATE), plan.actions)
    }

    @Test
    fun `a few words may be a phrase in the dictionary`() {
        assertEquals(LookUp.PHRASE, SheetPlan.of(2, "en", englishPhone, highlighted = false, canTranslate = true).lookUp)
        assertEquals(LookUp.PHRASE, SheetPlan.of(SheetPlan.PHRASE_WORDS, "en", englishPhone, highlighted = false, canTranslate = true).lookUp)
        assertEquals(LookUp.NEVER, SheetPlan.of(SheetPlan.PHRASE_WORDS + 1, "en", englishPhone, highlighted = false, canTranslate = true).lookUp)
    }

    @Test
    fun `a word in another language leads with Translate and is never looked up`() {
        val plan = SheetPlan.of(words = 1, language = "fr", phone = englishPhone, highlighted = false, canTranslate = true)
        assertEquals(LookUp.NEVER, plan.lookUp)
        assertEquals(listOf(TRANSLATE, HIGHLIGHT, COPY, SHARE), plan.actions)
    }

    @Test
    fun `a passage in another language than the phone's leads with Translate`() {
        val plan = SheetPlan.of(words = 30, language = "en", phone = Locale.GERMANY, highlighted = false, canTranslate = true)
        assertEquals(listOf(TRANSLATE, HIGHLIGHT, COPY, SHARE), plan.actions)
    }

    @Test
    fun `an English word on a phone in another language is defined and leads its actions with Translate`() {
        val plan = SheetPlan.of(words = 1, language = "en-US", phone = Locale.forLanguageTag("ru-RU"), highlighted = false, canTranslate = true)
        assertEquals(LookUp.WORD, plan.lookUp)
        assertEquals(listOf(TRANSLATE, HIGHLIGHT, COPY, SHARE), plan.actions)
    }

    @Test
    fun `text in the phone's language never leads with Translate`() {
        val plan = SheetPlan.of(words = 30, language = "fr-CA", phone = Locale.FRANCE, highlighted = false, canTranslate = true)
        assertEquals(listOf(HIGHLIGHT, COPY, SHARE, TRANSLATE), plan.actions)
    }

    @Test
    fun `a book that doesn't say its language reads as English`() {
        val plan = SheetPlan.of(words = 1, language = null, phone = Locale.GERMANY, highlighted = false, canTranslate = true)
        assertEquals(LookUp.WORD, plan.lookUp)
        assertEquals(listOf(HIGHLIGHT, COPY, SHARE, TRANSLATE), plan.actions)
    }

    @Test
    fun `highlighted text offers to remove its highlight`() {
        val plan = SheetPlan.of(words = 9, language = "en", phone = englishPhone, highlighted = true, canTranslate = true)
        assertEquals(listOf(REMOVE_HIGHLIGHT, COPY, SHARE, TRANSLATE), plan.actions)
    }

    @Test
    fun `text that can't be highlighted is copied and shared, and still defined`() {
        val plan = SheetPlan.of(words = 1, language = "en", phone = englishPhone, highlighted = false, canTranslate = true, canHighlight = false)
        assertEquals(LookUp.WORD, plan.lookUp)
        assertEquals(listOf(Action.COPY, Action.SHARE, Action.TRANSLATE), plan.actions)
    }

    private fun entry(vararg parts: Pair<PartOfSpeech, Int>) =
        DictionaryEntry("word", parts.flatMap { (part, count) -> List(count) { Sense(part, "$part ${it + 1}", emptyList(), emptyList()) } })

    @Test
    fun `a compact definition shows the first sense of each part of speech, then more of the first`() {
        assertEquals(listOf("VERB 1", "VERB 2", "NOUN 1"), entry(VERB to 5, NOUN to 4).compactSenses().map { it.definition })
        assertEquals(listOf("NOUN 1", "NOUN 2", "NOUN 3"), entry(NOUN to 7).compactSenses().map { it.definition })
        assertEquals(listOf("ADVERB 1", "NOUN 1", "ADJECTIVE 1"), entry(ADVERB to 13, NOUN to 2, ADJECTIVE to 3, VERB to 1).compactSenses().map { it.definition })
        assertEquals(listOf("VERB 1"), entry(VERB to 1).compactSenses().map { it.definition })
    }

    @Test
    fun `without an app that translates there is no Translate`() {
        val plan = SheetPlan.of(words = 1, language = "fr", phone = englishPhone, highlighted = false, canTranslate = false)
        assertEquals(listOf(HIGHLIGHT, COPY, SHARE), plan.actions)
    }
}
