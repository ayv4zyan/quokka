package app.quokka.reader.selection

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MagnifierTest {
    private val frame = 1 / 60f

    @Test
    fun `the spring reaches a target that jumped a line without overshooting it`() {
        val spring = Spring(omega = 40f)
        spring.snap(500f)
        var arrived = false
        var frames = 0
        while (!arrived && frames < 60) {
            arrived = spring.step(560f, frame)
            assertTrue(spring.value in 500f..560f, "overshot to ${spring.value}")
            frames++
        }
        assertTrue(arrived)
        assertEquals(560f, spring.value)
        // Smoothly, over several frames, but within a fraction of a second.
        assertTrue(frames in 4..20, "took $frames frames")
    }

    @Test
    fun `the spring moves the same however the frames fall`() {
        val one = Spring(omega = 60f).apply { snap(0f) }
        val two = Spring(omega = 60f).apply { snap(0f) }
        one.step(100f, 2 * frame)
        two.step(100f, frame)
        two.step(100f, frame)
        assertEquals(one.value, two.value, 0.001f)
        assertEquals(one.velocity, two.velocity, 0.01f)
    }

    @Test
    fun `the spring follows a moving finger closely`() {
        val spring = Spring(omega = 60f).apply { snap(0f) }
        // A finger moving 300 px a second along the line, for half a second.
        var target = 0f
        repeat(30) {
            target += 300f * frame
            spring.step(target, frame)
        }
        assertTrue(target - spring.value < 12f, "lagged ${target - spring.value} px")
    }

    @Test
    fun `the lens sits above the point it magnifies, centered on it`() {
        val frame = lensFrame(x = 540f, y = 1000f, viewLeft = 0f, viewTop = 0f, viewWidth = 1080, areaWidth = 1080, areaHeight = 2400, width = 300, height = 144, zoom = 1.25f, lift = 126f)
        assertEquals(390f, frame.left)
        assertEquals(1000f - 126f - 72f, frame.top)
        assertEquals(540f, frame.contentX)
        assertEquals(1000f, frame.contentY)
    }

    @Test
    fun `the lens follows a view placed lower in the window`() {
        val frame = lensFrame(x = 540f, y = 100f, viewLeft = 0f, viewTop = 1500f, viewWidth = 1080, areaWidth = 1080, areaHeight = 2400, width = 300, height = 144, zoom = 1.25f, lift = 126f)
        assertEquals(1500f + 100f - 126f - 72f, frame.top)
        assertEquals(100f, frame.contentY)
    }

    @Test
    fun `near the screen's edges the lens stays on screen`() {
        val left = lensFrame(x = 20f, y = 60f, viewLeft = 0f, viewTop = 0f, viewWidth = 1080, areaWidth = 1080, areaHeight = 2400, width = 300, height = 144, zoom = 1.25f, lift = 126f)
        assertEquals(0f, left.left)
        assertEquals(0f, left.top)
        val right = lensFrame(x = 1070f, y = 1000f, viewLeft = 0f, viewTop = 0f, viewWidth = 1080, areaWidth = 1080, areaHeight = 2400, width = 300, height = 144, zoom = 1.25f, lift = 126f)
        assertEquals(780f, right.left)
    }

    @Test
    fun `near the view's sides the lens shows the text off center instead of past it`() {
        // The lens shows 300 / 1.25 = 240 px of the view, so its middle stays 120 px inside.
        val left = lensFrame(x = 20f, y = 1000f, viewLeft = 0f, viewTop = 0f, viewWidth = 1080, areaWidth = 1080, areaHeight = 2400, width = 300, height = 144, zoom = 1.25f, lift = 126f)
        assertEquals(120f, left.contentX)
        val right = lensFrame(x = 1070f, y = 1000f, viewLeft = 0f, viewTop = 0f, viewWidth = 1080, areaWidth = 1080, areaHeight = 2400, width = 300, height = 144, zoom = 1.25f, lift = 126f)
        assertEquals(960f, right.contentX)
    }
}
