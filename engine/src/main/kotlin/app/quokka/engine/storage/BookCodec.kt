package app.quokka.engine.storage

import app.quokka.engine.convert.EpubConverter
import app.quokka.engine.model.Book
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerializationException
import kotlinx.serialization.decodeFromByteArray
import kotlinx.serialization.encodeToByteArray
import kotlinx.serialization.protobuf.ProtoBuf
import java.nio.ByteBuffer

/**
 * Stores converted books, so opening a book only loads it and never parses EPUB again.
 *
 * A stored book starts with a magic number and [EpubConverter.FORMAT_VERSION]. A book stored by
 * an older converter decodes to null, which tells the app to convert it again.
 */
@OptIn(ExperimentalSerializationApi::class)
object BookCodec {
    private val magic = byteArrayOf('Q'.code.toByte(), 'K'.code.toByte(), 'B'.code.toByte(), 'K'.code.toByte())
    private const val HEADER = 8

    fun encode(book: Book): ByteArray {
        val body = ProtoBuf.encodeToByteArray(book)
        return ByteBuffer.allocate(HEADER + body.size).put(magic).putInt(EpubConverter.FORMAT_VERSION).put(body).array()
    }

    /** Returns null when the data was stored by another converter version or is damaged. */
    fun decode(bytes: ByteArray): Book? {
        if (bytes.size < HEADER || !bytes.copyOfRange(0, 4).contentEquals(magic)) return null
        if (ByteBuffer.wrap(bytes, 4, 4).int != EpubConverter.FORMAT_VERSION) return null
        return try {
            ProtoBuf.decodeFromByteArray<Book>(bytes.copyOfRange(HEADER, bytes.size))
        } catch (_: SerializationException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }
}
