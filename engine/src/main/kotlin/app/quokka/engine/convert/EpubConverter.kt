package app.quokka.engine.convert

import app.quokka.engine.epub.Drm
import app.quokka.engine.epub.EpubArchive
import app.quokka.engine.epub.EpubException
import app.quokka.engine.epub.ManifestItem
import app.quokka.engine.epub.NavigationDocument
import app.quokka.engine.epub.PackageDocument
import app.quokka.engine.epub.RawTocEntry
import app.quokka.engine.epub.localName
import app.quokka.engine.epub.parseDocument
import app.quokka.engine.model.Block
import app.quokka.engine.model.Book
import app.quokka.engine.model.BlockRange
import app.quokka.engine.model.Chapter
import app.quokka.engine.model.ExternalTarget
import app.quokka.engine.model.Fallback
import app.quokka.engine.model.Heading
import app.quokka.engine.model.Image
import app.quokka.engine.model.InlineImage
import app.quokka.engine.model.InternalTarget
import app.quokka.engine.model.Link
import app.quokka.engine.model.NoteRef
import app.quokka.engine.model.Paragraph
import app.quokka.engine.model.Preformatted
import app.quokka.engine.model.SceneBreak
import app.quokka.engine.model.Stream
import app.quokka.engine.model.StyledText
import app.quokka.engine.model.Table
import app.quokka.engine.model.TocEntry
import app.quokka.engine.text.TextStats
import org.jsoup.nodes.Document
import java.io.File
import java.io.IOException
import java.util.concurrent.CancellationException

/** Converts an EPUB file into a [Book]. This runs once, when a book is added to the library. */
object EpubConverter {
    /**
     * Version of the converted format. Raise it whenever the converter's output or the way it is
     * stored changes, so stored books are converted again.
     */
    const val FORMAT_VERSION = 7

    private const val MAX_CONVERSION_BYTES = 64L * 1024 * 1024

    @Throws(EpubException::class)
    fun convert(file: File): Book = try {
        EpubArchive(file, MAX_CONVERSION_BYTES).use { convert(it) }
    } catch (e: CancellationException) {
        throw e
    } catch (e: IOException) {
        throw EpubException.NotAnEpub("Can't read the EPUB", e)
    } catch (e: RuntimeException) {
        throw EpubException.NotAnEpub("Invalid EPUB content", e)
    } catch (e: StackOverflowError) {
        throw EpubException.NotAnEpub("EPUB content nested too deeply", e)
    }

