package app.quokka.dictionary

import java.util.Locale

/**
 * The binary dictionary layout, shared by the build-time compiler and [Dictionary].
 *
 * Integers in the header and the two tables are 4-byte big-endian. Every other number is an
 * unsigned LEB128 varint. A string is a varint byte length followed by UTF-8 bytes. A string
 * reference is the absolute offset of a string in the pool. Offsets count from the first byte.
 *
 * ```
 * header       magic, version, key count, key table offset, token table offset
 * tokens       UTF-8 bytes of every token, most frequent first
 * token table  token start offsets, then the end offset of the last token
 * pool         every distinct key and written form, once
 * synsets      definition text, example count, example texts, member count, member references
 * keys         one record per key, in the order of the key table
 * key table    key record offsets, sorted by the key's UTF-8 bytes
 * ```
 *
 * Definitions and examples are texts: a varint token count, then a varint index per token. A
 * token is a run of letters with the space after it, or any other single character.
 *
 * A key is a lowercased written form. Its record holds the key reference, then the headwords
 * that lowercase to it (written form reference, part-of-speech group count, and per group the
 * part-of-speech code, the sense count and the synset offsets in WordNet's sense order), then
 * the irregular inflections it spells (part-of-speech code and base form reference).
 */
internal object Format {
    const val MAGIC = 0x51444943 // "QDIC"
    const val VERSION = 1
    const val HEADER_SIZE = 20
}

internal fun keyOf(text: String): String = text.lowercase(Locale.ROOT)

internal val PartOfSpeech.code: Int get() = ordinal

internal fun partOfSpeech(code: Int): PartOfSpeech = PartOfSpeech.entries[code]
