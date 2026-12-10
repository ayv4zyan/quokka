package app.quokka.engine.model

import kotlinx.serialization.Serializable

/**
 * A book converted into Quokka's own format: meaning without the publisher's looks.
 *
 * Everything here is independent of font, text size and screen, so it can be stored once
 * and shown on any device.
 */
@Serializable
data class Book(
    val metadata: BookMetadata,
    val chapters: List<Chapter>,
    val toc: List<TocEntry>,
)

@Serializable
data class BookMetadata(
    val title: String,
    val authors: List<Author> = emptyList(),
    val language: String? = null,
    val identifier: String? = null,
    val publisher: String? = null,
    val published: String? = null,
    val description: String? = null,
    val series: Series? = null,
    /** Path of the cover image inside the EPUB, if the book has one. */
    val coverImage: String? = null,
    val direction: TextDirection = TextDirection.AUTO,
)

@Serializable
data class Author(val name: String, val sortName: String? = null)

@Serializable
data class Series(val name: String, val position: String? = null)

@Serializable
enum class TextDirection { AUTO, LTR, RTL }

/**
 * One spine document of the EPUB.
 *
 * [blocks] is the reading stream. [notes] holds footnotes that the book hides from the reading
 * stream (EPUB `aside` notes); they are reachable through note references.
 */
@Serializable
data class Chapter(
    val index: Int,
    /** Path of the source document inside the EPUB. */
    val source: String,
    val title: String? = null,
    /** False for documents the publisher marked as outside the reading order. */
    val linear: Boolean = true,
    val blocks: List<Block>,
    val notes: List<Block> = emptyList(),
    val wordCount: Int,
)

@Serializable
data class TocEntry(
    val title: String,
    val target: BlockRange?,
    val children: List<TocEntry> = emptyList(),
)

@Serializable
enum class Stream { MAIN, NOTES }

/** A run of blocks in one chapter. [end] is exclusive. */
@Serializable
data class BlockRange(
    val chapter: Int,
    val start: Int,
    val end: Int,
    val stream: Stream = Stream.MAIN,
)
