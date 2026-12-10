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
 */
class Contents(private val stream: ReadingStream) {
    /**
     * [start] and [end] are stream indexes; [end] is exclusive. [parent] is the title of the entry
     * that encloses this section's entry, as "BOOK ONE: 1805" for its "CHAPTER I"; null at the top.
     */
    class Section(val title: String, val parent: String?, val start: Int, val end: Int)

    val sections: List<Section>

    private class Start(val title: String, val parent: String?, val index: Int)

    init {
        val starts = ArrayList<Start>()
        fun walk(entries: List<TocEntry>, parent: String?) {
            for (entry in entries) {
                val target = entry.target
                val index = if (target == null || target.stream != Stream.MAIN) null else stream.indexOf(target.chapter, target.start)
                val title = entry.title.trim()
                if (index != null && title.isNotEmpty()) starts += Start(title, parent, index)
                walk(entry.children, title.ifEmpty { null })
            }
        }
        walk(stream.book.toc, null)
        // Reading order; of entries that start at the same block, the last one listed, which is the most specific.
        val ordered = starts.sortedBy { it.index }.asReversed().distinctBy { it.index }.asReversed()
        val named = if (ordered.firstOrNull()?.index == 0) ordered else listOf(Start(stream.book.metadata.title, null, 0)) + ordered
        sections = named.mapIndexed { i, start -> Section(start.title, start.parent, start.index, named.getOrNull(i + 1)?.index ?: stream.size) }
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
}
