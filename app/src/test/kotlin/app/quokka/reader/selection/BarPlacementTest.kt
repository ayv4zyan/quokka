package app.quokka.reader.selection

import kotlin.test.Test
import kotlin.test.assertEquals

class BarPlacementTest {
    private val height = 48
    private val gap = 8

    @Test
    fun `the bar goes just below the handle the finger let go of`() {
        val anchor = SelectionAnchor(top = 900, bottom = 1000, x = 540)
        assertEquals(1000 + gap, barTop(anchor, height, gap, areaTop = 100, areaBottom = 2300))
    }

    @Test
    fun `with no room below, the bar goes above the finger's line`() {
        // The finger let go near the bottom of the screen.
        val anchor = SelectionAnchor(top = 2100, bottom = 2250, x = 540)
        assertEquals(2100 - gap - height, barTop(anchor, height, gap, areaTop = 100, areaBottom = 2300))
    }

    @Test
    fun `a handle out of sight sends the bar above its line`() {
        val anchor = SelectionAnchor(top = 600, bottom = null, x = 540)
        assertEquals(600 - gap - height, barTop(anchor, height, gap, areaTop = 100, areaBottom = 2300))
    }

    @Test
    fun `the bar stays above a sheet under the selection`() {
        // No room above, and the sheet's top is too close under the handle: the bar goes over the selection, at the top.
        val anchor = SelectionAnchor(top = 110, bottom = 400, x = 540)
        assertEquals(100 + gap, barTop(anchor, height, gap, areaTop = 100, areaBottom = 430))
    }

    @Test
    fun `a selection under the sheet gets the bar just above the sheet`() {
        // A note's word that the definition rose over.
        val anchor = SelectionAnchor(top = 2000, bottom = 2150, x = 540)
        assertEquals(1500 - gap - height, barTop(anchor, height, gap, areaTop = 100, areaBottom = 1500))
    }

    @Test
    fun `a selection filling the screen gets the bar at the top, over it`() {
        val anchor = SelectionAnchor(top = null, bottom = null, x = 540)
        assertEquals(100 + gap, barTop(anchor, height, gap, areaTop = 100, areaBottom = 2300))
    }

    @Test
    fun `the bar centers on the selection, inside the screen's sides`() {
        assertEquals(540 - 150, barLeft(540, 300, areaLeft = 20, areaRight = 1060))
        assertEquals(20, barLeft(60, 300, areaLeft = 20, areaRight = 1060))
        assertEquals(1060 - 300, barLeft(1050, 300, areaLeft = 20, areaRight = 1060))
    }

    @Test
    fun `a bar wider than the screen starts at its left side`() {
        assertEquals(20, barLeft(540, 1200, areaLeft = 20, areaRight = 1060))
    }

    @Test
    fun `every action shows when they fit and nothing else waits`() {
        assertEquals(4, fitting(listOf(200, 120, 130, 180), moreWidth = 120, available = 700, more = false))
    }

    @Test
    fun `other apps keep room for the more button`() {
        assertEquals(3, fitting(listOf(200, 120, 130, 180), moreWidth = 120, available = 700, more = true))
    }

    @Test
    fun `actions that don't fit wait behind the more button`() {
        assertEquals(2, fitting(listOf(200, 120, 130, 180), moreWidth = 120, available = 500, more = false))
    }

    @Test
    fun `the likeliest action always shows`() {
        assertEquals(1, fitting(listOf(600, 120), moreWidth = 120, available = 500, more = false))
    }

    @Test
    fun `a single-line selection stays anchored to its line while scrolling past the top edge`() {
        // Top of the line crossed above insetTop (100), while its bottom and handle are still in sight.
        val start = Caret(x = 200f, top = 70, bottom = 130)
        val end = Caret(x = 400f, top = 70, bottom = 130)
        val anchor = anchorFor(start, end, movedStart = false, top = 100, bottom = 2300, viewWidth = 1080, handleHeight = 60, windowX = 0, windowY = 0)
        assertEquals(SelectionAnchor(top = 70, bottom = 190, x = 300), anchor)
        assertEquals(190 + gap, barTop(anchor, height, gap, areaTop = 100, areaBottom = 2300))
    }

    @Test
    fun `a single-line selection stays anchored to its line while scrolling past the bottom edge`() {
        // Bottom of the line crossed below areaBottom (2300), while its top is still in sight.
        val start = Caret(x = 200f, top = 2260, bottom = 2320)
        val end = Caret(x = 400f, top = 2260, bottom = 2320)
        val anchor = anchorFor(start, end, movedStart = false, top = 100, bottom = 2300, viewWidth = 1080, handleHeight = 60, windowX = 0, windowY = 0)
        assertEquals(SelectionAnchor(top = 2260, bottom = 2380, x = 300), anchor)
        assertEquals(2260 - gap - height, barTop(anchor, height, gap, areaTop = 100, areaBottom = 2300))
    }

    @Test
    fun `a multi-line selection falls back to the visible end when the moved handle scrolls out of sight`() {
        // User dragged the start handle, then scrolled until start left the top while end stayed in sight.
        val start = Caret(x = 180f, top = 20, bottom = 80)
        val end = Caret(x = 640f, top = 400, bottom = 460)
        val anchor = anchorFor(start, end, movedStart = true, top = 100, bottom = 2300, viewWidth = 1080, handleHeight = 60, windowX = 0, windowY = 0)
        assertEquals(SelectionAnchor(top = 400, bottom = 520, x = 640), anchor)
    }

    @Test
    fun `a selection spanning past both edges centers over the screen`() {
        val start = Caret(x = 180f, top = 20, bottom = 80)
        val end = Caret(x = 640f, top = 2320, bottom = 2380)
        val anchor = anchorFor(start, end, movedStart = false, top = 100, bottom = 2300, viewWidth = 1080, handleHeight = 60, windowX = 0, windowY = 0)
        assertEquals(SelectionAnchor(top = null, bottom = null, x = 540), anchor)
        assertEquals(100 + gap, barTop(anchor, height, gap, areaTop = 100, areaBottom = 2300))
    }
}
