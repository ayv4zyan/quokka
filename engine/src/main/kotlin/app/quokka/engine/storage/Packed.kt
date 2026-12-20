package app.quokka.engine.storage

import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerializationException
import kotlinx.serialization.SerializationStrategy
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.AbstractDecoder
import kotlinx.serialization.encoding.AbstractEncoder
import kotlinx.serialization.encoding.CompositeDecoder
import kotlinx.serialization.encoding.CompositeEncoder
import kotlinx.serialization.modules.EmptySerializersModule
import kotlinx.serialization.modules.SerializersModule

/**
 * The binary form of a stored book: every value of the model in declaration order, with no field
 * names, tags or lengths, because the same model writes and reads it and a book from another model
 * carries another format version.
 *
 * A list or map starts with its size, a value that may be absent with a byte saying whether it is
 * there, and a value of a sealed type with its serial name. Whole numbers are variable-length
 * (zigzag LEB128), strings UTF-8 after their length in bytes.
 *
 * Reading walks the declarations straight through, so loading a book allocates the book and little
 * else. ProtoBuf looked each field up and built descriptors as it went: loading War and Peace made
 * 227 MB of garbage, which in a newly started app costs more than the reading itself.
 */
@OptIn(ExperimentalSerializationApi::class)
internal object Packed {
    /** [value] packed after [prefix]. */
    fun <T> encode(serializer: SerializationStrategy<T>, value: T, prefix: ByteArray): ByteArray {
        val output = Output(prefix)
        Encoder(output).encodeSerializableValue(serializer, value)
        return output.toByteArray()
    }

    /** The value packed in [bytes] from [offset] to their end. */
    @Throws(SerializationException::class)
    fun <T> decode(deserializer: DeserializationStrategy<T>, bytes: ByteArray, offset: Int): T {
        val input = Input(bytes, offset)
        val value = Decoder(input).decodeSerializableValue(deserializer)
        if (!input.atEnd) throw SerializationException("Bytes left after the value")
        return value
    }

    private class Output(prefix: ByteArray) {
        private var bytes = prefix.copyOf(maxOf(prefix.size * 2, 1 shl 16))
        private var size = prefix.size

        fun byte(value: Int) {
            ensure(1)
            bytes[size++] = value.toByte()
        }

        fun unsigned(value: Long) {
            var rest = value
            while (rest and 0x7FL.inv() != 0L) {
                byte(((rest and 0x7F) or 0x80).toInt())
                rest = rest ushr 7
            }
            byte(rest.toInt())
        }

        fun signed(value: Long) = unsigned((value shl 1) xor (value shr 63))

        fun fixed(value: Long, count: Int) {
            for (i in 0 until count) byte((value ushr (8 * i)).toInt())
        }

        fun bytes(value: ByteArray) {
            ensure(value.size)
            value.copyInto(bytes, size)
            size += value.size
        }

        fun toByteArray(): ByteArray = bytes.copyOf(size)

        private fun ensure(count: Int) {
            if (size + count > bytes.size) bytes = bytes.copyOf(maxOf(bytes.size * 2, size + count))
        }
    }

    /** Reads [bytes] from [position] on; anything that runs past their end is damage. */
    private class Input(private val bytes: ByteArray, private var position: Int) {
        val atEnd get() = position == bytes.size

        fun byte(): Int {
            if (position >= bytes.size) throw SerializationException("The bytes end early")
            return bytes[position++].toInt()
        }

        fun unsigned(): Long {
            var result = 0L
            var shift = 0
            while (shift < 64) {
                val next = byte()
                result = result or ((next and 0x7F).toLong() shl shift)
                if (next and 0x80 == 0) return result
                shift += 7
            }
            throw SerializationException("A number that never ends")
        }

        fun signed(): Long = unsigned().let { (it ushr 1) xor -(it and 1) }

        fun fixed(count: Int): Long {
            var result = 0L
            for (i in 0 until count) result = result or ((byte() and 0xFF).toLong() shl (8 * i))
            return result
        }

        /** A count of things that follow, each at least a byte long, so it can't be more than the bytes left. */
        fun count(): Int {
            val count = unsigned()
            if (count > bytes.size - position) throw SerializationException("A count of $count with ${bytes.size - position} bytes left")
            return count.toInt()
        }

        fun string(): String {
            val length = count()
            return bytes.decodeToString(position, position + length).also { position += length }
        }
    }

    private class Encoder(private val output: Output) : AbstractEncoder() {
        override val serializersModule: SerializersModule = EmptySerializersModule()

        override fun encodeBoolean(value: Boolean) = output.byte(if (value) 1 else 0)
        override fun encodeByte(value: Byte) = output.byte(value.toInt())
        override fun encodeShort(value: Short) = output.signed(value.toLong())
        override fun encodeInt(value: Int) = output.signed(value.toLong())
        override fun encodeLong(value: Long) = output.signed(value)
        override fun encodeFloat(value: Float) = output.fixed(value.toRawBits().toLong(), 4)
        override fun encodeDouble(value: Double) = output.fixed(value.toRawBits(), 8)
        override fun encodeChar(value: Char) = output.unsigned(value.code.toLong())
        override fun encodeEnum(enumDescriptor: SerialDescriptor, index: Int) = output.unsigned(index.toLong())
        override fun encodeNull() = output.byte(0)
        override fun encodeNotNullMark() = output.byte(1)

        override fun encodeString(value: String) {
            val utf8 = value.encodeToByteArray()
            output.unsigned(utf8.size.toLong())
            output.bytes(utf8)
        }

        override fun beginCollection(descriptor: SerialDescriptor, collectionSize: Int): CompositeEncoder {
            output.unsigned(collectionSize.toLong())
            return this
        }
    }

    private class Decoder(private val input: Input) : AbstractDecoder() {
        private var counts = IntArray(16)
        private var indices = IntArray(16)
        private var depth = 0
        override val serializersModule: SerializersModule = EmptySerializersModule()

        override fun decodeSequentially() = true

        override fun decodeElementIndex(descriptor: SerialDescriptor): Int {
            val top = depth - 1
            val i = indices[top]
            if (i == counts[top]) return CompositeDecoder.DECODE_DONE
            indices[top] = i + 1
            return i
        }

        override fun beginStructure(descriptor: SerialDescriptor): CompositeDecoder {
            if (depth == counts.size) {
                counts = counts.copyOf(counts.size * 2)
                indices = indices.copyOf(indices.size * 2)
            }
            counts[depth] = descriptor.elementsCount
            indices[depth] = 0
            depth++
            return this
        }

        override fun endStructure(descriptor: SerialDescriptor) {
            depth--
        }

        override fun decodeCollectionSize(descriptor: SerialDescriptor): Int = input.count().also { counts[depth - 1] = it }

        override fun decodeBoolean() = input.byte() != 0
        override fun decodeByte() = input.byte().toByte()
        override fun decodeShort() = input.signed().toInt().toShort()
        override fun decodeInt() = input.signed().toInt()
        override fun decodeLong() = input.signed()
        override fun decodeFloat() = Float.fromBits(input.fixed(4).toInt())
        override fun decodeDouble() = Double.fromBits(input.fixed(8))
        override fun decodeChar() = input.unsigned().toInt().toChar()
        override fun decodeString() = input.string()
        override fun decodeEnum(enumDescriptor: SerialDescriptor) = input.unsigned().toInt()
        override fun decodeNotNullMark() = input.byte() != 0
        override fun decodeNull(): Nothing? = null
    }
}
