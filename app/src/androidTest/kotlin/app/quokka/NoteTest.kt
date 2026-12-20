package app.quokka

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import app.quokka.Device.onMain
import app.quokka.Device.openFromAnotherApp
import app.quokka.Device.reader
import app.quokka.Device.screenshot
import app.quokka.Device.settled
import app.quokka.Device.ui
import app.quokka.Selecting.actions
import app.quokka.engine.model.BlockRange
import app.quokka.engine.model.InternalTarget
import app.quokka.engine.model.Link
import app.quokka.engine.model.NoteRef
import app.quokka.engine.model.Stream
import app.quokka.engine.position.Excerpt
import app.quokka.engine.position.Position
import app.quokka.reader.notes.NotePage
import app.quokka.reader.notes.NoteSheet
import app.quokka.reader.notes.Notes
import app.quokka.reader.notes.PassageView
import app.quokka.reader.pictures.OpenPicture
import app.quokka.reader.selection.SelectionAnchor
import app.quokka.reader.selection.SelectionState
import app.quokka.style.QuokkaTheme
import app.quokka.style.readingColors
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NoteTest {
    @Test
    fun anAsideFootnoteOpensInASheetAndTheTextStaysPut() {
        openFromAnotherApp(Books.GEORGIA)
        val view = reader(Books.GEORGIA_TITLE)
        val ref = Noting.find(view.book!!) { style, label -> style is NoteRef && style.target.stream == Stream.NOTES && label == "1" }
        Noting.tap(view, ref)
        val (sheet, note) = Noting.sheet()
        val place = settled(view)
        val text = Noting.text()
        assertTrue(text, text.startsWith("1 According to the usual nomenclature, the branch flowing S.W. is called the Chattooga"))
        assertTrue("The sheet covers the reference", sheet.visibleBounds.top > onMain { view.centerOf(ref.at) }!!.y)
        screenshot("note-aside")

        // Back closes the sheet, and the reader is where they were.
        ui.pressBack()
        Noting.sheetGone()
        assertEquals(place, settled(view))
    }

    @Test
    fun aGutenbergFootnoteOpensWithoutItsLabelAndItsLinkLeadsIntoTheText() {
        openFromAnotherApp(Books.CALCULUS)
        val view = reader(Books.CALCULUS_TITLE)
        // "Now this[3] is what we set out to find": the note waits at the end of the chapter.
        val three = Noting.find(view.book!!) { style, label -> style is NoteRef && label == "[3]" }
        Noting.tap(view, three)
        var (sheet, note) = Noting.sheet()
        val text = Noting.text()
        assertTrue(text, text.startsWith("N.B.—This ratio"))
        screenshot("note-footnote")

        // A swipe down closes the sheet.
        val handle = sheet.visibleBounds
        ui.swipe(handle.centerX(), handle.top + 30, handle.centerX(), ui.displayHeight - 20, 15)
        Noting.sheetGone()

        // Note 4 says "See p. 76 about slopes of curves". Its link goes there, and back comes back.
        val four = Noting.find(view.book!!) { style, label -> style is NoteRef && label == "[4]" }
        Noting.tap(view, four)
        note = Noting.sheet().second
        val here = settled(view)
        val top = onMain { view.lineTopOf(here.position) }
        val link = Noting.text().indexOf("p. 76")
        assertTrue(link >= 0)
        val target = Noting.centerOf(note, 0, link + 2)
        Device.tap(target.x.toInt(), target.y.toInt())
        Noting.sheetGone()
        val there = settled(view)
        assertEquals(19, there.position.chapter)
        screenshot("note-link-followed")
        ui.pressBack()
        assertEquals(here, settled(view))
        assertEquals(top, onMain { view.lineTopOf(here.position) })
        assertEquals(here.position, onMain { view.markedLine })
    }

    @Test
    fun anEndnoteInANotesDocumentOpens() {
        openFromAnotherApp(Books.INTERNAL_LINKS)
        val view = reader(Books.INTERNAL_LINKS_TITLE)
        val ref = Noting.find(view.book!!) { style, label -> style is NoteRef && label == "[1]" }
        val notes = (ref.style as NoteRef).target.chapter
        assertTrue("The note isn't in another document", notes != ref.at.chapter)
        Noting.tap(view, ref)
        val note = Noting.sheet().second
        // Without its own "[1]", which only leads back.
        assertEquals("Readium 0.19 update adds MathML support", Noting.text())
        screenshot("note-endnote")
        ui.pressBack()
        Noting.sheetGone()
    }

    @Test
    fun aLinkOutsideTheReadingOrderOpensThereAndBackStepsBackThroughTheSheet() {
        openFromAnotherApp(Books.SPEC)
        val view = reader(Books.SPEC_TITLE)
        val book = view.book!!
        // The specification's terms are defined in a document outside its reading order.
        val term = Noting.find(view.book!!, from = 40) { style, label ->
            val target = ((style as? Link)?.target as? InternalTarget)?.range
            target != null && !book.chapters[target.chapter].linear && label == "EPUB Publication"
        }
        Noting.tap(view, term)
        val (sheet, glossary) = Noting.sheet()
        val focus = glossary.excerpt.focus
        assertEquals("EPUB Publication (or Publication)", glossary.excerpt.block(focus).plainText())
        assertNearTop(sheet.visibleBounds.top, Noting.centerOf(glossary, focus, 0).y)
        screenshot("note-glossary")

        // A term in its definition opens over it, at that term.
        val definition = glossary.excerpt.block(focus + 1).plainText()
        val container = Noting.centerOf(glossary, focus + 1, definition.indexOf("EPUB Container") + 3)
        Device.tap(container.x.toInt(), container.y.toInt())
        val next = waitForAnotherNote(glossary)
        assertEquals("EPUB Container (or Container)", next.excerpt.block(next.excerpt.focus).plainText())
        assertNearTop(Noting.sheet().first.visibleBounds.top, Noting.centerOf(next, next.excerpt.focus, 0).y)
        screenshot("note-glossary-next")

        // Back returns to the first term, scrolled as it was, and then closes the sheet.
        ui.pressBack()
        val back = waitForAnotherNote(next)
        assertEquals(focus, back.excerpt.focus)
        assertNearTop(Noting.sheet().first.visibleBounds.top, Noting.centerOf(back, focus, 0).y)
        ui.pressBack()
        Noting.sheetGone()
    }

    @Test
    fun textInANoteIsSelectableAndBackClearsItBeforeClosingTheNote() {
        openFromAnotherApp(Books.GEORGIA)
        val view = reader(Books.GEORGIA_TITLE)
        val ref = Noting.find(view.book!!) { style, label -> style is NoteRef && style.target.stream == Stream.NOTES && label == "1" }
        Noting.tap(view, ref)
        val note = Noting.sheet().second
        val word = Noting.text().indexOf("nomenclature")
        val middle = Noting.centerOf(note, 0, word + 5)
        Device.longPress(middle.x, middle.y) { note.selected != null }

        // The word's meaning comes first, as in the text, with the actions by the word. A note isn't
        // highlighted: highlights belong to the text.
        val sheet = Selecting.sheet()
        assertEquals("nomenclature", sheet.findObject(By.res("headword")).text)
        val bar = Selecting.bar()
        assertEquals(listOf("copy", "share", "translate"), actions(bar))
        assertTrue("The bar is under the sheet", bar.visibleBounds.bottom <= sheet.visibleBounds.top)
        screenshot("note-select")

        ui.pressBack()
        Selecting.sheetGone()
        Selecting.barGone()
        assertNull(onMain { note.selected })
        Noting.sheet()
        ui.pressBack()
        Noting.sheetGone()
        assertFalse(onMain { note.isAttachedToWindow && note.selected != null })
    }

    @Test
    fun aNoteTapLeavesTheChromeAndBackClosesTheNoteBeforeTheChrome() {
        openFromAnotherApp(Books.GEORGIA)
        val view = reader(Books.GEORGIA_TITLE)
        val ref = Noting.find(view.book!!) { style, label -> style is NoteRef && style.target.stream == Stream.NOTES && label == "1" }
        Noting.showWithChrome(view, ref.at)
        val center = checkNotNull(onMain { view.centerOf(ref.at) })
        Device.tap(center.x.toInt(), center.y.toInt())
        Noting.sheet()
        assertTrue("The note tap toggled the chrome", Device.statusBarVisible())
        screenshot("note-over-chrome")

        // Back closes the note first; the next back hides the chrome.
        ui.pressBack()
        Noting.sheetGone()
        assertTrue("Back hid the chrome before the note", Device.statusBarVisible())
        ui.pressBack()
        Device.waitFor(what = "the status bar to hide") { Unit.takeUnless { Device.statusBarVisible() } }
    }

    @Test
    fun aTapOnTheTextClosesANoteAndLeavesTheChrome() {
        openFromAnotherApp(Books.GEORGIA)
        val view = reader(Books.GEORGIA_TITLE)
        val ref = Noting.find(view.book!!) { style, label -> style is NoteRef && style.target.stream == Stream.NOTES && label == "1" }
        Noting.showWithChrome(view, ref.at)
        val center = checkNotNull(onMain { view.centerOf(ref.at) })
        Device.tap(center.x.toInt(), center.y.toInt())
        Noting.sheet()
        // Plain text, a line below the reference.
        Device.tap(ui.displayWidth / 2, center.y.toInt() + Device.px(18f * 1.5f * 3).toInt())
        Noting.sheetGone()
        assertTrue("The tap that closed the note toggled the chrome", Device.statusBarVisible())
    }

    @Test
    fun aShortNonScrollableNoteWithFocusFinishesPlacing() {
        val app = QuokkaApp.of(Device.instrumentation.targetContext)
        val id = runBlocking(app.disk) {
            app.books.add(Books.epub("Short Note", withCover = false, body = "<p>First line.</p><p>Second line.</p>").inputStream())
        }
        val book = app.books.open(id)
        try {
            val excerpt = checkNotNull(Excerpt.document(book.book, BlockRange(0, 1, 2, Stream.MAIN)))
            assertEquals(2, excerpt.size)
            assertEquals(1, excerpt.focus)
            val notes = Notes()
            var noteView: PassageView? = null
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var page: NotePage
                scenario.onActivity { activity ->
                    val fonts = app.fonts.of(app.style.face.value)
                    activity.setContent {
                        QuokkaTheme {
                            NoteSheet(
                                notes = notes,
                                book = book,
                                textSizeSp = app.style.textSizeSp,
                                colors = readingColors(),
                                fonts = fonts,
                                selecting = false,
                                listener = object : PassageView.Listener {
                                    override fun onExcerpt(excerpt: Excerpt) = Unit
                                    override fun onJump(position: Position) = Unit
                                    override fun onExternalLink(url: String) = Unit
                                    override fun onPicture(open: OpenPicture) = Unit
                                    override fun onSelection(state: SelectionState) = Unit
                                    override fun onSelectionAnchor(anchor: SelectionAnchor?) = Unit
                                },
                                onView = { noteView = it },
                                onViewReleased = { if (noteView === it) noteView = null },
                                body = { Box(Modifier.fillMaxSize()) },
                            )
                        }
                    }
                    notes.open(excerpt)
                    page = notes.pages.single()
                    assertEquals(1, page.focus)
                    assertFalse("A note with focus > 0 starts unplaced", page.placed)
                }
                Noting.sheet()
                Device.waitFor(5_000, "the non-scrollable note page to finish placing") {
                    Unit.takeIf { onMain { page.placed } }
                }
                assertEquals(0, onMain { page.scroll.maxValue })
                assertEquals(2, checkNotNull(onMain { noteView }).excerpt.size)
            }
        } finally {
            book.close()
            runBlocking(app.disk) { app.books.remove(id) }
        }
    }

    /** Waits for the sheet to show a page other than [page]'s. */
    private fun waitForAnotherNote(page: PassageView): PassageView =
        Device.waitFor(5_000, "the sheet to show another note") {
            val (_, note) = Noting.sheet()
            note.takeIf { it !== page && onMain { !page.isAttachedToWindow } }
        }

    /** A block's first line, whose middle is at [line], is the sheet's first, just below its [top]. */
    private fun assertNearTop(top: Int, line: Float) {
        assertTrue("First line at $line, sheet at $top", line >= top && line - top < Device.px(18f) * 2)
    }
}
