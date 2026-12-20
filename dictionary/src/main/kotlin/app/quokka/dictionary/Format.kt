package app.quokka.dictionary

import java.util.Locale

/**
 * The binary dictionary layout, shared by the build-time compiler and [Dictionary].
 *
 * Integers in the header and the two tables are 4-byte big-endian. Outside the tag, weight,
 * embedding and clue tables other numbers use unsigned LEB128 varints. A string is a varint byte length
 * followed by UTF-8 bytes. A string
 * reference is the absolute offset of a string in the pool. Offsets count from the first byte.
 *
 * ```
 * header       magic, version, key count, key table offset, token table offset, grammar vector offsets, masked, semantic GRU and sentence offsets
 * tags         int count followed by sorted (int word hash, byte semantic class, byte part of speech) triples
 * grammar      one sparse weight vector for each part of speech
 * sentence     int count, then sorted (int word hash, 50 bytes of signed four-bit components) rows
 * embeddings   two tables, each an int count followed by sorted (int feature hash, WIDTH signed bytes) rows
 * sequence     ROW recurrent bytes followed by sorted token embeddings (int count, then int hash and ROW bytes per token)
 * usage        sparse weight vectors followed by optional sense vectors
 * tokens       UTF-8 bytes of every token, most frequent first
 * token table  token start offsets, then the end offset of the last token
 * pool         every distinct key and written form, once
 * synsets      definition text, example count, example texts, member count, member references, clue table, optional sense vectors
 * keys         one record per key, in the order of the key table
 * key table    key record offsets, sorted by the key's UTF-8 bytes
 * ```
 *
 * Definitions and examples are texts: a varint token count, then a varint index per token. A
 * token is a run of letters with the space after it, or any other single character.
 *
 * A model offset of zero means no trained weights. A sparse vector starts with a signed
 * short bias and an int count, then sorted (int feature hash, signed byte weight) pairs.
 * Divide bias and weights by [SCALE]. Each usage vector ends with a flags byte. The upper
 * seven bits count training observations (saturated at 127). The low bit signals
 * that WIDTH signed bytes follow for the masked model.
 * Divide embedding and sense vector components by [VECTOR_SCALE].
 * A clue table holds an unsigned short count followed by sorted 4-byte feature hashes,
 * then a flags byte. Bit zero indicates WIDTH concept bytes and bit one indicates
 * WIDTH definition bytes. Bit two adds SentenceVector.WIDTH signed bytes
 * scaled by SentenceVector.SCALE. The vectors follow in that order.
 *
 * A key is a lowercased written form. Its record holds the key reference, then the headwords
 * that lowercase to it (written form reference, part-of-speech group count, and per group the
 * part-of-speech code, the sense count and pairs of synset and usage vector offsets in WordNet's sense order), then
 * the irregular inflections it spells (part-of-speech code and base form reference).
 */
internal object Format {
    const val MAGIC = 0x51444943 // "QDIC"
    const val VERSION = 10
    const val SCALE = 32
    const val GRAMMAR = 20
    const val WIDTH = 48
    const val VECTOR_SCALE = 64
    val LANGUAGE = GRAMMAR + 4 * PartOfSpeech.entries.size
    val SEMANTIC = LANGUAGE + 4
    val SEQUENCE = SEMANTIC + 4
    val SENTENCE = SEQUENCE + 4
    val HEADER_SIZE = SENTENCE + 4

    fun usageFlags(observations: Int, vector: Boolean): Int = (observations.coerceAtMost(127) shl 1) or if (vector) 1 else 0
}

internal fun keyOf(text: String): String = text.lowercase(Locale.ROOT)

internal val PartOfSpeech.code: Int get() = ordinal

internal fun partOfSpeech(code: Int): PartOfSpeech = PartOfSpeech.entries[code]
