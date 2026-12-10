package app.quokka.engine.storage

import app.quokka.engine.convert.EpubConverter
import app.quokka.engine.model.Book
import kotlinx.serialization.SerializationException
import java.nio.ByteBuffer

/**
 * Stores converted books, so opening a book only loads it and never parses EPUB again.
 *
 * A stored book starts with a magic number and [EpubConverter.FORMAT_VERSION], then the book in
 * [Packed] form. A book stored by another converter decodes to null, which tells the app to
 * convert it again.
 */
object BookCodec {
    private val magic = byteArrayOf('Q'.code.toByte(), 'K'.code.toByte(), 'B'.code.toByte(), 'K'.code.toByte())
    private const val HEADER = 8

    fun encode(book: Book): ByteArray =
        Packed.encode(Book.serializer(), book, prefix = ByteBuffer.allocate(HEADER).put(magic).putInt(EpubConverter.FORMAT_VERSION).array())

    /** Returns null when the data was stored by another converter version or is damaged. */
    fun decode(bytes: ByteArray): Book? {
        if (bytes.size < HEADER || !bytes.copyOfRange(0, 4).contentEquals(magic)) return null
        if (ByteBuffer.wrap(bytes, 4, 4).int != EpubConverter.FORMAT_VERSION) return null
        return try {
            Packed.decode(Book.serializer(), bytes, HEADER)
        } catch (_: SerializationException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }
}
