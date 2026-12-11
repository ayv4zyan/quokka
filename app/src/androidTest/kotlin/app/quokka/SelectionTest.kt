package app.quokka

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import app.quokka.Device.onMain
import app.quokka.Device.openFromAnotherApp
import app.quokka.Device.reader
import app.quokka.Device.screenshot
import app.quokka.Device.ui
import app.quokka.Selecting.actions
import app.quokka.Selecting.selectedText
import app.quokka.engine.model.Paragraph
import app.quokka.engine.position.ReadingStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SelectionTest {
    private val app get() = QuokkaApp.of(Device.instrumentation.targetContext)

    @Test
    fun aWordShowsItsMeaningFirstAndASentenceWhatToDoWithIt() {
        openFromAnotherApp(Books.FRANKENSTEIN)
        val view = reader(Books.FRANKENSTEIN_TITLE)
        val saw = Selecting.find(view.book!!, "saw")

        // A long-press selects the word, and its meaning comes first: "saw" is most likely the verb "see".
        // The actions float by the word, out from under the hand that selected it.
        var bar = Selecting.longPress(view, saw)
        assertEquals("saw", selectedText(view))
        val sheet = Selecting.sheet()
        assertEquals("see", sheet.findObject(By.res("headword")).text)
        assertNull("An action is in the sheet", sheet.findObject(By.res("action-highlight")))
        bar = Selecting.bar()
        assertEquals(listOf("highlight", "copy", "share", "translate"), actions(bar))
        Selecting.assertClearOfSelection(view, bar, saw.at(saw.start))
        assertTrue("The bar is under the sheet", bar.visibleBounds.bottom <= sheet.visibleBounds.top)
        screenshot("select-word")

        // Dragging the end handle to the end of the sentence selects it; nothing is defined, so the
        // sheet leaves, and keeping it comes first on the bar.
        bar = Selecting.dragToSentenceEnd(view, saw) { screenshot("select-drag") }
        val text = (view.book!!.chapters[saw.chapter].blocks[saw.block] as Paragraph).text.text
        val selected = selectedText(view)
        assertTrue("Selected \"$selected\"", selected == text.substring(saw.start, saw.stop) || selected == text.substring(saw.start, saw.stop + 1))
        Selecting.sheetGone()
        assertEquals(listOf("highlight", "copy", "share", "translate"), actions(bar))
        Selecting.assertClearOfSelection(view, bar, saw.at(saw.start))
        screenshot("select-sentence")

        // A long-press on an icon names it, above the finger, and does nothing else.
        val kept = app.highlights.inBook(app.library.lastOpened()!!.id).size
        bar.findObject(By.res("action-highlight")).longClick()
        assertNotNull("The icon wasn't named", ui.wait(Until.findObject(By.text("Highlight")), 3_000))
        screenshot("select-tooltip")
        assertEquals(selected, selectedText(view))
        assertEquals("Highlighted by a long-press", kept, app.highlights.inBook(app.library.lastOpened()!!.id).size)
        ui.wait(Until.gone(By.text("Highlight")), 5_000)

        // Other apps' text actions wait behind the more button, in a sheet; back closes only that sheet.
        bar.findObject(By.res("action-more"))?.let { more ->
            more.click()
            val rest = Selecting.sheet()
            assertTrue("Nothing behind the more button", rest.childCount > 0)
            screenshot("select-more")
            ui.pressBack()
            Selecting.sheetGone()
            assertEquals(selected, selectedText(view))
            Selecting.bar()
        }

        // Back clears the selection, and its actions go with it.
        ui.pressBack()
        Selecting.barGone()
        assertNull(onMain { view.selected })
    }

    @Test
    fun aWordInAnotherLanguageLeadsWithTranslate() {
        openFromAnotherApp(Books.FRENCH)
        val view = reader(Books.FRENCH_TITLE)
        val stream = ReadingStream(view.book!!)
        // A paragraph past the front matter whose first line has a long word.
        val word = Regex("\\p{L}{6,}")
        val (index, match) = (stream.size / 4 until stream.size).firstNotNullOf { index ->
            (stream.block(index) as? Paragraph)?.text?.text?.let { word.find(it) }?.takeIf { it.range.first < 30 }?.let { index to it }
        }
        val position = stream.position(index)
        val found = Selecting.Found(position.chapter, position.block, match.range.first, match.range.last + 1, match.range.last + 1)

        val bar = Selecting.longPress(view, found)
        assertEquals(match.value, selectedText(view))
        assertEquals("translate", actions(bar).first())
        // Not English, so there is nothing to define and no sheet.
        Selecting.sheetGone()
        assertNull(ui.findObject(By.res("headword")))
        assertNull(ui.findObject(By.res("no-definition")))
        screenshot("select-french")
        ui.pressBack()
        Selecting.barGone()
    }

    @Test
    fun aWordTheDictionaryLacksSaysSoInOneLine() {
        openFromAnotherApp(Books.FRANKENSTEIN)
        val view = reader(Books.FRANKENSTEIN_TITLE)
        // Victor's friend's surname is in no dictionary.
        val name = Selecting.find(view.book!!, "Clerval")
        val bar = Selecting.longPress(view, name)
        val sheet = Selecting.sheet()
        assertEquals("“Clerval” isn’t in the dictionary.", sheet.findObject(By.res("no-definition")).text)
        assertEquals("highlight", actions(Selecting.bar()).first())
        Selecting.assertClearOfSelection(view, bar, name.at(name.start))
        screenshot("select-unknown")
        ui.pressBack()
        Selecting.sheetGone()
        Selecting.barGone()
        SystemClock.sleep(200)
        assertNull(onMain { view.selected })
    }
}
