package app.quokka.engine.epub

import org.jsoup.nodes.Element

/** A table-of-contents entry as the book declares it, before it is resolved to blocks. */
internal data class RawTocEntry(
    val title: String,
    val path: String?,
    val fragment: String?,
    val children: List<RawTocEntry>,
)

/** Reads the table of contents: the EPUB 3 nav document first, then the EPUB 2 NCX. */
internal object NavigationDocument {
    fun read(archive: EpubArchive, pkg: PackageDocument): List<RawTocEntry> {
        pkg.navItem?.let { item ->
            val entries = archive.readOptional(item.path)?.let { readNav(item.path, it) }.orEmpty()
            if (entries.isNotEmpty()) return entries
        }
        pkg.ncxItem?.let { item ->
            val entries = archive.readOptional(item.path)?.let { readNcx(item.path, it) }.orEmpty()
            if (entries.isNotEmpty()) return entries
        }
        return emptyList()
    }

    private fun readNav(path: String, bytes: ByteArray): List<RawTocEntry> {
        val document = parseDocument(bytes)
        val navs = document.descendantsNamed("nav")
        val toc = navs.firstOrNull { "toc" in it.semantics() } ?: navs.firstOrNull() ?: return emptyList()
        val list = toc.children().firstOrNull { it.localName == "ol" || it.localName == "ul" }
            ?: toc.descendantsNamed("ol").firstOrNull()
            ?: return emptyList()
        return readNavList(path, list)
    }

    private fun readNavList(path: String, list: Element): List<RawTocEntry> = list.childrenNamed("li").mapNotNull { item ->
        val label = item.children().firstOrNull { it.localName == "a" || it.localName == "span" }
        val nested = item.children().firstOrNull { it.localName == "ol" || it.localName == "ul" }
        val children = nested?.let { readNavList(path, it) }.orEmpty()
        val title = label?.text()?.trim().orEmpty()
        val target = label?.takeIf { it.localName == "a" }?.attr("href")?.let { EpubArchive.resolveHref(path, it) }
        if (title.isEmpty() && target == null && children.isEmpty()) null
        else RawTocEntry(title, target?.first, target?.second, children)
    }

    private fun readNcx(path: String, bytes: ByteArray): List<RawTocEntry> {
        val document = parseDocument(bytes)
        val navMap = document.descendantsNamed("navmap").firstOrNull() ?: return emptyList()
        return readNavPoints(path, navMap)
    }

    private fun readNavPoints(path: String, parent: Element): List<RawTocEntry> = parent.childrenNamed("navpoint").map { point ->
        val title = point.firstChildNamed("navlabel")?.text()?.trim().orEmpty()
        val src = point.firstChildNamed("content")?.attr("src")
        val target = src?.let { EpubArchive.resolveHref(path, it) }
        RawTocEntry(title, target?.first, target?.second, readNavPoints(path, point))
    }
}
