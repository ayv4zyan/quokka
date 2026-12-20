package app.quokka.engine.epub

import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser

/**
 * Parses any EPUB document. The XML parser handles both XHTML (self-closing tags such as
 * `<a id="x"/>`) and sloppy HTML: the converter treats every block element as a boundary, so
 * wrongly nested or unclosed tags don't change the result.
 */
internal fun parseDocument(bytes: ByteArray): Document {
    val document = Jsoup.parse(bytes.inputStream(), null, "", Parser.xmlParser())
    document.outputSettings().prettyPrint(false)
    return document
}

/** Tag name without a namespace prefix, lowercase. */
internal val Element.localName: String
    get() = tagName().substringAfter(':').lowercase()

internal fun Element.childrenNamed(name: String): List<Element> = children().filter { it.localName == name }

internal fun Element.firstChildNamed(name: String): Element? = children().firstOrNull { it.localName == name }

/** All descendants (including this element) with the given local name, in document order. */
internal fun Element.descendantsNamed(name: String): List<Element> = getAllElements().filter { it.localName == name }

/** Attribute value by local name, ignoring any namespace prefix (`opf:role`, `xml:lang`). */
internal fun Element.attrLocal(name: String): String? {
    if (attributesSize() == 0) return null
    if (hasAttr(name)) return attr(name)
    return attributes().firstOrNull { it.key.substringAfter(':').equals(name, ignoreCase = true) }?.value
}

/** EPUB structural semantics from `epub:type` and ARIA `role="doc-..."`. */
internal fun Element.semantics(): Set<String> {
    if (attributesSize() == 0) return emptySet()
    val types = mutableSetOf<String>()
    attributes().filter { it.key.endsWith(":type") }
        .forEach { attr -> attr.value.split(' ', '\t', '\n').filter { it.isNotBlank() }.forEach { types += it.substringAfter(':').lowercase() } }
    attr("role").split(' ').filter { it.startsWith("doc-") }.forEach { types += it.removePrefix("doc-") }
    return types
}