    private fun convert(archive: EpubArchive): Book {
        Drm.detect(archive)?.let { throw EpubException.DrmProtected(it) }
        val pkg = PackageDocument.read(archive)
        if (pkg.fixedLayout) throw EpubException.FixedLayout()

        val styleSheets = HashMap<String, StyleSheet>()
        val converted = pkg.spine.mapNotNull { spineItem ->
            val item = readableItem(spineItem.item, pkg.manifest) ?: return@mapNotNull null
            val chapter = if (item.isImage) {
                ConvertedChapter(listOf(Image(item.path)), emptyList(), emptyMap(), pkg.metadata.language)
            } else {
                val bytes = archive.read(item.path) ?: return@mapNotNull null
                val document = parseDocument(bytes)
                val styles = styleSheetFor(document, item.path, archive, styleSheets).match(document)
                ChapterConverter(archive, item.path, document, styles, pkg.metadata.language).convert()
            }
            Triple(item.path, spineItem.linear, chapter)
        }

        // Empty documents (blank separator pages) are dropped; links to them land on the next chapter.
        val kept = converted.filter { it.third.blocks.isNotEmpty() }
        val dropped = converted.filter { it.third.blocks.isEmpty() }.map { it.first }.toSet()
        if (kept.isEmpty()) throw EpubException.Empty()
        val anchors = HashMap<String, BlockRange>()
        var nextKept = kept.size
        for (entry in converted.asReversed()) {
            val keptIndex = kept.indexOf(entry)
            if (keptIndex >= 0) nextKept = keptIndex
            val (path, _, chapter) = entry
            val target = nextKept.coerceAtMost(kept.size - 1)
            anchors.putIfAbsent(path, BlockRange(target, 0, 1))
            if (keptIndex >= 0) {
                for ((id, range) in chapter.anchors) anchors.putIfAbsent("$path#$id", BlockRange(keptIndex, range.start, range.end, range.stream))
            } else {
                for ((id, _) in chapter.anchors) anchors.putIfAbsent("$path#$id", BlockRange(target, 0, 1))
            }
        }

        val chapters = kept.mapIndexed { index, (path, linear, chapter) ->
            val blocks = chapter.blocks.map { resolveLinks(it, anchors) }
            val notes = chapter.notes.map { resolveLinks(it, anchors) }
            Chapter(
                index = index,
                source = path,
                linear = linear,
                blocks = blocks,
                notes = notes,
                wordCount = blocks.sumOf { TextStats.wordCount(it.plainText()) },
            )
        }

        val rawToc = NavigationDocument.read(archive, pkg)
        // A table of contents with a single entry (often just a license page) helps nobody;
        // the book's own headings do better when there are more of them.
        val declaredToc = rawToc.mapNotNull { resolveToc(it, anchors, chapters, dropped) }
        val headingToc = tocFromHeadings(chapters)
        val toc = TocNesting.nest(if (declaredToc.size <= 1 && headingToc.size > maxOf(declaredToc.size, 1)) headingToc else declaredToc.ifEmpty { headingToc }, chapters)
        val titled = chapters.map { chapter -> chapter.copy(title = chapterTitle(chapter, toc)) }

        val metadata = pkg.metadata.let { metadata ->
            if (metadata.title.isNotBlank()) metadata
            else metadata.copy(title = titled.firstNotNullOfOrNull { it.title } ?: pkg.path.substringAfterLast('/').substringBeforeLast('.'))
        }
        return Book(metadata, titled, toc)
    }

    /** Follows the manifest fallback chain to something Quokka can show. */
    private fun readableItem(item: ManifestItem, manifest: Map<String, ManifestItem>): ManifestItem? {
        var current: ManifestItem? = item
        val seen = mutableSetOf<String>()
        while (current != null && seen.add(current.id)) {
            if (current.isDocument || current.isImage) return current
            current = current.fallback?.let { manifest[it] }
        }
        return null
    }

    private fun styleSheetFor(document: Document, path: String, archive: EpubArchive, cache: MutableMap<String, StyleSheet>): StyleSheet {
        val sheets = mutableListOf<StyleSheet>()
        var order = 0
        for (element in document.getAllElements()) {
            when (element.localName) {
                "link" -> {
                    if (!element.attr("rel").contains("stylesheet", ignoreCase = true)) continue
                    if (element.attr("rel").contains("alternate", ignoreCase = true)) continue
                    val (cssPath, _) = EpubArchive.resolveHref(path, element.attr("href")) ?: continue
                    val sheet = cache.getOrPut(cssPath) {
                        archive.read(cssPath)?.let { StyleSheet.parse(it.toString(Charsets.UTF_8)) } ?: StyleSheet.EMPTY
                    }
                    sheets += sheet
                }
                "style" -> sheets += StyleSheet.parse(element.data().ifEmpty { element.wholeText() }, startOrder = 1_000_000 + order++ * 10_000)
            }
        }
        return StyleSheet.combine(sheets)
    }

