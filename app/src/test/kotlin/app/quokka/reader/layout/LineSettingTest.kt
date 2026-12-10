package app.quokka.reader.layout

import kotlin.test.Test
import kotlin.test.assertEquals

class LineSettingTest {
    @Test
    fun `a line of a phone's default text, about forty characters, is justified and hyphenated`() {
        assertEquals(LineSetting.JUSTIFIED, LineSetting.of(41f))
    }

    @Test
    fun `a short line at a large size is set ragged-right, so it never opens rivers`() {
        assertEquals(LineSetting.RAGGED, LineSetting.of(28f))
        assertEquals(LineSetting.RAGGED, LineSetting.of(18f))
    }

    @Test
    fun `the change comes at one measure`() {
        assertEquals(LineSetting.JUSTIFIED, LineSetting.of(LineSetting.MIN_JUSTIFIED_CHARACTERS))
        assertEquals(LineSetting.RAGGED, LineSetting.of(LineSetting.MIN_JUSTIFIED_CHARACTERS - 0.5f))
    }
}
