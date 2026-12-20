package app.quokka.dictionary

import java.nio.ByteBuffer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class UsageFlagsTest {
    @Test
    fun `a large observation count does not change the presence of a sense vector`() {
        val bytes = ByteBuffer.allocate(8)
        val model = ContextModel(bytes)
        // At offset one, a zero bias and zero sparse terms precede the flags.
        for (count in listOf(0, 1, 49, 50, 64, 127, 500)) {
            for (present in listOf(false, true)) {
                bytes.put(7, Format.usageFlags(count, present).toByte())
                assertEquals(count.coerceAtMost(127), model.observations(1))
                assertEquals(present, model.hasVector(1))
            }
        }
        assertEquals(0, model.observations(0))
        assertFalse(model.hasVector(0))
    }
}
