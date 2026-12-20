package app.quokka.dictionary.compiler

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class VerbFramesTest {
    @Test
    fun `a frame must be repeated and informative to change a sense weight`() {
        val frames = VerbFrames(3)
        repeat(4) { frames.observe(0, 10) }
        repeat(3) { frames.observe(1, 20) }
        frames.observe(1, null)
        val original = Weights(0.25, mapOf(30 to 0.5))
        val first = frames.augment(0, original)
        val second = frames.augment(1, original)
        assertTrue(first.terms.getValue(10) > 0)
        assertTrue(second.terms.getValue(10) < 0)
        assertEquals(setOf(10, 30), first.terms.keys)
        assertEquals(original.bias, first.bias)
        assertEquals(original.terms, frames.augment(2, original).terms)
        assertEquals(mapOf(30 to 0.5), original.terms)
    }
}
