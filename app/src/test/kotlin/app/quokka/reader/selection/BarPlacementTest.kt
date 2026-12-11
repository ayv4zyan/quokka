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
}