    private fun resolveLinks(block: Block, anchors: Map<String, BlockRange>): Block {
        fun text(styled: StyledText): StyledText {
            if (styled.spans.none { it.style is Link }) return styled
            val spans = styled.spans.mapNotNull { span ->
                val style = span.style
                val url = ((style as? Link)?.target as? ExternalTarget)?.url ?: return@mapNotNull span
                when {
                    url.startsWith(LinkMarker.NOTE) -> resolve(url.removePrefix(LinkMarker.NOTE), anchors)?.let { span.copy(style = NoteRef(it)) }
                    url.startsWith(LinkMarker.LINK) -> resolve(url.removePrefix(LinkMarker.LINK), anchors)?.let { span.copy(style = Link(InternalTarget(it))) }
                    else -> span
                }
            }
            return styled.copy(spans = spans)
        }
        return when (block) {
            is Paragraph -> block.copy(text = text(block.text))
            is Heading -> block.copy(text = text(block.text))
            is Preformatted -> block.copy(text = text(block.text))
            is Table -> block.copy(rows = block.rows.map { row -> row.copy(cells = row.cells.map { it.copy(text = text(it.text)) }) })
            is Image, is SceneBreak, is Fallback -> block
        }
    }

    /** A missing fragment still lands at the start of its document. */
    private fun resolve(key: String, anchors: Map<String, BlockRange>): BlockRange? =
        anchors[key] ?: anchors[key.substringBefore('#')]

    /** Entries for documents that were dropped as empty disappear, unless they have children. */
    private fun resolveToc(entry: RawTocEntry, anchors: Map<String, BlockRange>, chapters: List<Chapter>, dropped: Set<String>): TocEntry? {
        val children = entry.children.mapNotNull { resolveToc(it, anchors, chapters, dropped) }
        if (entry.path in dropped && children.isEmpty()) return null
        val target = entry.path?.let { path -> resolve(if (entry.fragment.isNullOrEmpty()) path else "$path#${entry.fragment}", anchors) }
        if (target == null && children.isEmpty()) return null
        val title = entry.title.ifBlank {
            target?.let { range -> chapters.getOrNull(range.chapter)?.blocks?.firstOrNull { it is Heading }?.plainText() }.orEmpty()
        }
        if (title.isBlank()) return if (children.isEmpty()) null else TocEntry(children.first().title, target ?: children.first().target, children)
        return TocEntry(withoutCaption(oneLine(title), target, chapters), target, children)
    }

    private fun oneLine(text: String) = text.replace(StyledText.OBJECT_REPLACEMENT, ' ').replace(Regex("\\s+"), " ").trim()

    /**
     * A label made from the whole text of a heading that held an illustration repeats the
     * illustration's caption. When the label is exactly the text of the blocks it points to, and
     * those are one heading with its illustration, the heading alone names the section.
     */
    private fun withoutCaption(title: String, target: BlockRange?, chapters: List<Chapter>): String {
        if (target == null || target.stream != Stream.MAIN) return title
        val blocks = chapters[target.chapter].blocks.subList(target.start, target.end)
        val heading = blocks.singleOrNull { it is Heading } ?: return title
        val pictured = blocks.any { block -> block is Image || block is Paragraph && block.text.spans.any { it.style is InlineImage } }
        if (!pictured || oneLine(blocks.joinToString(" ") { it.plainText() }) != title) return title
        return oneLine(heading.plainText())
    }

    private fun tocFromHeadings(chapters: List<Chapter>): List<TocEntry> = chapters.filter { it.linear }.mapNotNull { chapter ->
        val index = chapter.blocks.indexOfFirst { it is Heading }
        if (index < 0) return@mapNotNull null
        TocEntry(chapter.blocks[index].plainText().replace('\n', ' ').trim(), BlockRange(chapter.index, index, index + 1))
    }

    private fun chapterTitle(chapter: Chapter, toc: List<TocEntry>): String? {
        fun find(entries: List<TocEntry>): String? {
            for (entry in entries) {
                if (entry.target?.chapter == chapter.index && entry.target.stream == Stream.MAIN) return entry.title
                find(entry.children)?.let { return it }
            }
            return null
        }
        return find(toc) ?: chapter.blocks.firstOrNull { it is Heading }?.plainText()?.replace('\n', ' ')?.trim()
    }
}
