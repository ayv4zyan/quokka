package app.quokka.engine.search

import app.quokka.engine.model.Block
import app.quokka.engine.model.BlockRange
import app.quokka.engine.model.Fallback
import app.quokka.engine.model.Formula
import app.quokka.engine.model.Heading
import app.quokka.engine.model.Image
import app.quokka.engine.model.Paragraph
import app.quokka.engine.model.Preformatted
import app.quokka.engine.model.SceneBreak
import app.quokka.engine.model.Span
import app.quokka.engine.model.Stream
import app.quokka.engine.model.Table
import app.quokka.engine.model.TocEntry
import app.quokka.engine.model.internalTarget
import app.quokka.engine.position.Contents
import app.quokka.engine.position.Position
import app.quokka.engine.position.ReadingStream
import app.quokka.engine.text.TextStats

/** A block that search looks in. [text] is its plain text, which match offsets count in. */
sealed class Place(val chapter: Int, val block: Int, val text: String) {
    /** A block of the reading stream, at stream index [index]. */
    class Text(chapter: Int, block: Int, text: String, val index: Int) : Place(chapter, block, text)

    /**
     * A block of a note the book hides from the text. [note] is the whole note; [reference] is where
     * the text first refers to it, or null when nothing does.
     */
    class Note(chapter: Int, block: Int, text: String, val note: BlockRange, val reference: Position?) : Place(chapter, block, text)

    /** A block of a document outside the reading order, such as a glossary that only links reach. */
    class Document(chapter: Int, block: Int, text: String) : Place(chapter, block, text)
}

/** Characters [start] until [end] of [place]'s text match the query. */
class Match(val place: Place, val start: Int, val end: Int) {
    /** A short piece of the text around the match, for a list of results. */
    fun snippet(): Snippet = Snippet.around(place.text, start, end)
}

/** Matches under one title of the table of contents, in reading order. */
class SearchGroup(val title: String, val matches: List<Match>)

/** What a search for [query] found, in reading order: the text's matches, each note's after the text that first refers to it, then documents outside the reading order. */
class SearchResults(val query: String, val matches: List<Match>, val groups: List<SearchGroup>)

/**
 * The whole book's text, folded once for forgiving search (see [Folding]), and searched for what
 * the reader types: the text in reading order, the notes it refers to, and documents outside the
 * reading order. Building it reads every block, so it is built in the background; then any thread
 * may search it.
 *
 * A match starts where a word starts, so a few letters find the words they begin, and several
 * words match as a phrase. In scripts written without spaces, a match may start anywhere.
 */
class BookSearch(stream: ReadingStream, contents: Contents) {
    private val places: List<Place>

    /** Every place's folded text, in order, each followed by a line break, which folding turns into a space, so no match spans two blocks. */
    private val folded: String

    /** Where each place's folded text starts in [folded], plus the end. */
    private val starts: IntArray

    /** For each place, the source character of each of its folded characters; null where folding moved none. */
    private val sources: Array<IntArray?>

    /** The group of each place, as an index into [titles]: a section of the contents, or a document outside the reading order. */
    private val groupOf: IntArray
    private val titles: List<String>

    init {
        val places = ArrayList<Place>(stream.size)
        val groups = IntList(stream.size)
        val titles = contents.sections.mapTo(ArrayList()) { it.title }
        fun add(place: Place, group: Int) {
            if (place.text.isBlank()) return
            places += place
            groups.add(group)
        }
        val outside = Outside(stream)
        val sections = contents.sections
        var section = 0
        stream.forEachBlock { index, chapter, blockIndex, block ->
            while (section + 1 < sections.size && sections[section + 1].start <= index) section++
            add(Place.Text(chapter, blockIndex, block.plainText(), index), section)
            outside.notesAfter[index]?.forEach { add(it, section) }
        }
        for ((chapter, blocks) in outside.documents) {
            titles += outside.title(chapter)
            for (place in blocks) add(place, titles.size - 1)
        }

        val text = StringBuilder(places.sumOf { it.text.length + 1 })
        val starts = IntArray(places.size + 1)
        val sources = arrayOfNulls<IntArray>(places.size)
        val scratch = IntList(1024)
        for ((i, place) in places.withIndex()) {
            starts[i] = text.length
            scratch.clear()
            Folding.fold(place.text, text, scratch)
            if (!isIdentity(scratch, place.text.length)) sources[i] = scratch.toArray()
            text.append(BREAK)
        }
        starts[places.size] = text.length
        this.places = places
        this.folded = text.toString()
        this.starts = starts
        this.sources = sources
        this.groupOf = groups.toArray()
        this.titles = titles
    }

