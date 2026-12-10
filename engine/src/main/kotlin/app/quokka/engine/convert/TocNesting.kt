package app.quokka.engine.convert

import app.quokka.engine.model.Chapter
import app.quokka.engine.model.Heading
import app.quokka.engine.model.Image
import app.quokka.engine.model.SceneBreak
import app.quokka.engine.model.Stream
import app.quokka.engine.model.TocEntry

/**
 * Recovers the parts of a flat table of contents. Project Gutenberg's War and Peace lists "BOOK ONE:
 * 1805", "CHAPTER I", ..., "BOOK TWO: 1805", "CHAPTER I", ... as siblings, so its seventeen
 * "CHAPTER I"s can't be told apart.
 *
 * The rule is strict, so it never nests wrongly. Among siblings, it applies only when titles of
 * exactly one numbered kind ("CHAPTER I", "CHAPTER II": a title ending in a number) restart, which
 * shows as the same title repeating. Each run of that kind then goes under the entry just before
 * it, which must only introduce the run: it has no children of its own, and between it and the
 * run's first entry the book has only headings, pictures and breaks. If any run fails that, the
 * siblings stay as they are. Entries before the first such parent, and entries after a run that
 * aren't of its kind, stay where they are.
 */
internal object TocNesting {
    fun nest(entries: List<TocEntry>, chapters: List<Chapter>): List<TocEntry> {
        val siblings = entries.map { it.copy(children = nest(it.children, chapters)) }
        val kinds = siblings.map { kind(it.title) }
        val repeating = siblings.indices.groupBy { siblings[it].title.lowercase() }
            .values.filter { it.size > 1 }.mapNotNull { kinds[it.first()] }.distinct()
        val kind = repeating.singleOrNull() ?: return siblings

        val nested = mutableListOf<TocEntry>()
        var i = 0
        while (i < siblings.size) {
            if (kinds[i] == kind) return siblings
            if (kinds.getOrNull(i + 1) != kind) {
                nested += siblings[i]
                i++
                continue
            }
            var end = i + 1
            while (end < siblings.size && kinds[end] == kind) end++
            val parent = siblings[i]
            if (parent.children.isNotEmpty() || !introduces(parent, siblings[i + 1], chapters)) return siblings
            nested += parent.copy(children = siblings.subList(i + 1, end))
            i = end
        }
        return nested
    }

    private val numbered = Regex("""^(.*?)\s*\b([0-9]+|[ivxlcdm]+)\.?$""")
    private val roman = Regex("^m{0,4}(cm|cd|d?c{0,3})(xc|xl|l?x{0,3})(ix|iv|v?i{0,3})$")

    /** The title without its closing number, as "chapter" for "CHAPTER IV."; null if it ends in no number. */
    private fun kind(title: String): String? {
        val match = numbered.find(title.lowercase()) ?: return null
        val number = match.groupValues[2]
        return match.groupValues[1].takeIf { number[0].isDigit() || roman.matches(number) }
    }

    /** Whether the book has only headings, pictures and breaks from [parent] to [child]. */
    private fun introduces(parent: TocEntry, child: TocEntry, chapters: List<Chapter>): Boolean {
        val from = parent.target?.takeIf { it.stream == Stream.MAIN } ?: return false
        val to = child.target?.takeIf { it.stream == Stream.MAIN } ?: return false
        if (to.chapter < from.chapter || to.chapter == from.chapter && to.start <= from.start) return false
        return (from.chapter..to.chapter).all { index ->
            val blocks = chapters[index].blocks
            val start = if (index == from.chapter) from.start else 0
            val end = if (index == to.chapter) to.start else blocks.size
            blocks.subList(start, end).all { it is Heading || it is Image || it is SceneBreak }
        }
    }
}
