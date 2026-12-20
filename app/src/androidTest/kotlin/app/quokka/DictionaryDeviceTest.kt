package app.quokka

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import app.quokka.dictionary.WordContext
import app.quokka.reader.Screen
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.regex.Pattern

@RunWith(AndroidJUnit4::class)
class DictionaryDeviceTest {
    @Test
    fun longPressingEachBankInOneParagraphChangesTheFirstVisibleDefinition() {
        val app = QuokkaApp.of(Device.instrumentation.targetContext)
        val title = "Four meanings"
        val text = "She looked up at the sky. She deposited money at the bank by the river bank. The food bank is closed. The plane began to bank. She had to deposit her paycheck. The bank was nearby."
        val meanings = listOf("a financial institution", "sloping land", "a supply or stock", "tip laterally", "a financial institution")
        val starts = Regex("bank").findAll(text).map { it.range.first }.toList()
        assertEquals(meanings.size, starts.size)
        val definitions = app.dictionary.lookup("bank")!!.entries.flatMap { it.senses }.map { it.definition }.toSet()
        val file = File.createTempFile("meanings", ".epub", app.cacheDir)
        try {
            file.writeBytes(Books.epub(title, false, body = "<p>$text</p>"))
            ActivityScenario.launch(MainActivity::class.java).use {
                val model = Device.viewModel()
                Device.onMain { model.start(Intent(Intent.ACTION_VIEW, Uri.fromFile(file))) }
                val view = Device.reader(title)
                val id = (model.screen.value as Screen.Reading).book.id
                try {
                    val sky = text.indexOf("sky")
                    Selecting.longPress(view, Selecting.Found(0, 0, sky, sky + 3, text.indexOf('.')))
                    val cue = By.text(app.getString(R.string.likely_here))
                    assertEquals(1, Selecting.sheet().findObjects(cue).size)
                    Device.ui.pressBack()
                    Selecting.barGone()
                    Selecting.sheetGone()

                    for ((start, expected) in starts.zip(meanings)) {
                        Selecting.longPress(view, Selecting.Found(0, 0, start, start + 4, text.indexOf('.', start)))
                        assertEquals("bank", Selecting.selectedText(view))
                        val sheet = Selecting.sheet()
                        assertTrue(sheet.findObjects(cue).isEmpty())
                        val first = sheet.findObjects(By.text(Pattern.compile(".+")))
                            .filter { it.text in definitions }.minBy { it.visibleBounds.top }.text
                        assertTrue("Expected $expected at $start, got $first", first.startsWith(expected))
                        Device.ui.pressBack()
                        Selecting.barGone()
                        Selecting.sheetGone()
                    }
                } finally {
                    Device.onMain { model.close() }
                    runBlocking(app.disk) {
                        app.shelf.forget(id)
                        app.books.remove(id)
                        app.shelf.refresh()
                    }
                }
            }
        } finally {
            file.delete()
        }
    }

    @Test
    fun installedDictionaryRanksEachOccurrenceAndReportsWarmLookupLatency() {
        val instrumentation = Device.instrumentation
        val dictionary = QuokkaApp.of(instrumentation.targetContext).dictionary
        val passage = "She deposited money at the bank by the river bank."
        val selections = listOf(
            Triple(passage, passage.indexOf("bank"), "bank"),
            Triple(passage, passage.lastIndexOf("bank"), "bank"),
            Triple("She went for a run.", 15, "run"),
            Triple("She clicked the mouse.", 16, "mouse"),
            Triple("She was certain he would return.", 8, "certain"),
            Triple("A certain person called.", 2, "certain"),
            Triple("We heard a noise from the stable.", 26, "stable"),
            Triple("She did not laugh.", 12, "laugh"),
            Triple("She played the piano every night.", 4, "played"),
            Triple("He told her to go.", 3, "told"),
            Triple("She told him the news.", 4, "told"),
            Triple("They finally managed to meet their goal.", 24, "meet"),
            Triple("He called me last night.", 3, "called"),
            Triple("They called their daughter Rose.", 5, "called"),
            Triple("Bright sunlight made the pupil shrink.", 25, "pupil"),
            Triple("The farmer herded the sheep back into the pen.", 42, "pen"),
        )
        val expected = listOf(
            "financial institution", "sloping land", "traveling on foot", "electronic device",
            "feeling no doubt", "not specified", "farm building", "produce laughter", "perform music",
            "give instructions", "let something be", "satisfy", "telephone", "name", "iris", "livestock",
        )
        val times = mutableListOf<Long>()
        repeat(50) { round ->
            for ((index, selection) in selections.withIndex()) {
                val (text, start, word) = selection
                val begin = System.nanoTime()
                val context = WordContext.around(text, start, start + word.length)
                val result = dictionary.lookup(word, context)!!
                val elapsed = System.nanoTime() - begin
                if (round >= 10) times += elapsed / 1000
                val definition = result.entries.first().senses.first().definition
                assertTrue("$word at $start gave $definition", expected[index] in definition)
            }
        }
        times.sort()
        val report = "Warm dictionary lookup (${times.size} samples) median ${times[times.size / 2]} µs, p95 ${times[times.size * 95 / 100]} µs"
        instrumentation.sendStatus(0, Bundle().apply { putString("stream", "\n$report\n") })
    }
}