    /** How many characters a search compares. */
    val length get() = folded.length

    /**
     * Finds [query] in the book. [checkpoint] is called as the search goes, so a search that is no
     * longer wanted can stop by throwing from it.
     */
    fun find(query: String, checkpoint: () -> Unit = {}): SearchResults {
        val pattern = Pattern(query)
        val matches = ArrayList<Match>()
        // Each group's title and the index of its first match.
        val groupStarts = ArrayList<Pair<Int, Int>>()
        var place = 0
        var found = if (pattern.isEmpty) -1 else pattern.next(folded, 0)
        while (found >= 0) {
            checkpoint()
            while (starts[place + 1] <= found) place++
            if (groupStarts.lastOrNull()?.first != groupOf[place]) groupStarts += groupOf[place] to matches.size
            matches += inSource(place, found - starts[place], pattern.length)
            found = pattern.next(folded, found + pattern.length)
        }
        val groups = groupStarts.mapIndexed { i, (group, start) ->
            SearchGroup(titles[group], matches.subList(start, groupStarts.getOrNull(i + 1)?.second ?: matches.size))
        }
        return SearchResults(query, matches, groups)
    }

    /** The match of [length] folded characters from folded offset [from] of place [index], in the place's own text. */
    private fun inSource(index: Int, from: Int, length: Int): Match {
        val place = places[index]
        val map = sources[index]
        val start = map?.get(from) ?: from
        val last = map?.get(from + length - 1) ?: (from + length - 1)
        return Match(place, start, Folding.endAfter(place.text, last))
    }

    /**
     * What search finds outside the reading stream. Notes the book hides from the text go after the
     * stream block that first refers to them, or after their chapter's last block when nothing
     * does. Documents outside the reading order come after the whole stream, each under its own title.
     */
    private class Outside(private val stream: ReadingStream) {
        /** Notes to search after each stream index. */
        val notesAfter = HashMap<Int, MutableList<Place>>()

        /** The places of each document outside the reading order, in book order. */
        val documents = LinkedHashMap<Int, MutableList<Place>>()

        private class NoteReference(val target: BlockRange, val position: Position, val streamIndex: Int)

        init {
            val book = stream.book
            // Each note's first reference from the stream, by chapter and then by the note's first block.
            val references = HashMap<Int, LinkedHashMap<Int, NoteReference>>()
            val lastIndex = IntArray(book.chapters.size) { -1 }
            stream.forEachBlock { index, chapter, blockIndex, block ->
                lastIndex[chapter] = index
                for (span in block.spans()) {
                    val target = span.internalTarget() ?: continue
                    if (target.stream != Stream.NOTES) continue
                    val byStart = references.getOrPut(target.chapter) { LinkedHashMap() }
                    if (target.start !in byStart) {
                        val offset = if (block is Table) 0 else span.start
                        byStart[target.start] = NoteReference(target, Position(chapter, blockIndex, offset), index)
                    }
                }
            }
            for (chapter in book.chapters) {
                val last = lastIndex[chapter.index]
                if (last < 0) {
                    documents[chapter.index] = chapter.blocks.mapIndexedTo(ArrayList(chapter.blocks.size)) { block, it ->
                        Place.Document(chapter.index, block, it.plainText())
                    }
                }
                if (chapter.notes.isEmpty()) continue
                val firstReference = arrayOfNulls<NoteReference>(chapter.notes.size)
                references[chapter.index]?.values?.forEach { entry ->
                    val start = entry.target.start.coerceAtLeast(0)
                    val end = maxOf(entry.target.end, entry.target.start + 1).coerceAtMost(chapter.notes.size)
                    for (block in start until end) {
                        if (firstReference[block] == null) firstReference[block] = entry
                    }
                }
                chapter.notes.forEachIndexed { block, it ->
                    val reference = firstReference[block]
                    val note = reference?.target ?: BlockRange(chapter.index, block, block + 1, Stream.NOTES)
                    val place = Place.Note(chapter.index, block, it.plainText(), note, reference?.position)
                    val after = reference?.streamIndex ?: last
                    if (after >= 0) notesAfter.getOrPut(after) { ArrayList() } += place
                    else documents.getOrPut(chapter.index) { ArrayList() } += place
                }
            }
        }

