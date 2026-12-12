package app.quokka.style

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SurfaceDepthTest {
    @Test
    fun sheetShadowFadesMonotonicallyToZeroAtTheOuterEdge() {
        for (dark in listOf(false, true)) {
            val edge = sheetShadowAlpha(0f, dark)
            assertTrue(edge > 0f, "Edge alpha should be positive for dark=$dark")
            assertEquals(0f, sheetShadowAlpha(30f, dark))
            assertEquals(0f, sheetShadowAlpha(40f, dark))

            var previous = edge
            for (d in 1..30) {
                val current = sheetShadowAlpha(d.toFloat(), dark)
                assertTrue(current <= previous, "Shadow grew at ${d}dp for dark=$dark: $current > $previous")
                previous = current
            }
        }
    }

    @Test
    fun darkModeSheetShadowIsStrongerThanLightMode() {
        assertTrue(sheetShadowAlpha(0f, dark = true) > sheetShadowAlpha(0f, dark = false))
        assertTrue(sheetShadowAlpha(10f, dark = true) > sheetShadowAlpha(10f, dark = false))
    }
}
