package app.quokka.dictionary

import java.util.Locale

/**
 * The binary dictionary layout, shared by the build-time compiler and [Dictionary].
 *
 * Integers in the header and the key table are 4-byte big-endian. Every other number is an
 * unsigned LEB128 varint. A string is a varint byte length followed by UTF-8 bytes. A string
 * reference is the absolute offset of a string in the pool. Offsets count from the first byte.
 *
 * ```
 * header      magic, version, key count, key table offset
 * pool        every distinct key and written form, once
 * synsets     definition, example count, examples, member count, member references
 * keys        one record per key, in the order of the key table
 * key table   key record offsets, sorted by the key's UTF-8 bytes
 * ```
 *
 * A key is a lowercased written form. Its record holds the key reference, then the headwords
 * that lowercase to it (written form reference, part-of-speech group count, and per group the
 * part-of-speech code, the sense count and the synset offsets in WordNet's sense order), then
 * the irregular inflections it spells (part-of-speech code and base form reference).
 */
internal object Format {
    const val MAGIC = 0x51444943 // "QDIC"
    const val VERSION = 1
    const val HEADER_SIZE = 16
}

internal fun keyOf(text: String): String = text.lowercase(Locale.ROOT)

internal val PartOfSpeech.code: Int get() = ordinal

internal fun partOfSpeech(code: Int): PartOfSpeech = PartOfSpeech.entries[code]
