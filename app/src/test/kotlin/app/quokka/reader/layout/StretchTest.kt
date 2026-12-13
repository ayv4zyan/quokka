package app.quokka.reader.layout

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class StretchTest {
    // Literata's word space at a phone's default size: 9 px of 47 px, about a fifth of an em.
    private val size = 47f
    private val space = 9f

    private fun filled(stretch: Stretch, spaces: Int, characters: Int) = stretch.perSpace * spaces + stretch.letterSpacing * size * characters

    @Test
    fun `a line that fits needs nothing`() {
        assertEquals(Stretch.NONE, Stretch.of(0f, spaces = 7, characters = 40, space = space, textSize = size))
    }

    @Test
    fun `slack goes to the word spaces alone while they are ordinary spaces`() {
        val easy = Stretch.EASY_SPACE * size - space
        val stretch = Stretch.of(7 * easy, spaces = 7, characters = 40, space = space, textSize = size)
        assertEquals(easy, stretch.perSpace, 0.001f)
        assertEquals(0f, stretch.letterSpacing)
    }

    @Test
    fun `a face whose spaces are already ordinary still stretches them a little first`() {
        val wide = 0.35f * size
        val stretch = Stretch.of(7f, spaces = 7, characters = 40, space = wide, textSize = size)
        assertEquals(1f, stretch.perSpace, 0.001f)
        assertEquals(0f, stretch.letterSpacing)
    }

    @Test
    fun `more slack spaces the letters before the word spaces open wide`() {
        val easy = Stretch.EASY_SPACE * size - space
        val extra = 7 * easy + 20f
        val stretch = Stretch.of(extra, spaces = 7, characters = 40, space = space, textSize = size)
        assertEquals(easy, stretch.perSpace, 0.001f)
        assertTrue(stretch.letterSpacing > 0f && stretch.letterSpacing < Stretch.MAX_LETTER_SPACING)
        assertEquals(extra, filled(stretch, 7, 40), 0.01f)
    }

    @Test
    fun `a loose line is filled to the edge while its spaces can grow`() {
        val extra = 100f
        val stretch = Stretch.of(extra, spaces = 7, characters = 40, space = space, textSize = size)
        assertEquals(Stretch.MAX_LETTER_SPACING, stretch.letterSpacing, 0.0001f)
        assertEquals(extra, filled(stretch, 7, 40), 0.01f)
        assertTrue(space + stretch.perSpace <= Stretch.MAX_SPACE * size + 0.001f)
    }

    @Test
    fun `no space grows past its limit, so what is left stays at the line's end`() {
        val stretch = Stretch.of(400f, spaces = 3, characters = 20, space = space, textSize = size)
        assertEquals(Stretch.MAX_SPACE * size, space + stretch.perSpace, 0.001f)
        assertEquals(Stretch.MAX_LETTER_SPACING, stretch.letterSpacing, 0.0001f)
        assertTrue(filled(stretch, 3, 20) < 400f)
    }

    @Test
    fun `a face with wide spaces gets no wider holes`() {
        val wide = 0.3f * size
        val stretch = Stretch.of(400f, spaces = 3, characters = 20, space = wide, textSize = size)
        assertEquals(Stretch.MAX_SPACE * size, wide + stretch.perSpace, 0.001f)
    }

    @Test
    fun `a line of one word takes its slack in its letters`() {
        val stretch = Stretch.of(10f, spaces = 0, characters = 20, space = space, textSize = size)
        assertEquals(0f, stretch.perSpace)
        assertEquals(10f, filled(stretch, 0, 20), 0.01f)
    }

    @Test
    fun `a squeezed line shrinks its spaces a little before it draws its letters together`() {
        val small = Stretch.of(-7f, spaces = 7, characters = 40, space = space, textSize = size)
        assertEquals(-1f, small.perSpace, 0.001f)
        assertEquals(0f, small.letterSpacing)

        val large = Stretch.of(-30f, spaces = 7, characters = 40, space = space, textSize = size)
        assertTrue(large.letterSpacing < 0f && large.letterSpacing >= -Stretch.MAX_TIGHTENING)
        assertEquals(-30f, filled(large, 7, 40), 0.01f)
    }

    @Test
    fun `a squeezed line always fits, its spaces taking what its letters can't`() {
        // The most Android's breaker squeezes: a third of every space.
        val extra = -7 * space / 3
        val stretch = Stretch.of(extra, spaces = 7, characters = 10, space = space, textSize = size)
        assertEquals(-Stretch.MAX_TIGHTENING, stretch.letterSpacing, 0.0001f)
        assertTrue(abs(filled(stretch, 7, 10) - extra) < 0.01f)
    }
}
