package app.quokka.engine.position

import app.quokka.engine.model.Stream
import app.quokka.engine.model.TocEntry

/**
 * The table of contents laid over the reading stream, as the reader meets it: a run of sections
 * in reading order, each from where its entry points to where the next one starts. Every block
 * of the stream belongs to exactly one section.
 *
 * Nesting is flattened, so the section is always the most specific entry that has begun. When the
 * book starts before its first entry (a cover, a title page), that stretch is a section named
 * after the book; a book without a usable table of contents is one section.
 */
class Contents(private val stream: ReadingStream) {
    /** [start] and [end] are stream indexes; [end] is exclusive. */
    class Section(val title: String, val start: Int, val end: Int)

    val sections: List<Section>

    init {
        val starts = ArrayList<Pair<String, Int>>()
        fun walk(entries: List<TocEntry>) {
            for (entry in entries) {
                val target = entry.target
                val index = if (target == null || target.stream != Stream.MAIN) null else stream.indexOf(target.chapter, target.start)
                if (index != null && entry.title.isNotBlank()) starts += entry.title.trim() to index
                walk(entry.children)
            }
        }
        walk(stream.book.toc)
        // Reading order; of entries that start at the same block, the last one listed, which is the most specific.
        val ordered = starts.sortedBy { it.second }.asReversed().distinctBy { it.second }.asReversed()
        val named = if (ordered.firstOrNull()?.second == 0) ordered else listOf(stream.book.metadata.title to 0) + ordered
        sections = named.mapIndexed { i, (title, start) -> Section(title, start, named.getOrNull(i + 1)?.second ?: stream.size) }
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
