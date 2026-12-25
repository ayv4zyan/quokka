package app.quokka.engine.storage

import app.quokka.engine.convert.EpubConverter
import app.quokka.engine.model.Book
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.StructureKind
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

    /**
     * The shape of the stored model: every class, field, type and sealed case, in order. The packed
     * format has no field tags, so any change here must come with a new [EpubConverter.FORMAT_VERSION];
     * a test pins this shape to the version and fails when one changes without the other.
     */
    @OptIn(ExperimentalSerializationApi::class)
    fun shape(): String {
        val seen = mutableSetOf<String>()
        val out = StringBuilder()
        fun walk(descriptor: SerialDescriptor) {
            val name = descriptor.serialName.removeSuffix("?")
            out.append(name).append(':').append(descriptor.kind).append(if (descriptor.isNullable) "?" else "").append('{')
            // Every list has the same name, whatever it holds, so what each one holds is always written.
            if (descriptor.kind == StructureKind.LIST || descriptor.kind == StructureKind.MAP || seen.add(name)) {
                for (i in 0 until descriptor.elementsCount) {
                    out.append(descriptor.getElementName(i)).append(if (descriptor.isElementOptional(i)) "=" else "").append(' ')
                    walk(descriptor.getElementDescriptor(i))
                }
            }
            out.append('}')
        }
        walk(Book.serializer().descriptor)
        return out.toString()
    }

    /** Returns null when the data was stored by another converter version or is damaged. */
    fun decode(bytes: ByteArray): Book? {
        if (bytes.size < HEADER || !bytes.copyOfRange(0, 4).contentEquals(magic)) return null
        if (ByteBuffer.wrap(bytes, 4, 4).int != EpubConverter.FORMAT_VERSION) return null
        return try {
            Packed.decode(Book.serializer(), bytes, HEADER)
        } catch (_: SerializationException) {
            null
        } catch (_: RuntimeException) {
            // A damaged file can fail anywhere while reading (a size past the end, a bad string);
            // whatever the failure, the answer is the same: convert the book again.
            null
        }
    }
}
