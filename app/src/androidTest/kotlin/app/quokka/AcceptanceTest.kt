package app.quokka

import android.graphics.Color
import android.graphics.Rect
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import app.quokka.Device.flingForward
import app.quokka.Device.launch
import app.quokka.Device.library
import app.quokka.Device.onMain
import app.quokka.Device.openFromAnotherApp
import app.quokka.Device.reader
import app.quokka.Device.settled
import app.quokka.Device.ui
import app.quokka.Device.waitFor
import app.quokka.Selecting.actions
import app.quokka.Selecting.selectedText
import app.quokka.engine.model.Image
import app.quokka.engine.model.NoteRef
import app.quokka.engine.model.Stream
import app.quokka.engine.position.Contents
import app.quokka.engine.position.Locators
import app.quokka.engine.position.Position
import app.quokka.engine.position.ReadingStream
import app.quokka.library.TAG_ADD
import app.quokka.library.TAG_ADDING
import app.quokka.library.TAG_BOOK
import app.quokka.library.TAG_CANT_OPEN
import app.quokka.library.TAG_CONTINUE
import app.quokka.library.TAG_EMPTY
import app.quokka.library.TAG_REMOVE
import app.quokka.library.TAG_SHEET
import app.quokka.library.TAG_SHELF
import app.quokka.reader.ReaderView
import app.quokka.reader.chrome.TAG_BAR
import app.quokka.reader.chrome.TAG_BUBBLE
import app.quokka.reader.chrome.TAG_SCRUBBER
import app.quokka.reader.chrome.TAG_TIME_LEFT
import app.quokka.reader.chrome.TAG_TITLE
import app.quokka.reader.layout.Typography
import app.quokka.reader.search.TAG_COUNT
import app.quokka.reader.search.TAG_FIELD
import app.quokka.reader.search.TAG_RESULT
import app.quokka.style.Face
import app.quokka.style.Theme
import app.quokka.style.tagOf
import app.quokka.reader.search.TAG_SHEET as SEARCH_SHEET
import app.quokka.style.TAG_BUTTON as STYLE_BUTTON
import app.quokka.style.TAG_SHEET as STYLE_SHEET
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * The plan's definition of done: each of its features F1 to F20, driven through the real app the
 * way a reader uses it, checking what the reader sees. Each test leaves a screenshot named after
 * its feature, which `scripts/e2e.sh` puts in a table in `build/e2e/acceptance.md`.
 *
 * F2 and F15 are about coming back after the system has killed the app. `scripts/e2e.sh` runs
 * their "leave" halves, kills the app, then runs their "return" halves in a new process.
 */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class AcceptanceTest {
    private val app get() = QuokkaApp.of(Device.instrumentation.targetContext)
    private val phase = InstrumentationRegistry.getArguments().getString("acceptance")

    @Test
    fun f01_openFromAnotherApp() {
        fresh()
        // The reader is in Files: Quokka isn't on screen. A tap on the book opens it, straight at its first line.
        ui.pressHome()
        openFromAnotherApp(Books.FRANKENSTEIN)
        val view = reader(Books.FRANKENSTEIN_TITLE)
        assertFalse("The library showed", ui.hasObject(By.res(TAG_SHELF)))
        assertEquals(Position(0, 0, 0), settled(view).position)
        assertTextShown(view)
        shot("f01")

        // A messenger may label the file as any file. Quokka opens it by its .epub name, just the same.
        ui.pressHome()
        assertTrue(ui.wait(Until.gone(By.pkg(PACKAGE)), 5_000))
        openFromAnotherApp(Books.WASTELAND, type = "application/octet-stream")
        // Android asks which app opens it when another app takes any file too, as Google Play
        // services may, depending on the phone; then Quokka, picked once, opens it.
        val asked = waitFor {
            when {
                ui.hasObject(By.textStartsWith("Open with")) -> true
                ui.hasObject(By.pkg(PACKAGE)) -> false
                else -> null
            }
        }
        if (asked) {
            // The first time it lists the apps; once Quokka was picked, it offers Quokka first.
            if (!ui.hasObject(By.res("android:id/button_once").enabled(true))) {
                checkNotNull(ui.wait(Until.findObject(By.text("Quokka")), 5_000)) { "Quokka isn't in \"Open with\"" }.click()
            }
            checkNotNull(ui.wait(Until.findObject(By.res("android:id/button_once").enabled(true)), 5_000)) { "No \"Just once\"" }.click()
        }
        val poem = reader(Books.WASTELAND_TITLE)
        assertTextShown(poem)
        shot("f01-messenger")
        assertEquals(2, app.library.shelf().size)
    }

    @Test
    fun f02_launchOpensTheLastBookAtTheExactLine() {
        assumeTrue("Runs around a kill: scripts/e2e.sh runs its halves", phase != null)
        if (phase == LEAVE) {
            openFromAnotherApp(Books.FRANKENSTEIN)
            val view = reader(Books.FRANKENSTEIN_TITLE)
            onMain { view.jumpTo(Position(8, 2)) }
            settled(view)
            // A fling stops anywhere, so the reader's line starts in the middle of a paragraph.
            flingForward()
            val here = settled(view).position
            Device.writeShared(F02_PLACE, "${here.chapter} ${here.block} ${here.offset}")
            shot("f02-left")
            ui.pressHome()
            ui.waitForIdle()
            SystemClock.sleep(1_000)
            return
        }
        val (chapter, block, offset) = checkNotNull(Device.readShared(F02_PLACE)) { "The leave half didn't run" }.trim().split(' ').map(String::toInt)
        launch()
        // Straight into the book: the library never shows on the way.
        val deadline = SystemClock.uptimeMillis() + 30_000
        var view: ReaderView? = null
        while (view == null && SystemClock.uptimeMillis() < deadline) {
            assertFalse("The library showed on the way to the book", ui.hasObject(By.res(TAG_SHELF)))
            view = runCatching { reader(Books.FRANKENSTEIN_TITLE, timeoutMs = 200) }.getOrNull()
        }
        val now = settled(checkNotNull(view) { "The book never opened" }).position
        assertEquals(Position(chapter, block, offset), now)
        // The very line: at the top, just below the status bar.
        assertEquals(Device.readingTop(view), onMain { view.lineTopOf(now) })
        assertTextShown(view)
        shot("f02")
    }

    @Test
    fun f03_reentryMarkOnTheLastLineRead() {
        resetReader()
        val view = open(Books.FRANKENSTEIN, Books.FRANKENSTEIN_TITLE, Position(8, 2))
        // A jump puts away the mark the book opened with.
        onMain { view.jumpTo(Position(8, 3)) }
        settled(view)
        assertNull(onMain { view.markedLine })

        // Away to another app, and back.
        ui.pressHome()
        assertTrue(ui.wait(Until.gone(By.pkg(PACKAGE)), 5_000))
        Device.waitForStopped()
        launch()
        val returned = reader(Books.FRANKENSTEIN_TITLE)
        val here = settled(returned).position
        assertEquals(here, waitFor { onMain { returned.markedLine } })
        val top = checkNotNull(onMain { returned.lineTopOf(here) })
        val line = (Device.px(onMain { returned.textSizeSp }) * 1.5f).toInt()
        assertTrue("No mark beside the line", waitFor { Device.markPixels(top, line).takeIf { it > 100 } } > 100)
        shot("f03")

        // Once the reader has read a screen on, the mark is gone: back at the line, nothing marks it.
        repeat(3) { Device.readOn(ui.displayHeight / 2) }
        settled(returned)
        repeat(3) { Device.readOn(-ui.displayHeight / 2) }
        settled(returned)
        val again = checkNotNull(onMain { returned.lineTopOf(here) })
        assertTrue("The line isn't on screen: $again", again in 0 until ui.displayHeight - line)
        assertEquals(0, waitFor { Device.markPixels(again, line).takeIf { it == 0 } })
    }

    @Test
    fun f04_oneContinuousScrollThroughTheBook() {
        resetReader()
        openFromAnotherApp(Books.FRANKENSTEIN)
        val view = reader(Books.FRANKENSTEIN_TITLE)
        val book = view.book!!
        // The last paragraph of a letter in the middle of the book, with the next one after it.
        val chapter = (3 until book.chapters.size - 1).first { book.chapters[it].linear && book.chapters[it + 1].linear }
        onMain { view.jumpTo(Position(chapter, book.chapters[chapter].blocks.size - 1)) }
        settled(view)
        // One screen holds the end of one chapter and the start of the next: no page break, no gap.
        val chapters = chaptersOnScreen(view)
        assertTrue("Chapters on screen: $chapters", chapter in chapters && chapter + 1 in chapters)
        shot("f04")

        // Dragging on across the join, the text follows the finger exactly: nothing loads in and jumps.
        val step = ui.displayHeight / 3
        // The text starts moving once the finger has moved past the touch slop, as in any Android list.
        val moves = step - ViewConfiguration.get(view.context).scaledTouchSlop
        repeat(4) {
            val y = ui.displayHeight * 3 / 4f
            val held = checkNotNull(onMain { view.positionAt(ui.displayWidth / 2f, y) }) { "No text at $y" }
            val before = checkNotNull(onMain { view.lineTopOf(held) })
            Device.readOn(step)
            settled(view)
            val after = checkNotNull(onMain { view.lineTopOf(held) })
            assertTrue("The line moved ${before - after} px, not $moves px", abs(before - after - moves) <= Device.px(2f))
            assertTextShown(view)
        }
        assertTrue("Never reached the next chapter", settled(view).position.chapter > chapter)
        shot("f04-after")

        // A fling carries on through the book the same way.
        flingForward()
        assertTrue(settled(view).position.chapter > chapter)
        assertTextShown(view)
    }

    @Test
    fun f05_pinchResizesTheTextAroundTheFingers() {
        resetReader()
        val view = open(Books.FRANKENSTEIN, Books.FRANKENSTEIN_TITLE, Position(6, 4))
        hideChrome()
        val surface = ui.findObject(By.res(PACKAGE, "reader"))
        val center = surface.visibleCenter

        fun pinch(open: Boolean, name: String) {
            val before = onMain { view.textSizeSp }
            val under = checkNotNull(onMain { view.positionAt(center.x.toFloat(), center.y.toFloat()) })
            if (open) surface.pinchOpen(0.6f) else surface.pinchClose(0.6f)
            settled(view)
            shot(name)
            val after = onMain { view.textSizeSp }
            if (open) assertTrue("Text size $before -> $after", after > before * 1.1f) else assertTrue("Text size $before -> $after", after < before / 1.1f)
            // The line that held the word under the fingers is still under them.
            val lineTop = checkNotNull(onMain { view.lineTopOf(under) })
            val line = Device.px(after) * 1.5f
            assertTrue("The line moved: top $lineTop, fingers at ${center.y}", center.y >= lineTop - line * 0.3f && center.y <= lineTop + line * 1.3f)
            // The size is the reader's, in every book from now on.
            assertEquals(after, app.style.textSizeSp)
        }
        pinch(open = true, name = "f05")
        pinch(open = false, name = "f05-smaller")
    }

    @Test
    fun f06_typefacesPreviewedLiveAndThemeFollowsThePhone() {
        resetReader()
        val view = open(Books.FRANKENSTEIN, Books.FRANKENSTEIN_TITLE, Position(8, 2))
        showChrome()
        val before = settled(view)
        val top = Device.readingTop(view)
        ui.findObject(By.res(STYLE_BUTTON)).click()
        assertNotNull("The Aa sheet didn't open", ui.wait(Until.findObject(By.res(STYLE_SHEET)), 5_000))
        ui.wait(Until.findObject(By.res(tagOf(Theme.AUTO))), 5_000)
        SystemClock.sleep(300)
        // The page above the sheet, which starts a drag handle above the swatches.
        val above = Rect(0, top, ui.displayWidth, ui.findObject(By.res(tagOf(Face.DEFAULT))).visibleBounds.top - Device.px(64f).toInt())
        assertTrue("The sheet covers the page: $above", above.height() > ui.displayHeight / 4)

        // Each face sets the page again at once, above the sheet, at the same line.
        val looks = mutableSetOf(pageLook(above))
        assertTrue("${Face.entries.size} faces", Face.entries.size in 3..4)
        for (face in Face.entries.drop(1) + Face.DEFAULT) {
            ui.findObject(By.res(tagOf(face))).click()
            waitFor { onMain { view.face }.takeIf { it == face } }
            val after = settled(view)
            assertEquals("In ${face.name}", before, after)
            assertEquals("In ${face.name}", top, onMain { view.lineTopOf(after.position) })
            looks += pageLook(above)
            if (face == Face.entries[1]) shot("f06")
        }
        assertEquals("The faces don't look different", Face.entries.size, looks.size)

        // Light and dark follow the phone, live, at the same line.
        ui.findObject(By.res(tagOf(Theme.AUTO))).click()
        try {
            Device.shell("cmd uimode night yes")
            waitFor { pageIsDark(view).takeIf { it } }
            assertEquals(before, settled(view))
            shot("f06-night")
            Device.shell("cmd uimode night no")
            waitFor { (!pageIsDark(view)).takeIf { it } }
            assertEquals(before, settled(view))
        } finally {
            Device.shell("cmd uimode night no")
        }
    }

    @Test
    fun f07_aWordShowsItsMeaningASentenceWhatToDoWithIt() {
        resetReader()
        openFromAnotherApp(Books.FRANKENSTEIN)
        val view = reader(Books.FRANKENSTEIN_TITLE)
        val saw = Selecting.find(view.book!!, "saw")

        // One word: its meaning, at once, in the sheet, and the actions just under the word, a short move for the thumb.
        // "saw" is most likely the verb "see".
        Selecting.longPress(view, saw)
        assertEquals("saw", selectedText(view))
        val sheet = Selecting.sheet()
        assertEquals("see", sheet.findObject(By.res("headword")).text)
        var bar = Selecting.bar()
        assertEquals(listOf("highlight", "copy", "share", "translate"), actions(bar))
        Selecting.assertUnderTheFinger(view, bar)
        shot("f07")

        // A sentence: keeping it or passing it on comes first, and nothing is defined.
        bar = Selecting.dragToSentenceEnd(view, saw)
        assertTrue("Selected \"${selectedText(view)}\"", selectedText(view)!!.length > 40)
        Selecting.sheetGone()
        assertNull(ui.findObject(By.res("headword")))
        assertEquals("highlight", actions(bar).first())
        Selecting.assertUnderTheFinger(view, bar)
        shot("f07-sentence")
        ui.pressBack()
        Selecting.barGone()
        assertNull(onMain { view.selected })
    }

    @Test
    fun f08_aFootnoteOpensInASheet() {
        resetReader()
        openFromAnotherApp(Books.GEORGIA)
        val view = reader(Books.GEORGIA_TITLE)
        val ref = Noting.find(view.book!!) { style, label -> style is NoteRef && style.target.stream == Stream.NOTES && label == "1" }
        Noting.tap(view, ref)
        val sheet = Noting.sheet().first
        val place = settled(view)
        val text = Noting.text()
        assertTrue(text, text.startsWith("1 According to the usual nomenclature"))
        // Over the text, below the reference, which stays where it was.
        assertTrue("The sheet covers the reference", sheet.visibleBounds.top > onMain { view.centerOf(ref.at) }!!.y)
        shot("f08")
        ui.pressBack()
        Noting.sheetGone()
        assertEquals(place, settled(view))
    }

    @Test
    fun f09_aPictureOpensFullscreenAndZooms() {
        resetReader()
        openFromAnotherApp(Books.PRIDE)
        val view = reader(Books.PRIDE_TITLE)
        val stream = ReadingStream(view.book!!)
        val index = (0 until stream.size).first { (stream.block(it) as? Image)?.alt?.startsWith("Reading Jane") == true }
        val at = stream.position(index)
        onMain { view.jumpTo(at) }
        settled(view)
        val inText = checkNotNull(onMain { view.lineTopOf(at) })
        Device.tap(ui.displayWidth / 2, inText + ui.displayHeight / 6)

        // Fullscreen on black, as wide as the screen.
        val viewer = Viewing.viewer()
        assertEquals((stream.block(index) as Image).alt, viewer.contentDescription)
        val fitted = Viewing.still()
        assertTrue("Not fitted: $fitted", fitted.width() > ui.displayWidth * 0.95f)
        assertTrue("Not on black", Viewing.isBlack(fitted.centerX(), (Device.readingTop(view) + fitted.top) / 2))
        shot("f09")

        // Pinching zooms in.
        viewer.pinchOpen(0.4f)
        val zoomed = Viewing.still()
        assertTrue("Not zoomed: $zoomed", zoomed.height() > fitted.height() * 1.15f)
        shot("f09-zoomed")

        // Back returns to the text, which hasn't moved.
        ui.pressBack()
        Viewing.viewerGone()
        assertEquals(inText, onMain { view.lineTopOf(at) })
    }

    @Test
    fun f10_theScrubberIsTheTableOfContents() {
        resetReader()
        val view = open(Books.FRANKENSTEIN, Books.FRANKENSTEIN_TITLE, Position(3, 0))
        showChrome()
        val start = settled(view)
        val handle = ui.findObject(By.res(TAG_SCRUBBER)).visibleCenter
        val x = handle.x.toFloat()
        val toY = ui.displayHeight * 2 / 3f

        // Dragging the handle, a bubble names the chapter the text has moved to, live.
        val down = SystemClock.uptimeMillis()
        Device.touch(down, MotionEvent.ACTION_DOWN, x, handle.y.toFloat())
        for (step in 1..20) {
            Device.touch(down, MotionEvent.ACTION_MOVE, x, handle.y + (toY - handle.y) * step / 20)
            SystemClock.sleep(16)
        }
        val bubble = checkNotNull(ui.wait(Until.findObject(By.res(TAG_BUBBLE)), 5_000)) { "No bubble while dragging" }
        SystemClock.sleep(300)
        val title = ui.findObject(By.res(TAG_BUBBLE)).text ?: bubble.text
        val following = settled(view)
        assertEquals("The bubble doesn't name where the text is", sectionTitle(view, following.position), title)
        shot("f10")
        Device.touch(down, MotionEvent.ACTION_UP, x, toY)

        // Let go, the reader is in that chapter, and the bar names it too.
        val landed = settled(view)
        assertTrue("Still in chapter ${landed.position.chapter}", landed.position.chapter > start.position.chapter + 5)
        assertEquals(title, sectionTitle(view, landed.position))
        assertEquals(title, ui.findObject(By.res(TAG_TITLE)).text)
        // The names are the book's own contents.
        assertTrue(title, Contents(ReadingStream(view.book!!)).sections.any { it.title == title })

        // Back returns to where the reader was.
        ui.pressBack()
        assertEquals(start.position, settled(view).position)
    }

    @Test
    fun f11_progressIsTimeLeftInTheChapter() {
        resetReader()
        // Chapter 7, one of the book's longest.
        val view = open(Books.FRANKENSTEIN, Books.FRANKENSTEIN_TITLE, Position(13, 0))
        showChrome()
        val first = minutesLeft()
        // About 230 words a minute, from the reader's line to the end of the chapter.
        val expected = (wordsLeftInSection(view, settled(view).position) + 229) / 230
        assertTrue("$first min left, about $expected expected", abs(first - expected) <= max(1, expected / 10))
        // Nothing on the bar counts pages or percent.
        val bar = ui.findObject(By.res(TAG_BAR))
        val words = bar.findObjects(By.textContains("")).mapNotNull { it.text }.joinToString(" ")
        assertFalse(words, Regex("(?i)page|%|location").containsMatchIn(words))
        shot("f11")

        // Reading on, the time falls.
        repeat(3) { Device.readOn(ui.displayHeight / 2) }
        settled(view)
        showChrome()
        val after = minutesLeft()
        assertTrue("$first min, then $after min", after < first)
    }

    @Test
    fun f12_textIsEdgeToEdgeAndBarsFollowTheScroll() {
        resetReader()
        val view = open(Books.FRANKENSTEIN, Books.FRANKENSTEIN_TITLE, Position(8, 2))
        showChrome()
        // The page is the whole screen, under the status bar and the gesture handle.
        val window = Device.activity().windowManager.currentWindowMetrics.bounds
        val (left, top) = IntArray(2).also { onMain { view.getLocationOnScreen(it) } }
        assertEquals(window, Rect(left, top, left + onMain { view.width }, top + onMain { view.height }))

        // Reading on hides the bar and the status bar; the text runs from the top edge to the bottom one.
        flingForward()
        settled(view)
        assertChrome(shown = false)
        val insets = onMain { view.rootWindowInsets }
        assertTrue("The navigation bar hid", insets.isVisible(WindowInsets.Type.navigationBars()))
        val statusBar = insets.getInsetsIgnoringVisibility(WindowInsets.Type.statusBars()).top
        val gestureBar = insets.getInsetsIgnoringVisibility(WindowInsets.Type.navigationBars()).bottom
        val line = (Device.px(onMain { view.textSizeSp }) * 1.5f).toInt()
        val bottomBand = window.height() - max(gestureBar, 2 * line)
        // If the fling stopped with a paragraph or chapter break at either edge, nudge forward onto prose.
        repeat(8) {
            if (Device.lineAcross(view, 0, statusBar) && Device.lineAcross(view, bottomBand, window.height())) return@repeat
            Device.readOn(statusBar * 2)
            settled(view)
        }
        assertTrue("No text under the status bar", textBetween(view, 0, statusBar))
        assertTrue("No text drawn at the top edge", inkShare(Rect(0, 0, window.width(), statusBar)) > 0.01f)
        // Two lines' height up from the bottom edge, across the gesture handle, holds ink.
        assertTrue("No text at the bottom edge", inkShare(Rect(0, bottomBand, window.width(), window.height())) > 0.01f)
        shot("f12")

        // Looking back up brings them back.
        Device.scrollBack(ui.displayHeight / 4)
        assertChrome(shown = true)
        shot("f12-shown")
    }

    @Test
    fun f13_theLibraryIsOneBackGestureAway() {
        fresh()
        openFromAnotherApp(Books.FRANKENSTEIN)
        settled(reader(Books.FRANKENSTEIN_TITLE))
        hideChrome()
        // One real back swipe from the edge of the screen.
        edgeSwipe(ui.displayWidth * 2 / 3f, lift = true)
        library()
        assertTrue("One swipe didn't leave the book", ui.wait(Until.gone(By.res(PACKAGE, "reader")), 5_000))
        val current = checkNotNull(ui.wait(Until.findObject(By.res(TAG_CONTINUE)), 5_000)) { "Nothing to continue" }
        assertTrue(hasText(current, Books.FRANKENSTEIN_TITLE))

        // Adding a book with the system's picker puts it on the shelf with its cover.
        ui.findObject(By.res(TAG_ADD)).click()
        Picker.pickFromDownloads(Books.WASTELAND)
        assertTrue(ui.wait(Until.gone(By.res(TAG_ADDING)), 60_000))
        val poem = tile(Books.WASTELAND_TITLE)
        val coverColors = waitFor {
            colorsIn(poem.visibleBounds.let { Rect(it.left, it.top, it.right, it.top + it.width() * 3 / 2) }).takeIf { it > 20 }
        }
        assertTrue("The cover isn't a picture", coverColors > 20)
        shot("f13")

        // A long press offers to remove it, and it goes.
        poem.longClick()
        assertNotNull(ui.wait(Until.findObject(By.res(TAG_SHEET)), 5_000))
        ui.findObject(By.res(TAG_REMOVE)).click()
        assertTrue(ui.wait(Until.gone(By.res(TAG_SHEET)), 5_000))
        waitFor { app.library.shelf().takeIf { books -> books.none { it.title == Books.WASTELAND_TITLE } } }
        assertTrue("The tile stayed", waitFor { ui.findObjects(By.res(TAG_BOOK)).none { hasText(it, Books.WASTELAND_TITLE) }.takeIf { it } })
        shot("f13-removed")
    }

    @Test
    fun f14_searchInsideTheBook() {
        resetReader()
        openFromAnotherApp(Books.FRANKENSTEIN)
        val view = reader(Books.FRANKENSTEIN_TITLE)
        // In the first letter, past the contents.
        Noting.showWithChrome(view, ReadingStream(view.book!!).position(120))
        val before = settled(view)
        ui.findObject(By.res(TAG_BAR)).findObject(By.desc("Search")).click()
        val field = checkNotNull(ui.wait(Until.findObject(By.res(TAG_FIELD)), 5_000)) { "The search sheet didn't open" }
        Device.keyboardUp()
        field.text = "Clerval"
        // Every place the name appears, counted the reader's way: by reading the book's text.
        val stream = ReadingStream(view.book!!)
        val expected = (0 until stream.size).sumOf { Regex("Clerval").findAll(stream.block(it).plainText()).count() }
        val count = waitFor(15_000) { ui.findObject(By.res(TAG_COUNT))?.text?.takeIf { it.startsWith("$expected ") } }
        assertEquals("$expected matches", count)
        shot("f14")

        // A tap on a result goes there and marks it; back returns.
        Device.onScreen(By.res(TAG_RESULT)).first().click()
        // The mark on the match lasts a moment, so it is read as the tap lands, before the sheet's slide away, which a slow device stretches.
        val landed = checkNotNull(waitFor { onMain { view.landedMatch } })
        assertTrue("The sheet stayed up", ui.wait(Until.gone(By.res(SEARCH_SHEET)), 5_000))
        val found = stream.block(landed.start.index).plainText().substring(landed.start.offset, landed.end.offset)
        assertEquals("Clerval", found)
        val top = checkNotNull(onMain { view.lineTopOf(stream.position(landed.start.index, landed.start.offset)) })
        assertTrue("The match isn't on screen: its line is at $top", top in Device.readingTop(view) until ui.displayHeight / 2)
        shot("f14-landed")
        // The search sheet's keyboard finishes hiding first, so back reaches the reader, not the keyboard.
        Device.keyboardGone()
        ui.pressBack()
        assertEquals(before, settled(view))
    }

    @Test
    fun f15_highlightsPersistAndCanBeRevisited() {
        assumeTrue("Runs around a kill: scripts/e2e.sh runs its halves", phase != null)
        val highlight = Typography.Colors.of(Device.instrumentation.targetContext).highlight
        if (phase == LEAVE) {
            fresh()
            openFromAnotherApp(Books.FRANKENSTEIN)
            val view = reader(Books.FRANKENSTEIN_TITLE)
            val saw = Selecting.find(view.book!!, "saw")
            Selecting.longPress(view, saw)
            val bar = Selecting.dragToSentenceEnd(view, saw)
            val text = checkNotNull(selectedText(view))
            bar.findObject(By.res("action-highlight")).click()
            Selecting.barGone()
            assertTrue("Not highlighted on screen", Selecting.share(view, saw.at(saw.start), highlight) > 0.8f)
            Device.writeShared(F15_PLACE, "${saw.chapter} ${saw.block} ${saw.start} $text")
            shot("f15-made")
            ui.pressHome()
            ui.waitForIdle()
            SystemClock.sleep(1_000)
            return
        }
        val shared = checkNotNull(Device.readShared(F15_PLACE)) { "The leave half didn't run" }.trim().split(' ', limit = 4)
        val start = Position(shared[0].toInt(), shared[1].toInt(), shared[2].toInt())
        val text = shared[3]
        openFromAnotherApp(Books.FRANKENSTEIN)
        val view = reader(Books.FRANKENSTEIN_TITLE)
        // Elsewhere in the book, the highlights button lists it under its chapter.
        onMain {
            while (view.goBack()) Unit
            view.restore(Locators.locate(view.book!!, Position(start.chapter + 2, 0)))
        }
        settled(view)
        showChrome()
        ui.findObject(By.res(TAG_BAR)).findObject(By.desc("Highlights")).click()
        val item = checkNotNull(ui.wait(Until.findObject(By.textContains(text.take(24))), 5_000)) { "The highlight isn't listed" }
        val chapterTitle = view.book!!.chapters[start.chapter].title!!
        assertTrue("No chapter title", item.text.contains(chapterTitle) || ui.findObject(By.text(chapterTitle)) != null)
        SystemClock.sleep(500)
        shot("f15")

        // A tap goes back to it, at the reader's line, still highlighted.
        item.click()
        ui.wait(Until.gone(By.res("highlights-sheet")), 5_000)
        settled(view)
        assertEquals(Device.readingTop(view), onMain { view.lineTopOf(start) })
        assertTrue("Not highlighted after coming back", Selecting.share(view, start, highlight) > 0.8f)
        shot("f15-revisited")
    }

    @Test
    fun f16_joyAtTheEdges() {
        fresh()
        // The first start: the quokka with a book, one kind sentence, and the way to add one.
        launch()
        library()
        val empty = checkNotNull(ui.wait(Until.findObject(By.res(TAG_EMPTY)), 5_000)) { "No empty state" }
        assertNotNull(empty.findObject(By.textContains("it’ll wait for you here")))
        assertNotNull(ui.findObject(By.res(TAG_ADD)))
        val art = empty.visibleBounds.let { Rect(it.centerX() - it.width() / 4, it.top, it.centerX() + it.width() / 4, it.centerY()) }
        assertTrue("No quokka", colorsIn(art) > 8)
        shot("f16-empty")

        // Finishing a book: the quokka celebrates at the end of the scroll, and the bar says so.
        openFromAnotherApp(Books.WASTELAND)
        val view = reader(Books.WASTELAND_TITLE)
        val stream = ReadingStream(view.book!!)
        onMain { view.restore(Locators.locate(view.book!!, stream.position(stream.size - 1))) }
        settled(view)
        flingForward()
        waitFor { onMain { view.endShown }.takeIf { it } }
        settled(view)
        val button = checkNotNull(onMain { view.finishButton() }) { "The card's button isn't on screen" }
        assertTrue("No quokka on the card", colorsIn(Rect(0, max(0, button.top - ui.displayHeight / 3), ui.displayWidth, button.top)) > 8)
        if (!ui.hasObject(By.res(TAG_BAR))) Device.tap(ui.displayWidth / 2, ui.displayHeight / 4)
        assertEquals("Book finished", ui.wait(Until.findObject(By.res(TAG_TIME_LEFT)), 5_000).text)
        shot("f16")

        // The card leads back to the library, where the book is finished; nothing nags.
        val again = checkNotNull(onMain { view.finishButton() })
        Device.tap(again.centerX(), again.centerY())
        library()
        assertTrue("The tile doesn't say Finished", hasText(tile(Books.WASTELAND_TITLE), "Finished"))
        assertFalse(ui.hasObject(By.res(TAG_CONTINUE)))
    }

    @Test
    fun f17_booksQuokkaCantReadAreExplainedKindly() {
        fresh()
        launch()
        library()
        for ((file, says, name) in listOf(
            Triple(Books.DAMAGED, "seems to be damaged", "f17-damaged"),
            Triple(Books.FIXED_LAYOUT, "made of fixed pages", "f17"),
            Triple(Books.LOCKED, "locked with DRM", "f17-drm"),
        )) {
            openFromAnotherApp(file)
            assertNotNull("No explanation for $file", ui.wait(Until.findObject(By.textContains(says)), 60_000))
            assertNotNull(ui.findObject(By.text("Quokka can’t open this")))
            // Under the name the reader knows the file by.
            assertNotNull(ui.findObject(By.text(file)))
            shot(name)
            ui.pressBack()
            assertTrue(ui.wait(Until.gone(By.res(TAG_CANT_OPEN)), 5_000))
        }
        // Nothing joined the library, and the app is still there.
        assertTrue(app.library.shelf().isEmpty())
        library()
    }

    @Test
    fun f18_talkBackReadsTheBookText() {
        resetReader()
        val view = open(Books.FRANKENSTEIN, Books.FRANKENSTEIN_TITLE, Position(8, 2))
        hideChrome()
        val here = settled(view).position
        val stream = ReadingStream(view.book!!)
        // What's on screen from the reader's line: this paragraph and the next one.
        val index = stream.indexAtOrAfter(here.copy(offset = 0))
        val shown = (index..index + 1).map { stream.block(it).plainText() }.filter { it.isNotBlank() }
        val read = spokenTexts()
        Device.writeShared("acceptance-f18-nodes.txt", read.joinToString("\n"))
        shot("f18")
        for (paragraph in shown) {
            val words = paragraph.take(60)
            assertTrue("TalkBack doesn't hear \"$words\"", read.any { it.contains(words) })
        }
    }

    @Test
    fun f19_predictiveBackShowsTheLibraryAsTheGestureGoes() {
        resetReader()
        val view = open(Books.FRANKENSTEIN, Books.FRANKENSTEIN_TITLE, Position(8, 2))
        // Reading on puts the chrome away, as it does for a reader whose phone has no back key.
        Device.readOn(ui.displayHeight / 3)
        assertChrome(shown = false)
        val place = settled(view)

        assertFalse("The library shows while reading", hasNode(TAG_SHELF))

        // A thumb from the edge, held part way: the book draws back and the library shows around it.
        // What the book still covers isn't on screen, so only the library's edges are.
        edgeSwipe(ui.displayWidth / 2f, lift = false) {
            assertTrue("The library isn't around the book", waitFor { hasNode(TAG_SHELF).takeIf { it } })
            SystemClock.sleep(300)
            shot("f19")
        }
        // Taken back to the edge and let go, the book returns, at the same place.
        assertTrue("The library stayed", waitFor { (!hasNode(TAG_SHELF)).takeIf { it } })
        assertEquals(place, settled(view))

        // Carried through, it lands in the library.
        edgeSwipe(ui.displayWidth * 2 / 3f, lift = true)
        library()
        assertTrue(ui.wait(Until.gone(By.res(PACKAGE, "reader")), 5_000))
        shot("f19-library")
    }

    @Test
    fun f20_materialYouColorsOnTheChrome() {
        resetReader()
        openFromAnotherApp(Books.FRANKENSTEIN)
        settled(reader(Books.FRANKENSTEIN_TITLE))
        hideChrome()
        ui.pressBack()
        library()
        val wallpaper = addButtonColor()
        assertClose(systemColor(android.R.color.system_primary_container_light), wallpaper)
        shot("f20")
        try {
            // The phone's colors change to red: the app's follow.
            // No shell parses this command: the value goes as it is, so it has no spaces and no quotes around it.
            Device.shell("settings put secure $PALETTE $RED_PALETTE")
            val red = waitFor(15_000) { addButtonColor().takeIf { hueDistance(hue(it), hue(wallpaper)) > 60 } }
            assertClose(systemColor(android.R.color.system_primary_container_light), red)
            assertTrue("%06x isn't red".format(red and 0xFFFFFF), hueDistance(hue(red), 4f) < 30)
            shot("f20-red")
        } finally {
            Device.shell("settings delete secure $PALETTE")
        }
        waitFor(15_000) { addButtonColor().takeIf { hueDistance(hue(it), hue(wallpaper)) < 10 } }
    }

    // Helpers

    /** Starts from nothing, as a new reader: no books, the style a reader starts with, the phone light. */
    private fun fresh() {
        Device.emptyLibrary()
        resetStyle()
    }

    /** Resets reader state (active screen, highlights, style, night mode) while keeping already-converted books cached on disk. */
    private fun resetReader() {
        Device.closeReader()
        for (id in app.library.ids()) app.highlights.removeBook(id)
        resetStyle()
    }

    private fun resetStyle() {
        onMain {
            app.style.choose(Face.DEFAULT)
            app.style.choose(Theme.AUTO)
        }
        app.style.textSizeSp = ReaderView.DEFAULT_TEXT_SIZE
        if (Device.instrumentation.targetContext.resources.configuration.isNightModeActive) {
            Device.shell("cmd uimode night no")
        }
    }

    /** Opens [file] from another app at [at], with nothing for back to undo. */
    private fun open(file: String, title: String, at: Position): ReaderView {
        openFromAnotherApp(file)
        val view = reader(title)
        onMain {
            while (view.goBack()) Unit
            view.restore(Locators.locate(view.book!!, at))
        }
        settled(view)
        return view
    }

    private fun showChrome() {
        if (!ui.wait(Until.hasObject(By.res(TAG_BAR)), 1_500)) Device.scrollBack(ui.displayHeight / 10)
        assertChrome(shown = true)
        SystemClock.sleep(150)
    }

    /** A book opens with its chrome up; back puts it away first. */
    private fun hideChrome() {
        if (ui.wait(Until.hasObject(By.res(TAG_BAR)), 1_500)) ui.pressBack()
        assertChrome(shown = false)
    }

    private fun assertChrome(shown: Boolean) {
        val bar = if (shown) ui.wait(Until.hasObject(By.res(TAG_BAR)), 5_000) else ui.wait(Until.gone(By.res(TAG_BAR)), 5_000)
        assertTrue("The chrome should be ${if (shown) "shown" else "hidden"}", bar)
        // The status bar goes with it.
        assertEquals(shown, waitFor { Device.statusBarVisible().takeIf { it == shown } })
    }

    private fun shot(name: String) = Device.screenshot("acceptance-$name")

    /**
     * Whether the reader sees text: the book's words where the text is laid out, and ink on the
     * page between the reader's line and the bottom of the screen.
     */
    private fun assertTextShown(view: ReaderView) {
        val top = Device.readingTop(view)
        assertTrue("No text laid out", textBetween(view, top, ui.displayHeight * 3 / 4))
        val ink = inkShare(Rect(0, top, ui.displayWidth, ui.displayHeight * 3 / 4))
        assertTrue("Only ${(100 * ink).toInt()}% of the page is ink", ink > 0.02f)
    }

    /** The share of [area] that is ink: far from the page's color, which shows in the left margin. */
    private fun inkShare(area: Rect): Float {
        val pixels = Device.pixels()
        var ink = 0
        var all = 0
        for (y in area.top until min(area.bottom, pixels.height) step 3) {
            val page = pixels.getPixel(4, y)
            for (x in area.width() / 10 until area.width() * 9 / 10 step 3) {
                all++
                if (distance(pixels.getPixel(area.left + x, y), page) > 150) ink++
            }
        }
        pixels.recycle()
        return ink / all.toFloat()
    }

    /** Whether some of the book's words are laid out between [from] and [to] on screen. */
    private fun textBetween(view: ReaderView, from: Int, to: Int): Boolean = onMain {
        val book = view.book!!
        (from until to step 4).any { y ->
            val position = view.positionAt(view.width / 2f, y.toFloat()) ?: return@any false
            Locators.locate(book, position).let { it.before + it.after }.isNotBlank()
        }
    }

    private fun chaptersOnScreen(view: ReaderView): Set<Int> {
        val top = Device.readingTop(view)
        return onMain { (top until view.height step 8).mapNotNull { view.positionAt(view.width / 2f, it.toFloat())?.chapter }.toSet() }
    }

    /** A cheap fingerprint of how the page looks inside [area]. */
    private fun pageLook(area: Rect): Int {
        val pixels = Device.pixels()
        var hash = 1
        for (y in area.top until area.bottom step 3) {
            for (x in area.left until area.right step 3) hash = 31 * hash + if (distance(pixels.getPixel(x, y), pixels.getPixel(4, y)) > 150) 1 else 0
        }
        pixels.recycle()
        return hash
    }

    private fun pageIsDark(view: ReaderView): Boolean {
        val pixels = Device.pixels()
        val pixel = pixels.getPixel(4, Device.readingTop(view) + ui.displayHeight / 4)
        pixels.recycle()
        return luminance(pixel) < 0.3f
    }

    private fun minutesLeft(): Int {
        val text = ui.wait(Until.findObject(By.res(TAG_TIME_LEFT)), 5_000).text
        val match = checkNotNull(Regex("""(\d+) min left in chapter""").matchEntire(text)) { "Time left reads \"$text\"" }
        return match.groupValues[1].toInt()
    }

    /** Words from [from] to the end of its section of the contents, counted from the book's text. */
    private fun wordsLeftInSection(view: ReaderView, from: Position): Int {
        val stream = ReadingStream(view.book!!)
        val contents = Contents(stream)
        val first = stream.indexAtOrAfter(from)
        val end = contents.sections[contents.sectionAt(first)].end
        val word = Regex("""[\p{L}\p{N}]+(['’][\p{L}]+)*""")
        return (first until end).sumOf { index ->
            val text = stream.block(index).plainText()
            word.findAll(if (index == first) text.substring(min(from.offset, text.length)) else text).count()
        }
    }

    private fun sectionTitle(view: ReaderView, position: Position): String {
        val stream = ReadingStream(view.book!!)
        val contents = Contents(stream)
        return contents.sections[contents.sectionAt(stream.indexAtOrAfter(position))].title
    }

    /**
     * A thumb from the left edge of the screen toward the middle, through the system's gesture
     * navigation: to [toX], held there while [held] runs, then lifted, or first taken back to the edge
     * when not [lift].
     */
    private fun edgeSwipe(toX: Float, lift: Boolean, held: () -> Unit = {}) {
        val y = ui.displayHeight / 2f
        val down = SystemClock.uptimeMillis()
        // Once the system takes the gesture as back, the app no longer gets the touches, and the
        // system reports them as undelivered; that is the gesture working, so it isn't checked.
        fun touch(action: Int, x: Float) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0).apply { source = InputDevice.SOURCE_TOUCHSCREEN }
            Device.instrumentation.uiAutomation.injectInputEvent(event, true)
            event.recycle()
        }
        touch(MotionEvent.ACTION_DOWN, 0f)
        for (step in 1..20) {
            SystemClock.sleep(16)
            touch(MotionEvent.ACTION_MOVE, toX * step / 20)
        }
        SystemClock.sleep(200)
        // The thumb lifts even when a check fails while it is down: a finger left down refuses every later touch.
        try {
            held()
        } finally {
            if (!lift) {
                for (step in 19 downTo 0) {
                    SystemClock.sleep(16)
                    touch(MotionEvent.ACTION_MOVE, toX * step / 20)
                }
                SystemClock.sleep(100)
            }
            touch(MotionEvent.ACTION_UP, if (lift) toX else 0f)
        }
    }

    /**
     * Whether a window on screen holds a node tagged [tag] now, read afresh from the app rather than
     * from what the accessibility connection cached. While a finger is down at the edge, the active
     * window is the system's back arrow, so every window is searched.
     */
    private fun hasNode(tag: String): Boolean {
        val automation = Device.instrumentation.uiAutomation
        automation.clearCache()
        val nodes = ArrayDeque(automation.windows.mapNotNull { it.root })
        while (nodes.isNotEmpty()) {
            val node = nodes.removeFirst()
            if (node.viewIdResourceName == tag) return true
            for (i in 0 until node.childCount) node.getChild(i)?.let(nodes::addLast)
        }
        return false
    }

    /** Everything the accessibility tree says on screen, as TalkBack hears it: each node's text or description. */
    private fun spokenTexts(): List<String> {
        val automation = Device.instrumentation.uiAutomation
        automation.clearCache()
        val nodes = ArrayDeque(listOf(checkNotNull(automation.rootInActiveWindow) { "No window to read" }))
        val texts = mutableListOf<String>()
        while (nodes.isNotEmpty()) {
            val node: AccessibilityNodeInfo = nodes.removeFirst()
            if (node.isVisibleToUser) {
                node.text?.toString()?.let(texts::add)
                node.contentDescription?.toString()?.let(texts::add)
            }
            for (i in 0 until node.childCount) node.getChild(i)?.let(nodes::addLast)
        }
        return texts
    }

    /** The grid's tile for the book titled [title]. */
    private fun tile(title: String): UiObject2 = waitFor(5_000) { ui.findObjects(By.res(TAG_BOOK)).firstOrNull { hasText(it, title) } }

    private fun hasText(node: UiObject2, text: String): Boolean =
        node.text?.lines()?.any { it.startsWith(text) } == true || node.findObject(By.textStartsWith(text)) != null

    /** The color of the library's add button, beside its icon. */
    /** The Add button's fill. A palette change redraws the button, so a node gone stale is found again. */
    private fun addButtonColor(): Int {
        val deadline = SystemClock.uptimeMillis() + 5_000
        var button: Rect? = null
        while (button == null) {
            button = try {
                ui.wait(Until.findObject(By.res(TAG_ADD)), 5_000).visibleBounds
            } catch (stale: StaleObjectException) {
                if (SystemClock.uptimeMillis() > deadline) throw stale
                null
            }
        }
        val pixels = Device.pixels()
        val color = pixels.getPixel(button.left + Device.px(8f).toInt(), button.centerY())
        pixels.recycle()
        return color
    }

    private fun systemColor(id: Int): Int = Device.activity().getColor(id)

    /** How many different colors show inside [area]: a picture has many, a flat fill one or two. */
    private fun colorsIn(area: Rect): Int {
        val pixels = Device.pixels()
        val colors = mutableSetOf<Int>()
        for (y in max(0, area.top) until min(pixels.height, area.bottom) step 7) {
            for (x in max(0, area.left) until min(pixels.width, area.right) step 7) colors += pixels.getPixel(x, y) and 0xF0F0F0
        }
        pixels.recycle()
        return colors.size
    }

    private fun assertClose(expected: Int, actual: Int) =
        assertTrue("Color %06x isn't %06x".format(actual and 0xFFFFFF, expected and 0xFFFFFF), distance(expected, actual) < 24)

    private fun distance(a: Int, b: Int) = abs(Color.red(a) - Color.red(b)) + abs(Color.green(a) - Color.green(b)) + abs(Color.blue(a) - Color.blue(b))

    private fun luminance(color: Int) = (0.2126f * Color.red(color) + 0.7152f * Color.green(color) + 0.0722f * Color.blue(color)) / 255f

    private fun hue(color: Int): Float = FloatArray(3).also { Color.colorToHSV(color, it) }[0]

    private fun hueDistance(a: Float, b: Float): Float = abs(a - b).let { min(it, 360 - it) }

    private companion object {
        const val PACKAGE = "app.quokka.reader"
        const val LEAVE = "leave"
        const val F02_PLACE = "acceptance-f02-place.txt"
        const val F15_PLACE = "acceptance-f15-highlight.txt"

        /** The secure setting that holds the phone's Material You colors, and red ones for it. */
        const val PALETTE = "theme_customization_overlay_packages"
        const val RED_PALETTE = """{"android.theme.customization.system_palette":"B3261E","android.theme.customization.accent_color":"B3261E",""" +
            """"android.theme.customization.color_source":"preset","android.theme.customization.theme_style":"TONAL_SPOT"}"""
    }
}
