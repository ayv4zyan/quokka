package app.quokka.reader.selection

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
    fun `without an app that translates there is no Translate`() {
        val plan = SheetPlan.of(words = 1, language = "fr", phone = englishPhone, highlighted = false, canTranslate = false)
        assertEquals(listOf(HIGHLIGHT, COPY, SHARE), plan.actions)
    }
}
