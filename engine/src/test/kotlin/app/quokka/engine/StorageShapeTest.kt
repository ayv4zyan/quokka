package app.quokka.engine

import app.quokka.engine.convert.EpubConverter
import app.quokka.engine.storage.BookCodec
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Stored books carry no field tags, so a model change read by an old file would silently misread
 * it. This test ties the model's shape to the format version: change the model, and it fails until
 * FORMAT_VERSION goes up and the new shape is recorded here.
 */
class StorageShapeTest {
    private val shapes = mapOf(
        6 to "a5f2c19c66e4efda8c4d1074581c368f5a088e20c65841dc49484204eb014983",
        7 to "a5f2c19c66e4efda8c4d1074581c368f5a088e20c65841dc49484204eb014983",
        9 to "3d489c963b8f6cdad076984a7c0450027375f10de5eae3e0e037623bd1f2c55c",
        10 to "478f91d782d07ca0943dd58267175db5584004daa3a672eba1c7646598383de8",
    )

    @Test
    fun `the stored model's shape belongs to the current format version`() {
        val digest = MessageDigest.getInstance("SHA-256").digest(BookCodec.shape().toByteArray()).joinToString("") { "%02x".format(it) }
        assertEquals(
            shapes[EpubConverter.FORMAT_VERSION],
            digest,
            "The stored model changed. Raise EpubConverter.FORMAT_VERSION and record the new shape here: ${EpubConverter.FORMAT_VERSION} to \"$digest\"",
        )
    }
}