        /** What document [chapter] is called: its entry in the table of contents, its own title, or the book's. */
        fun title(chapter: Int): String {
            val book = stream.book
            fun inToc(entries: List<TocEntry>): String? {
                for (entry in entries) {
                    if (entry.target?.chapter == chapter && entry.title.isNotBlank()) return entry.title.trim()
                    inToc(entry.children)?.let { return it }
                }
                return null
            }
            return inToc(book.toc) ?: book.chapters[chapter].title?.takeIf { it.isNotBlank() } ?: book.metadata.title
        }

        private fun Block.spans(): List<Span> = when (this) {
            is Paragraph -> text.spans
            is Heading -> text.spans
            is Preformatted -> text.spans
            is Table -> rows.flatMap { row -> row.cells.flatMap { it.text.spans } }
            is Image, is SceneBreak, is Fallback, is Formula -> emptyList()
        }
    }

    private companion object {
        const val BREAK = '\n'

        fun isIdentity(sources: IntList, length: Int): Boolean {
            if (sources.size != length) return false
            for (i in 0 until sources.size) if (sources[i] != i) return false
            return true
        }
    }
}

/**
 * A query, folded, and where in folded text it matches: where a word starts, when the query
 * starts with a letter or digit of a script written with spaces.
 */
class Pattern(query: String) {
    private val folded = Folding.fold(query)
    private val atWordStart = folded.isNotEmpty() && folded.codePointAt(0).let { Character.isLetterOrDigit(it) && !TextStats.isUnspaced(it) }

    val isEmpty get() = folded.isEmpty()

    /** How many folded characters a match has. */
    internal val length get() = folded.length

    /** Where the next match in folded [text] starts, from [from] on, or -1. */
    internal fun next(text: String, from: Int): Int {
        var at = text.indexOf(folded, from)
        while (at >= 0 && atWordStart && !startsWord(text, at)) at = text.indexOf(folded, at + 1)
        return at
    }

    /** Every match in [text], which isn't folded, as ranges of its characters. */
    fun findIn(text: String): List<IntRange> {
        if (isEmpty) return emptyList()
        val sources = IntList(text.length)
        val out = StringBuilder(text.length)
        Folding.fold(text, out, sources)
        val folded = out.toString()
        val found = ArrayList<IntRange>()
        var at = next(folded, 0)
        while (at >= 0) {
            found += sources[at] until Folding.endAfter(text, sources[at + length - 1])
            at = next(folded, at + length)
        }
        return found
    }

    private fun startsWord(text: String, at: Int): Boolean {
        if (at == 0) return true
        val before = text.codePointBefore(at)
        return TextStats.isUnspaced(before) || !Character.isLetterOrDigit(before) && !isMark(before)
    }

    /** A mark belongs to the word of the letter before it, like the vowel signs of Indic scripts. */
    private fun isMark(codePoint: Int) = when (Character.getType(codePoint).toByte()) {
        Character.NON_SPACING_MARK, Character.COMBINING_SPACING_MARK, Character.ENCLOSING_MARK -> true
        else -> false
    }
}
