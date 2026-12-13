package app.quokka.engine.position

import app.quokka.engine.model.Stream
import app.quokka.engine.model.TocEntry

/**
 * The table of contents laid over the reading stream, as the reader meets it: a run of sections
 * in reading order, each from where its entry points to where the next one starts. Every block
 * of the stream belongs to exactly one section.
 *
 * Nesting is flattened, so the section is always the most specific entry that has begun; its
 * [Section.parent] keeps the title of the entry that encloses it. When the book starts before its
 * first entry (a cover, a title page), that stretch is a section named after the book; a book
 * without a usable table of contents is one section.
 *
 * The [outline] keeps the nesting, for the contents sheet.
 */
class Contents(private val stream: ReadingStream) {
    /**
     * [start] and [end] are stream indexes; [end] is exclusive. [parent] is the title of the entry
     * that encloses this section's entry, as "BOOK ONE: 1805" for its "CHAPTER I"; null at the top.
     */
    class Section(val title: String, val parent: String?, val start: Int, val end: Int)

    /**
     * One entry of the table of contents as the reader sees it in the contents sheet. [depth] is 0
     * at the top and counts the entries above it that the reader sees, so a chapter under a part
     * without a link of its own sits at the top. [start] and [end] are stream indexes; [end] is
     * exclusive and is where the next entry at this depth or above starts, so a part spans all of
     * its chapters. [section] is the section of [sections] that [start] begins. [part] says whether
     * it is one of the book's parts, as War and Peace's "BOOK ONE: 1805": an entry at the top with
     * entries under it.
     */
    class Entry(val title: String, val depth: Int, val start: Int, val end: Int, val section: Int, val part: Boolean)

    val sections: List<Section>

    /**
     * Every entry the reader can go to, in the book's own order, nested by [Entry.depth]. Entries
     * that point nowhere in the stream, or have no title, aren't in it. When the book starts before
     * its first entry, the outline starts with the book's title, so the cover is a tap away.
     */
    val outline: List<Entry>

    /** The entry of [outline] for each section. */
    private val entries: IntArray

    private class Start(val title: String, val parent: String?, val depth: Int, val index: Int)

    init {
        val starts = ArrayList<Start>()
        fun walk(entries: List<TocEntry>, parent: String?, depth: Int) {
            for (entry in entries) {
                val target = entry.target
                val index = if (target == null || target.stream != Stream.MAIN) null else stream.indexOf(target.chapter, target.start)
                val title = entry.title.trim()
                val kept = index != null && title.isNotEmpty()
                if (kept) starts += Start(title, parent, depth, index)
                walk(entry.children, title.ifEmpty { null }, if (kept) depth + 1 else depth)
            }
        }
        walk(stream.book.toc, null, 0)
        // The book's own order, with the book's title first when it starts before its first entry.
        val listed = if (starts.any { it.index == 0 }) starts else listOf(Start(stream.book.metadata.title, null, 0, 0)) + starts
        // Reading order; of entries that start at the same block, the last one listed, which is the most specific.
        val named = listed.sortedBy { it.index }.asReversed().distinctBy { it.index }.asReversed()
        sections = named.mapIndexed { i, start -> Section(start.title, start.parent, start.index, named.getOrNull(i + 1)?.index ?: stream.size) }
        // An entry ends where the next one at its depth or above starts.
        val ends = IntArray(listed.size) { stream.size }
        val open = ArrayDeque<Int>()
        for ((i, start) in listed.withIndex()) {
            while (open.isNotEmpty() && listed[open.last()].depth >= start.depth) ends[open.removeLast()] = start.index
            open.addLast(i)
        }
        outline = listed.mapIndexed { i, start ->
            val part = start.depth == 0 && (listed.getOrNull(i + 1)?.depth ?: 0) > 0
            Entry(start.title, start.depth, start.index, ends[i].coerceAtLeast(start.index), sectionAt(start.index), part)
        }
        entries = IntArray(sections.size).also { entries -> outline.forEachIndexed { i, entry -> entries[entry.section] = i } }
    }

    /** The number of the section holding stream block [index]. */
    fun sectionAt(index: Int): Int {
        var low = 0
        var high = sections.size - 1
        while (low < high) {
            val mid = (low + high + 1) ushr 1
            if (sections[mid].start <= index) low = mid else high = mid - 1
        }
        return low
    }

    /** The entry of [outline] the reader is in while in section [section]: the most specific one that starts there. */
    fun entryOf(section: Int): Int = entries[section]
}
