package app.quokka

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SelectionTest {
    @Test
    fun aWordShowsItsMeaningFirstAndASentenceWhatToDoWithIt() {
        openFromAnotherApp(Books.FRANKENSTEIN)
        val view = reader(Books.FRANKENSTEIN_TITLE)
        val saw = Selecting.find(view.book!!, "saw")

        // A long-press selects the word, and its meaning comes first: "saw" is most likely the verb "see".
        var sheet = Selecting.longPress(view, saw)
        assertEquals("saw", selectedText(view))
        val headword = sheet.findObject(By.res("headword"))
        assertEquals("see", headword.text)
        assertTrue("The definition isn't above the actions", headword.visibleBounds.bottom <= sheet.findObject(By.res("action-highlight")).visibleBounds.top)
        assertEquals(listOf("highlight", "copy", "share", "translate"), actions(sheet))
        screenshot("select-word")

        // Dragging the end handle to the end of the sentence selects it; now keeping it comes first, and nothing is defined.
        sheet = Selecting.dragToSentenceEnd(view, saw) { screenshot("select-drag") }
        val text = (view.book!!.chapters[saw.chapter].blocks[saw.block] as Paragraph).text.text
        val selected = selectedText(view)
        assertTrue("Selected \"$selected\"", selected == text.substring(saw.start, saw.stop) || selected == text.substring(saw.start, saw.stop + 1))
        assertNull(sheet.findObject(By.res("headword")))
        assertNull(sheet.findObject(By.res("no-definition")))
        assertEquals(listOf("highlight", "copy", "share", "translate"), actions(sheet))
        assertTrue("The actions aren't first", sheet.findObject(By.res("action-highlight")).visibleBounds.top - sheet.visibleBounds.top < Device.px(24f) * 4)
        screenshot("select-sentence")

        // Back closes the sheet and clears the selection.
        ui.pressBack()
        Selecting.sheetGone()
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

        val sheet = Selecting.longPress(view, found)
        assertEquals(match.value, selectedText(view))
        assertEquals("translate", actions(sheet).first())
        assertNull(sheet.findObject(By.res("headword")))
        assertNull(sheet.findObject(By.res("no-definition")))
        screenshot("select-french")
        ui.pressBack()
        Selecting.sheetGone()
    }

    @Test
    fun aWordTheDictionaryLacksSaysSoInOneLine() {
        openFromAnotherApp(Books.FRANKENSTEIN)
        val view = reader(Books.FRANKENSTEIN_TITLE)
        // Victor's friend's surname is in no dictionary.
        val name = Selecting.find(view.book!!, "Clerval")
        val sheet = Selecting.longPress(view, name)
        assertEquals("“Clerval” isn’t in the dictionary.", sheet.findObject(By.res("no-definition")).text)
        assertEquals("highlight", actions(sheet).first())
        screenshot("select-unknown")
        ui.pressBack()
        Selecting.sheetGone()
        SystemClock.sleep(200)
        assertNull(onMain { view.selected })
    }
}
