package app.quokka

import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import app.quokka.Device.onMain
import app.quokka.Device.openFromAnotherApp
import app.quokka.Device.reader
import app.quokka.Device.screenshot
import app.quokka.Device.settled
import app.quokka.Device.ui
import app.quokka.engine.model.NoteRef
import app.quokka.engine.position.Locators
import app.quokka.engine.position.Position
import app.quokka.engine.position.ReadingStream
import app.quokka.library.TAG_BOOK
import app.quokka.library.TAG_EMPTY
import app.quokka.reader.ReaderView
import app.quokka.reader.chrome.TAG_BAR
import app.quokka.reader.chrome.TAG_TIME_LEFT
import app.quokka.style.Face
import app.quokka.style.TAG_BUTTON
import app.quokka.style.TAG_SHEET
import app.quokka.style.Theme
import app.quokka.style.tagOf
import app.quokka.library.TAG_SHEET as BOOK_SHEET
import app.quokka.reader.search.TAG_COUNT as SEARCH_COUNT
import app.quokka.reader.search.TAG_FIELD as SEARCH_FIELD
import app.quokka.reader.search.TAG_SHEET as SEARCH_SHEET
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

/**
 * The typeface and the theme, chosen from the "Aa" sheet: each one sets the page again live, at
 * the reader's line, and the choice outlives the process. `scripts/e2e.sh` runs [keep], kills the
 * app, then runs [returnAfterKill] in a new process; the other tests run on their own.
 */
@RunWith(AndroidJUnit4::class)
class StyleTest {
    private val step = InstrumentationRegistry.getArguments().getString("style")
    private val app get() = QuokkaApp.of(Device.instrumentation.targetContext)

    /** Every test leaves the style as a reader starts with it, and the phone light. */
    @After
    fun restore() {
        if (step == "keep") return
        onMain {
            app.style.choose(Face.DEFAULT)
            app.style.choose(Theme.AUTO)
        }
        if (Device.instrumentation.targetContext.resources.configuration.isNightModeActive) {
            Device.shell("cmd uimode night no")
        }
    }

    @Test
    fun eachTypefaceSetsThePageLiveAtTheSameLine() {
        assumeTrue(step == null)
        val view = open(Books.FRANKENSTEIN, Books.FRANKENSTEIN_TITLE, Position(8, 2))
        Device.readOn(-Device.px(12f).toInt())
        val before = settled(view)
        val top = checkNotNull(onMain { view.lineTopOf(before.position) })
        assertTrue(top > Device.readingTop(view))
        openSheet()
        for (face in Face.entries.drop(1) + Face.DEFAULT) {
            ui.findObject(By.res(tagOf(face))).click()
            Device.waitFor { onMain { view.face }.takeIf { it == face } }
            val after = settled(view)
            // The line that held the first word on screen is still the first line, at the same height.
            assertEquals("In ${face.name}", before, after)
            assertEquals("In ${face.name}", top, onMain { view.lineTopOf(after.position) })
            assertTrue("${face.name} isn't checked", ui.findObject(By.res(tagOf(face))).isChecked)
            screenshot("face-${face.name.lowercase()}") {
                val bounds = ui.findObject(By.res(tagOf(face))).visibleBounds
                val color = Device.activity().getColor(R.color.theme_secondary_container)
                Device.waitFor(what = "the selected typeface swatch to finish changing color") {
                    val shot = Device.pixels()
                    try {
                        Unit.takeIf { shot.getPixel(bounds.left + bounds.width() / 8, bounds.centerY()) == color }
                    } finally {
                        shot.recycle()
                    }
                }
            }
        }
    }

    @Test
    fun eachThemeSetsThePageLiveAtTheSameLineWithoutRecreatingTheActivity() {
        assumeTrue(step == null)
        val view = open(Books.FRANKENSTEIN, Books.FRANKENSTEIN_TITLE, Position(8, 2))
        val activity = Device.activity()
        val before = settled(view)
        val top = Device.readingTop(view)
        openSheet()

        fun check(theme: Theme, night: Boolean) {
            Device.waitFor { onMain { activity.resources.configuration.isNightModeActive == night }.takeIf { it } }
            Device.waitFor { pageIs(night).takeIf { it } }
            // The same activity and the same view: the change happened in place.
            assertSame(activity, Device.activity())
            assertSame(view, onMain { activity.findViewById<ReaderView>(R.id.reader) })
            val after = settled(view)
            assertEquals("In ${theme.name}", before, after)
            assertEquals("In ${theme.name}", top, onMain { view.lineTopOf(after.position) })
            assertTrue(ui.findObject(By.res(tagOf(theme))).isChecked)
        }

        ui.findObject(By.res(tagOf(Theme.DARK))).click()
        check(Theme.DARK, night = true)
        screenshot("theme-dark")
        ui.findObject(By.res(tagOf(Theme.LIGHT))).click()
        check(Theme.LIGHT, night = false)
        screenshot("theme-light")

        // Auto follows the phone, live.
        ui.findObject(By.res(tagOf(Theme.AUTO))).click()
        check(Theme.AUTO, night = false)
        Device.shell("cmd uimode night yes")
        check(Theme.AUTO, night = true)
        screenshot("theme-auto-night")
        Device.shell("cmd uimode night no")
        check(Theme.AUTO, night = false)
    }

