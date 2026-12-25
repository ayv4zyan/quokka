package app.quokka.engine.epub

import app.quokka.engine.model.Author
import app.quokka.engine.model.BookMetadata
import app.quokka.engine.model.Series
import app.quokka.engine.model.TextDirection
import org.jsoup.Jsoup
import org.jsoup.nodes.Element

/** The OPF package document: what the book is and in which order its documents are read. */
internal class PackageDocument(
    val path: String,
    val metadata: BookMetadata,
    val manifest: Map<String, ManifestItem>,
    val spine: List<SpineItem>,
    /** Manifest item of the EPUB 3 navigation document. */
    val navItem: ManifestItem?,
    /** Manifest item of the EPUB 2 NCX. */
    val ncxItem: ManifestItem?,
    val fixedLayout: Boolean,
) {
    companion object {
        fun read(archive: EpubArchive): PackageDocument {
            val opfPath = findPackagePath(archive)
            val bytes = archive.read(opfPath) ?: throw EpubException.NotAnEpub("Missing package document $opfPath")
            return parse(archive, opfPath, bytes)
        }

        private fun findPackagePath(archive: EpubArchive): String {
            archive.readOptional("META-INF/container.xml")?.let { bytes ->
                val container = parseDocument(bytes)
                val rootfiles = container.descendantsNamed("rootfile")
                val preferred = rootfiles.firstOrNull { it.attr("media-type") == "application/oebps-package+xml" } ?: rootfiles.firstOrNull()
                preferred?.attr("full-path")?.takeIf { it.isNotBlank() }?.let { path ->
                    archive.resolve(path)?.let { return it }
                }
            }
            return archive.paths.filter { it.endsWith(".opf", ignoreCase = true) }.minByOrNull { it.count { c -> c == '/' } }
                ?: throw EpubException.NotAnEpub("No package document")
        }

        private fun parse(archive: EpubArchive, opfPath: String, bytes: ByteArray): PackageDocument {
            val document = parseDocument(bytes)
            val root = document.descendantsNamed("package").firstOrNull() ?: throw EpubException.NotAnEpub("Invalid package document")
            val metadataElement = root.descendantsNamed("metadata").firstOrNull()

            val manifest = LinkedHashMap<String, ManifestItem>()
            root.descendantsNamed("manifest").firstOrNull()?.childrenNamed("item")?.forEach { item ->
                val id = item.attr("id")
                val href = item.attr("href")
                if (id.isEmpty() || href.isEmpty()) return@forEach
                val resolved = EpubArchive.resolveHref(opfPath, href)?.first ?: return@forEach
                manifest[id] = ManifestItem(
                    id = id,
                    path = archive.resolve(resolved) ?: resolved,
                    mediaType = item.attr("media-type").lowercase().trim(),
                    properties = item.attr("properties").split(' ').filter { it.isNotBlank() }.toSet(),
                    fallback = item.attr("fallback").takeIf { it.isNotBlank() },
                )
            }

            val spineElement = root.descendantsNamed("spine").firstOrNull()
            val metas = metadataElement?.childrenNamed("meta").orEmpty()
            val globalLayout = metas.firstOrNull { it.attr("property") == "rendition:layout" }?.text()?.trim()

            val spine = spineElement?.childrenNamed("itemref").orEmpty().mapNotNull { ref ->
                val item = manifest[ref.attr("idref")] ?: return@mapNotNull null
                val properties = ref.attr("properties").split(' ').toSet()
                val layout = when {
                    "rendition:layout-pre-paginated" in properties -> "pre-paginated"
                    "rendition:layout-reflowable" in properties -> "reflowable"
                    else -> globalLayout ?: "reflowable"
                }
                SpineItem(item, linear = ref.attr("linear").trim().lowercase() != "no", fixedLayout = layout == "pre-paginated")
            }

            val ncxItem = spineElement?.attr("toc")?.takeIf { it.isNotBlank() }?.let { manifest[it] }
                ?: manifest.values.firstOrNull { it.mediaType == "application/x-dtbncx+xml" }
            val navItem = manifest.values.firstOrNull { "nav" in it.properties }

            val linearItems = spine.filter { it.linear }.ifEmpty { spine }
            val fixedLayout = linearItems.isNotEmpty() && linearItems.count { it.fixedLayout } * 2 > linearItems.size ||
                appleFixedLayout(archive)

            val direction = when (spineElement?.attr("page-progression-direction")?.lowercase()) {
                "rtl" -> TextDirection.RTL
                "ltr" -> TextDirection.LTR
                else -> TextDirection.AUTO
            }

            val metadata = readMetadata(root, metadataElement, manifest, archive, opfPath, direction)
            return PackageDocument(opfPath, metadata, manifest, spine, navItem, ncxItem, fixedLayout)
        }

        private fun appleFixedLayout(archive: EpubArchive): Boolean {
            val bytes = archive.readOptional("META-INF/com.apple.ibooks.display-options.xml") ?: return false
            return parseDocument(bytes).descendantsNamed("option").any {
                it.attr("name") == "fixed-layout" && it.text().trim().equals("true", ignoreCase = true)
            }
        }

        private fun readMetadata(
            root: Element,
            metadata: Element?,
            manifest: Map<String, ManifestItem>,
            archive: EpubArchive,
            opfPath: String,
            direction: TextDirection,
        ): BookMetadata {
            if (metadata == null) return BookMetadata(title = "", direction = direction)
            val metas = metadata.descendantsNamed("meta")

            /** EPUB 3 refinements: `<meta refines="#id" property="...">value</meta>`. */
            fun refinement(id: String, property: String): String? = metas.firstOrNull {
                it.attr("refines") == "#$id" && it.attr("property") == property
            }?.text()?.trim()?.takeIf { it.isNotEmpty() }

            fun named(name: String): String? = metas.firstOrNull { it.attr("name") == name }?.attr("content")?.trim()?.takeIf { it.isNotEmpty() }

            // Descendants, not children: old OEB packages wrap Dublin Core in <dc-metadata>.
            val dc = { name: String -> metadata.getAllElements().filter { it.localName == name } }

            val titles = dc("title").filter { it.text().isNotBlank() }
            val title = (titles.firstOrNull { it.id().isNotEmpty() && refinement(it.id(), "title-type") == "main" } ?: titles.firstOrNull())
                ?.text()?.trim().orEmpty()

            val creators = dc("creator").filter { it.text().isNotBlank() }.map { creator ->
                val role = creator.attrLocal("role")?.takeIf { it.isNotBlank() }
                    ?: creator.id().takeIf { it.isNotEmpty() }?.let { refinement(it, "role") }
                val sortName = creator.attrLocal("file-as")?.takeIf { it.isNotBlank() }
                    ?: creator.id().takeIf { it.isNotEmpty() }?.let { refinement(it, "file-as") }
                Triple(creator.text().trim(), role?.trim()?.lowercase(), sortName?.trim())
            }
            val authors = (creators.filter { it.second == null || it.second == "aut" }.ifEmpty { creators })
                .map { Author(it.first, it.third) }
                .distinctBy { it.name }

            val uniqueId = root.attr("unique-identifier")
            val identifiers = dc("identifier")
            val identifier = (identifiers.firstOrNull { it.id() == uniqueId && uniqueId.isNotEmpty() } ?: identifiers.firstOrNull())
                ?.text()?.trim()?.takeIf { it.isNotEmpty() }

            val description = dc("description").firstOrNull()?.let { element ->
                // Descriptions are often escaped HTML; keep the words, drop the markup.
                val raw = element.wholeText().ifBlank { element.html() }
                Jsoup.parse(raw).text().trim().takeIf { it.isNotEmpty() }
            }

            val series = metas.firstOrNull { it.attr("property") == "belongs-to-collection" && it.text().isNotBlank() }?.let { collection ->
                val id = collection.id()
                val type = if (id.isNotEmpty()) refinement(id, "collection-type") else null
                if (type != null && type != "series") null
                else Series(collection.text().trim(), if (id.isNotEmpty()) refinement(id, "group-position") else null)
            } ?: named("calibre:series")?.let { Series(it, named("calibre:series_index")?.removeSuffix(".0")) }

            return BookMetadata(
                title = title,
                authors = authors,
                language = dc("language").firstOrNull()?.text()?.trim()?.takeIf { it.isNotEmpty() && it.lowercase() != "und" },
                identifier = identifier,
                publisher = dc("publisher").firstOrNull()?.text()?.trim()?.takeIf { it.isNotEmpty() },
                published = dc("date").firstOrNull()?.text()?.trim()?.takeIf { it.isNotEmpty() },
                description = description,
                series = series,
                coverImage = findCover(metas, root, manifest, archive, opfPath),
                direction = direction,
            )
        }

        private fun findCover(
            metas: List<Element>,
            root: Element,
            manifest: Map<String, ManifestItem>,
            archive: EpubArchive,
            opfPath: String,
        ): String? {
            val images = manifest.values.filter { it.isImage }
            images.firstOrNull { "cover-image" in it.properties }?.let { return it.path }

            metas.firstOrNull { it.attr("name") == "cover" }?.attr("content")?.let { content ->
                manifest[content]?.takeIf { it.isImage }?.let { return it.path }
                // Some books put the path instead of the id.
                EpubArchive.resolveHref(opfPath, content)?.first?.let { path -> images.firstOrNull { it.path == path }?.let { return it.path } }
            }

            // EPUB 2 guide: the cover page's first image.
            root.descendantsNamed("reference").firstOrNull { it.attr("type").equals("cover", ignoreCase = true) }?.let { reference ->
                val (page, _) = EpubArchive.resolveHref(opfPath, reference.attr("href")) ?: return@let
                val bytes = archive.readOptional(page) ?: return@let
                val document = parseDocument(bytes)
                val src = document.getAllElements().firstNotNullOfOrNull { element ->
                    when (element.localName) {
                        "img" -> element.attr("src")
                        "image" -> element.attrLocal("href")
                        else -> null
                    }?.takeIf { it.isNotBlank() }
                }
                src?.let { EpubArchive.resolveHref(page, it)?.first }?.let { path -> archive.resolve(path)?.let { return it } }
            }

            return images.firstOrNull { it.id.contains("cover", ignoreCase = true) || it.path.substringAfterLast('/').contains("cover", ignoreCase = true) }?.path
        }
    }
}

internal data class ManifestItem(
    val id: String,
    val path: String,
    val mediaType: String,
    val properties: Set<String>,
    val fallback: String?,
) {
    val isImage get() = mediaType.startsWith("image/")
    val isDocument get() = mediaType == "application/xhtml+xml" || mediaType == "text/html" || mediaType == "application/xml" ||
        (mediaType.isEmpty() || mediaType == "application/octet-stream") && path.substringAfterLast('.').lowercase() in setOf("xhtml", "html", "htm", "xml")
}

internal data class SpineItem(val item: ManifestItem, val linear: Boolean, val fixedLayout: Boolean)
