package app.quokka

import android.graphics.Rect
import android.os.Bundle
import android.text.Spanned
import android.text.style.ClickableSpan
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import app.quokka.Device.onMain
import app.quokka.Device.openFromAnotherApp
import app.quokka.Device.reader
import app.quokka.Device.readingTop
import app.quokka.Device.screenshot
import app.quokka.Device.settled
import app.quokka.Device.ui
import app.quokka.Device.waitFor
import app.quokka.engine.model.Heading
import app.quokka.engine.model.Image
import app.quokka.engine.model.Paragraph
import app.quokka.engine.model.Table
import app.quokka.engine.position.ReadingStream
import app.quokka.reader.ReaderView
import app.quokka.reader.chrome.TAG_BAR
import app.quokka.reader.selection.text
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The page as TalkBack reads it: the reading surface's accessibility nodes, read and acted on
 * the way an accessibility service does, through UI Automator's connection.
 */
@RunWith(AndroidJUnit4::class)
class AccessTest {
    private val automation get() = Device.instrumentation.uiAutomation

    @Test
    fun thePageReadsAsItsHeadingAndParagraphs() {
        openFromAnotherApp(Books.FRANKENSTEIN)
        val view = reader(Books.FRANKENSTEIN_TITLE)
        val stream = ReadingStream(view.book!!)
        val heading = (0 until stream.size).first { (stream.block(it) as? Heading)?.text?.text == "Chapter 2" }
        show(view, stream, heading)

        val page = readerNode()
        Device.writeShared("access-tree.txt", dump(page))
        screenshot("access-page")
        assertEquals("android.widget.ScrollView", page.className)
        assertTrue(page.isScrollable)
        assertTrue(page.has(AccessibilityAction.ACTION_SCROLL_FORWARD))
        assertTrue(page.has(AccessibilityAction.ACTION_SCROLL_BACKWARD))

        // The heading, at the reading line, then the paragraphs under it, each with its whole text, as the screen shows them.
        val nodes = children(page)
        assertTrue("Only ${nodes.size} nodes", nodes.size >= 2)
        assertTrue(nodes[0].isHeading)
        assertEquals("Chapter 2", nodes[0].text.toString())
        assertEquals(readingTop(view), bounds(nodes[0]).top)
        nodes.drop(1).forEachIndexed { i, node ->
            assertEquals("android.widget.TextView", node.className)
            assertFalse(node.isHeading)
            assertEquals(stream.block(heading + 1 + i).plainText(), node.text.toString())
            assertTrue(node.isVisibleToUser)
        }
        // Reading moves through the text by words and selects with a long-press, which opens the sheet.
        val first = nodes[1]
        assertTrue(first.movementGranularities and AccessibilityNodeInfo.MOVEMENT_GRANULARITY_WORD != 0)
        val word = stream.block(heading + 1).plainText().substringBefore(' ')
        val traversed = automation.executeAndWaitForEvent(
            { first.performAction(AccessibilityNodeInfo.ACTION_NEXT_AT_MOVEMENT_GRANULARITY, granularity(AccessibilityNodeInfo.MOVEMENT_GRANULARITY_WORD)) },
            { it.eventType == AccessibilityEvent.TYPE_VIEW_TEXT_TRAVERSED_AT_MOVEMENT_GRANULARITY },
            5_000,
        )
        assertEquals(word, first.text.substring(traversed.fromIndex, traversed.toIndex))
        assertTrue(first.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK))
        assertNotNull(ui.wait(Until.findObject(By.res("selection-sheet")), 10_000))
        assertEquals(word, onMain { view.selected }?.let { stream.text(it) })
        screenshot("access-selected")
        onMain { view.clearSelection() }
    }

    @Test
    fun scrollingForwardTurnsToWhatFollows() {
        openFromAnotherApp(Books.FRANKENSTEIN)
        val view = reader(Books.FRANKENSTEIN_TITLE)
        val stream = ReadingStream(view.book!!)
        show(view, stream, (0 until stream.size).first { (stream.block(it) as? Heading)?.text?.text == "Chapter 3" })
        val before = settled(view)
        assertTrue(readerNode().performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD))
        val after = settled(view)
        // A screen on, less a little that stays in sight.
        val moved = onMain { view.lineTopOf(before.position)!! }
        assertTrue("Moved to $moved", moved < 0 && moved > -view.height)
        assertTrue(after.position.block > before.position.block)
        assertTrue(readerNode().performAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD))
        assertTrue(settled(view).position.block <= before.position.block)
    }

    @Test
    fun picturesAndTablesSayWhatTheyAre() {
        openFromAnotherApp(Books.GEORGIA)
        val view = reader(Books.GEORGIA_TITLE)
        val stream = ReadingStream(view.book!!)

        val map = (0 until stream.size).first { stream.block(it) is Image }
        show(view, stream, map)
        val picture = waitFor { children(readerNode()).firstOrNull { it.className == "android.widget.ImageView" } }
        assertEquals((stream.block(map) as Image).alt, picture.contentDescription.toString())
        assertTrue(picture.isClickable)
        Device.writeShared("access-tree-picture.txt", dump(readerNode()))
        assertTrue(picture.performAction(AccessibilityNodeInfo.ACTION_CLICK))
        assertNotNull(ui.wait(Until.findObject(By.res("picture-viewer")), 5_000))
        ui.pressBack()
        assertTrue(ui.wait(Until.gone(By.res("picture-viewer")), 5_000))

        val index = (0 until stream.size).first { stream.block(it) is Table }
        val table = stream.block(index) as Table
        show(view, stream, index)
        val grid = waitFor { children(readerNode()).firstOrNull { it.className == "android.widget.GridView" } }
        Device.writeShared("access-tree-table.txt", dump(readerNode()))
        screenshot("access-table")
        assertEquals(table.rows.size, grid.collectionInfo.rowCount)
        val cells = children(grid)
        assertEquals(table.rows.sumOf { it.cells.size }, cells.size)
        // Each cell is where it is drawn, inside its table, so TalkBack's outline lands on it.
        val outline = bounds(grid)
        for (cell in cells.take(6)) {
            val at = bounds(cell)
            assertTrue("Cell $at outside its table $outline", at.left >= outline.left && at.right <= outline.right && at.top >= outline.top)
        }
        val firstCell = cells.first()
        assertEquals(0, firstCell.collectionItemInfo.rowIndex)
        assertEquals(0, firstCell.collectionItemInfo.columnIndex)
        assertEquals(table.rows[0].cells[0].text.text, firstCell.text.toString())
    }

    @Test
    fun aLinkInTheTextOpensItsNote() {
        openFromAnotherApp(Books.GEORGIA)
        val view = reader(Books.GEORGIA_TITLE)
        val stream = ReadingStream(view.book!!)
        val cited = (0 until stream.size).first { (stream.block(it) as? Paragraph)?.text?.text?.startsWith("The population of Georgia in 1880") == true }
        show(view, stream, cited)
        val paragraph = waitFor { children(readerNode()).firstOrNull { it.text?.startsWith("The population of Georgia in 1880") == true } }
        val text = paragraph.text as Spanned
        val links = text.getSpans(0, text.length, ClickableSpan::class.java).sortedBy { text.getSpanStart(it) }
        assertEquals(listOf("4", "5"), links.map { text.substring(text.getSpanStart(it), text.getSpanEnd(it)) })
        // What TalkBack's menu of links does with the one chosen; the span the service got ignores the view.
        links.first().onClick(View(Device.instrumentation.context))
        assertNotNull(ui.wait(Until.findObject(By.res("note-sheet")), 5_000))
        screenshot("access-note")
        ui.pressBack()
        assertTrue(ui.wait(Until.gone(By.res("note-sheet")), 5_000))
    }

    @Test
    fun theFinishCardsButtonGoesBackToTheLibrary() {
        openFromAnotherApp(Books.WASTELAND)
        val view = reader(Books.WASTELAND_TITLE)
        val stream = ReadingStream(view.book!!)
        show(view, stream, stream.size - 1)
        val button = waitFor { children(readerNode()).firstOrNull { it.className == "android.widget.Button" } }
        assertEquals(Device.instrumentation.targetContext.getString(R.string.back_to_library), button.text.toString())
        Device.writeShared("access-tree-finish.txt", dump(readerNode()))
        assertTrue(button.performAction(AccessibilityNodeInfo.ACTION_CLICK))
        Device.library()
    }

    @Test
    fun theScrubberNamesTheSectionAndItsPart() {
        openFromAnotherApp(Books.WAR_AND_PEACE)
        val view = reader(Books.WAR_AND_PEACE_TITLE)
        val stream = ReadingStream(view.book!!)
        val chapter = (0 until stream.size).first { (stream.block(it) as? Heading)?.text?.text == "CHAPTER III" }
        show(view, stream, chapter)
        if (!ui.hasObject(By.res(TAG_BAR))) Device.tap(ui.displayWidth / 2, ui.displayHeight / 2)
        val scrubber = waitFor {
            automation.clearCache()
            find(automation.rootInActiveWindow, "scrubber")
        }
        val before = scrubber.stateDescription.toString()
        assertEquals("BOOK ONE: 1805 · CHAPTER III", before)
        // Moving the handle as TalkBack does names where it went.
        assertTrue(scrubber.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD))
        settled(view)
        val moved = waitFor {
            automation.clearCache()
            find(automation.rootInActiveWindow, "scrubber")?.stateDescription?.toString()?.takeIf { it != before }
        }
        assertTrue(moved, Regex("""BOOK \w+: \d{4}.* · CHAPTER [IVXL]+""").matches(moved))
    }

    /** Puts stream block [index] at the reading line and waits for the nodes to follow. */
    private fun show(view: ReaderView, stream: ReadingStream, index: Int) {
        Device.restoreAt(view, stream.position(index))
        settled(view)
        // The text can be at rest while the reader is still rising from the library.
        // Accessibility bounds are screen coordinates and include that translation.
        waitFor(what = "the reader to finish entering") {
            onMain { IntArray(2).also(view::getLocationOnScreen).takeIf { it[0] == 0 && it[1] == 0 } }
        }
        automation.clearCache()
    }

    private fun readerNode(): AccessibilityNodeInfo = waitFor { find(automation.rootInActiveWindow, "reader") }

    private fun find(root: AccessibilityNodeInfo?, id: String): AccessibilityNodeInfo? =
        root?.findAccessibilityNodeInfosByViewId("${PACKAGE}:id/$id")?.firstOrNull()
            ?: root?.let { tagged(it, id) }

    /** A Compose node whose test tag is [tag]; Compose reports tags as resource names without a package. */
    private fun tagged(node: AccessibilityNodeInfo, tag: String): AccessibilityNodeInfo? {
        if (node.viewIdResourceName == tag) return node
        for (child in children(node)) tagged(child, tag)?.let { return it }
        return null
    }

    private fun children(node: AccessibilityNodeInfo) = (0 until node.childCount).mapNotNull { node.getChild(it) }

    private fun AccessibilityNodeInfo.has(action: AccessibilityAction) = actionList.any { it.id == action.id }

    private fun bounds(node: AccessibilityNodeInfo) = Rect().also(node::getBoundsInScreen)

    private fun granularity(value: Int) = Bundle().apply { putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_MOVEMENT_GRANULARITY_INT, value) }

    /** The node and its descendants, one line each, indented, as the report shows them. */
    private fun dump(node: AccessibilityNodeInfo, depth: Int = 0): String = buildString {
        val flags = listOfNotNull(
            "heading".takeIf { node.isHeading },
            "clickable".takeIf { node.isClickable },
            "long-clickable".takeIf { node.isLongClickable },
            "scrollable".takeIf { node.isScrollable },
            "selectable-text".takeIf { node.isTextSelectable },
            "invisible".takeIf { !node.isVisibleToUser },
        )
        val text = node.text?.toString()?.replace('\n', ' ')?.let { if (it.length > 60) it.take(60) + "…" else it }
        append("  ".repeat(depth)).append(node.className?.toString()?.substringAfterLast('.'))
        text?.let { append(" \"").append(it).append('"') }
        node.contentDescription?.let { append(" desc=\"").append(it).append('"') }
        node.stateDescription?.let { append(" state=\"").append(it).append('"') }
        node.collectionInfo?.let { append(" table=${it.rowCount}x${it.columnCount}") }
        node.collectionItemInfo?.let { append(" cell=(${it.rowIndex},${it.columnIndex})") }
        if (flags.isNotEmpty()) append(' ').append(flags.joinToString(" "))
        val actions = node.actionList.mapNotNull { it.label?.toString() }
        if (actions.isNotEmpty()) append(" actions=").append(actions)
        append(" ").append(bounds(node).toShortString()).append('\n')
        for (child in children(node)) append(dump(child, depth + 1))
    }

    private companion object {
        const val PACKAGE = "app.quokka.reader"
    }
}
