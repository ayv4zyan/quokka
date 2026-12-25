package app.quokka

import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.quokka.Device.onMain
import app.quokka.Device.openFromAnotherApp
import app.quokka.Device.reader
import app.quokka.Device.screenshot
import app.quokka.Device.settled
import app.quokka.engine.model.Paragraph
import app.quokka.engine.model.Reading
import app.quokka.engine.position.Position
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** The small readings a Japanese novel prints beside its characters. */
@RunWith(AndroidJUnit4::class)
class ReadingsTest {
    @Test
    fun readingsStandOverTheirCharactersAndStayOutOfSelectedText() {
        openFromAnotherApp(Books.KUSAMAKURA)
        val view = reader(Books.KUSAMAKURA_TITLE)
        val chapter = view.book!!.chapters.first { chapter ->
            chapter.blocks.any { it is Paragraph && it.plainText().startsWith("山路を登りながら") }
        }
        val index = chapter.blocks.indexOfFirst { it.plainText().startsWith("山路を登りながら") }
        val text = (chapter.blocks[index] as Paragraph).text
        val reading = text.spans.first { it.style is Reading }
        assertEquals("山路" to Reading("やまみち"), text.text.substring(reading.start, reading.end) to reading.style)

        val first = Position(chapter.index, index, reading.start)
        onMain { view.jumpTo(first) }
        settled(view)
        screenshot("readings")

        // Ink stands in the upper part of the line, over the characters that have a reading and not over the ones that don't.
        val lineTop = checkNotNull(onMain { view.lineTopOf(first) })
        fun ink(offset: Int): Int {
            val center = checkNotNull(onMain { view.centerOf(first.copy(offset = offset)) })
            val size = onMain { view.resources.displayMetrics.density }.times(16).toInt()
            val location = IntArray(2).also { onMain { view.getLocationOnScreen(it) } }
            val pixels = Device.pixels()
            var dark = 0
            for (x in center.x.toInt() - size / 2 until center.x.toInt() + size / 2) {
                for (y in lineTop until lineTop + size / 2) {
                    if (Color.luminance(pixels.getPixel(location[0] + x, location[1] + y)) < 0.4f) dark++
                }
            }
            return dark
        }
        assertTrue("No reading over 山", ink(reading.start) > 10)
        assertEquals("Something over を", 0, ink(text.text.indexOf('を')))

        // The characters are ordinary text: a long press selects the word without its reading.
        val center = checkNotNull(onMain { view.centerOf(first) })
        Device.longPress(center.x, center.y) { view.selected != null }
        val selected = checkNotNull(Selecting.selectedText(view))
        assertTrue("Selected \"$selected\"", selected.startsWith("山"))
        assertTrue("The reading was selected too: \"$selected\"", "や" !in selected)
        screenshot("readings-selected")
    }
}