    /** Chooses Fira Sans and Dark, then leaves the app; [returnAfterKill] finds them after the process is killed. */
    @Test
    fun keep() {
        assumeTrue(step == "keep")
        open(Books.FRANKENSTEIN, Books.FRANKENSTEIN_TITLE, Position(8, 2))
        openSheet()
        ui.findObject(By.res(tagOf(Face.FIRA_SANS))).click()
        ui.findObject(By.res(tagOf(Theme.DARK))).click()
        Device.waitFor { pageIs(night = true).takeIf { it } }
        ui.pressBack()
        ui.pressHome()
        Device.waitForStopped()
    }

    @Test
    fun returnAfterKill() {
        assumeTrue(step == "return")
        val context = Device.instrumentation.targetContext
        context.startActivity(context.packageManager.getLaunchIntentForPackage(context.packageName)!!.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        // From the splash screen to the book, nothing on screen is ever a light page.
        val deadline = SystemClock.uptimeMillis() + 1_500
        var frames = 0
        while (SystemClock.uptimeMillis() < deadline) {
            val shot = Device.pixels()
            val pixel = shot.getPixel(PAGE_X, shot.height / 2)
            shot.recycle()
            assertTrue("A light frame (%06x) while starting in the dark".format(pixel and 0xFFFFFF), luminance(pixel) < 0.5)
            frames++
        }
        val view = reader(Books.FRANKENSTEIN_TITLE)
        assertEquals(Face.FIRA_SANS, onMain { view.face })
        val activity = Device.activity()
        assertTrue(onMain { activity.resources.configuration.isNightModeActive })
        assertTrue(pageIs(night = true))
        openSheet()
        assertTrue(ui.findObject(By.res(tagOf(Face.FIRA_SANS))).isChecked)
        assertTrue(ui.findObject(By.res(tagOf(Theme.DARK))).isChecked)
        screenshot("style-after-relaunch")
        ui.pressBack()
        assertTrue("Saw only $frames frames while starting", frames > 3)
    }

    /**
     * A Gutenberg novel and an IDPF sample in every face, light and dark, for review: the page
     * with the chrome hidden, so the text is the screen.
     */
    @VisualReview
    @Test
    fun everyFaceInEveryThemeForReview() {
        assumeTrue(step == null)
        for ((file, title, at) in listOf(
            Triple(Books.FRANKENSTEIN, Books.FRANKENSTEIN_TITLE, Position(8, 2)),
            Triple(Books.GEORGIA, Books.GEORGIA_TITLE, Position(2, 0)),
        )) {
            val view = open(file, title, at)
            hideChrome()
            for (theme in listOf(Theme.LIGHT, Theme.DARK)) {
                onMain { app.style.choose(theme) }
                Device.waitFor { pageIs(night = theme == Theme.DARK).takeIf { it } }
                for (face in Face.entries) {
                    onMain { app.style.choose(face) }
                    Device.waitFor { onMain { view.face }.takeIf { it == face } }
                    settled(view)
                    screenshot("style-${title.substringBefore(';').lowercase()}-${face.name.lowercase()}-${theme.name.lowercase()}")
                }
            }
            onMain { app.style.choose(Face.DEFAULT) }
            onMain { app.style.choose(Theme.AUTO) }
        }
    }

    /**
     * Everything around the text in the dark, for review: the library empty and full, the book's
     * sheet, the chrome, every sheet over the text, and the card that ends a book.
     */
    @VisualReview
    @Test
    fun theAppInTheDarkForReview() {
        assumeTrue(step == null)
        onMain { app.style.choose(Theme.DARK) }
        Device.emptyLibrary()
        Device.launch()
        Device.library()
        assertNotNull(ui.wait(Until.findObject(By.res(TAG_EMPTY)), 5_000))
        Device.steadyNode(By.res(TAG_EMPTY))
        screenshot("dark-library-empty")

        val view = open(Books.FRANKENSTEIN, Books.FRANKENSTEIN_TITLE, Position(8, 2))
        Device.waitFor { pageIs(night = true).takeIf { it } }
        screenshot("dark-reader")
        openSheet()
        screenshot("dark-style-sheet")
        ui.pressBack()
        assertTrue(ui.wait(Until.gone(By.res(TAG_SHEET)), 5_000))

        // A word's meaning, then a highlighted sentence and the list of highlights.
        val saw = Selecting.find(view.book!!, "saw")
        Selecting.longPress(view, saw)
        screenshot("dark-select-word")
        val bar = Selecting.dragToSentenceEnd(view, saw)
        screenshot("dark-select-sentence")
        bar.findObject(By.res("action-highlight")).click()
        Selecting.barGone()
        screenshot("dark-highlight")
        if (!ui.hasObject(By.res(TAG_BAR))) Device.tap(ui.displayWidth / 2, ui.displayHeight / 2)
        ui.wait(Until.findObject(By.res(TAG_BAR)), 5_000).findObject(By.desc("Highlights")).click()
        Device.steadyNode(By.res("highlights-sheet"))
        screenshot("dark-highlights-sheet")
        ui.pressBack()
        assertTrue(ui.wait(Until.gone(By.res("highlights-sheet")), 5_000))

        // Search, with the matches marked on the text above the sheet.
        ui.wait(Until.findObject(By.res(TAG_BAR)), 5_000).findObject(By.desc("Search")).click()
        ui.wait(Until.findObject(By.res(SEARCH_FIELD)), 5_000).text = "the"
        Device.keyboardUp()
        Device.steadyNode(By.res(SEARCH_COUNT), timeoutMs = 15_000)
        screenshot("dark-search")
        // Back puts the keyboard away, then the sheet.
        ui.pressBack()
        Device.keyboardGone()
        if (ui.hasObject(By.res(SEARCH_SHEET))) ui.pressBack()
        assertTrue(ui.wait(Until.gone(By.res(SEARCH_SHEET)), 5_000))

        // A footnote in its sheet.
        val georgia = open(Books.GEORGIA, Books.GEORGIA_TITLE, Position(2, 0))
        Noting.tap(georgia, Noting.find(georgia.book!!) { style, _ -> style is NoteRef })
        Noting.sheet()
        screenshot("dark-note")
        ui.pressBack()
        Noting.sheetGone()

        // The end of a book: the card, and the bar saying the book is finished.
        openFromAnotherApp(Books.WASTELAND)
        val poem = reader(Books.WASTELAND_TITLE)
        val stream = ReadingStream(poem.book!!)
        onMain { poem.restore(Locators.locate(poem.book!!, stream.position(stream.size - 1))) }
        settled(poem)
        Device.flingForward()
        Device.waitFor { onMain { poem.endShown }.takeIf { it } }
        settled(poem)
        if (!ui.hasObject(By.res(TAG_BAR))) Device.tap(ui.displayWidth / 2, ui.displayHeight / 4)
        assertEquals("Book finished", ui.wait(Until.findObject(By.res(TAG_TIME_LEFT)), 5_000).text)
        screenshot("dark-finish-card")

        val button = checkNotNull(onMain { poem.finishButton() }) { "The card's button isn't on screen" }
        Device.tap(button.centerX(), button.centerY())
        Device.steadyNode(By.res(TAG_BOOK))
        screenshot("dark-library")
        ui.findObjects(By.res(TAG_BOOK)).first().longClick()
        Device.steadyNode(By.res(BOOK_SHEET))
        screenshot("dark-book-sheet")
        ui.pressBack()
    }

    /** Opens [file] at [at] with the chrome up and nothing for back to undo. */
    private fun open(file: String, title: String, at: Position): ReaderView {
        openFromAnotherApp(file)
        val view = reader(title)
        Device.restoreAt(view, at)
        settled(view)
        if (!ui.wait(Until.hasObject(By.res(TAG_BAR)), 2_000)) Device.tap(ui.displayWidth / 2, ui.displayHeight / 2)
        assertNotNull("The chrome isn't up", ui.wait(Until.findObject(By.res(TAG_BAR)), 5_000))
        return view
    }

    private fun openSheet() {
        ui.findObject(By.res(TAG_BUTTON)).click()
        assertNotNull("The sheet didn't open", ui.wait(Until.findObject(By.res(TAG_SHEET)), 5_000))
        // Up and still, so its buttons are where they will stay.
        Device.steadyNode(By.res(tagOf(Theme.AUTO)))
    }

    private fun hideChrome() {
        if (ui.hasObject(By.res(TAG_BAR))) ui.pressBack()
        assertTrue(ui.wait(Until.gone(By.res(TAG_BAR)), 5_000))
    }

    /** Whether the page's margin on screen is the dark page's color, or the light page's when not [night]. */
    private fun pageIs(night: Boolean): Boolean {
        val shot = Device.pixels()
        val pixel = shot.getPixel(PAGE_X, shot.height / 3)
        shot.recycle()
        return close(pixel, pageColor(night))
    }

    /** The reading page's color in the dark theme when [night], else in the light one. */
    private fun pageColor(night: Boolean): Int {
        val context = Device.instrumentation.targetContext
        val configuration = Configuration(context.resources.configuration).apply {
            uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or if (night) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
        }
        return context.createConfigurationContext(configuration).getColor(R.color.reading_page)
    }

    private fun close(a: Int, b: Int) = abs(Color.red(a) - Color.red(b)) + abs(Color.green(a) - Color.green(b)) + abs(Color.blue(a) - Color.blue(b)) < 12

    private fun luminance(color: Int) = (0.2126f * Color.red(color) + 0.7152f * Color.green(color) + 0.0722f * Color.blue(color)) / 255f

    private companion object {
        /** A column of the left margin, clear of the text and of the re-entry mark. */
        const val PAGE_X = 4
    }
}
