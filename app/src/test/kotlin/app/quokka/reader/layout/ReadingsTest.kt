package app.quokka.reader.layout

import kotlin.test.Test
import kotlin.test.assertEquals

class ReadingsTest {
    @Test
    fun `characters broken over two lines share their reading and lose none of it`() {
        assertEquals("とうきょう", "とうきょう".part(0f, 1f))
        assertEquals("とう" to "きょう", "とうきょう".part(0f, 0.4f) to "とうきょう".part(0.4f, 1f))
        assertEquals("𛀁" to "か", "𛀁か".part(0f, 0.5f) to "𛀁か".part(0.5f, 1f))
    }
}
