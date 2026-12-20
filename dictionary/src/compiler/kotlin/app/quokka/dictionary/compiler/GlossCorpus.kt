package app.quokka.dictionary.compiler

import app.quokka.dictionary.WordContext
import java.nio.file.Path
import java.util.zip.ZipFile
import javax.xml.stream.XMLInputFactory
import javax.xml.stream.XMLStreamConstants.CHARACTERS
import javax.xml.stream.XMLStreamConstants.END_ELEMENT
import javax.xml.stream.XMLStreamConstants.START_ELEMENT
import javax.xml.stream.XMLStreamReader

internal fun passageKey(text: String) = WordContext.words(text).joinToString(" ")

/** The Princeton WordNet Gloss Corpus includes three renderings of each gloss.
 * Read only tagged definitions and examples. Collocations provide surrounding
 * text but their sense belongs to the whole phrase, never to a single token. */
internal fun readGlosses(
    archives: List<Path>,
    excluded: Set<String>,
    consume: (String, Int, String, String) -> Unit,
): Int {
    var duplicates = 0
    val factory = XMLInputFactory.newFactory().apply {
        setProperty(XMLInputFactory.SUPPORT_DTD, false)
        setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false)
    }
    for (archive in archives) {
        ZipFile(archive.toFile()).use { zip ->
            val file = zip.entries().asSequence().single { it.name.endsWith(".xml") }
            zip.getInputStream(file).buffered().use { input ->
                val xml = factory.createXMLStreamReader(input)
                try {
                    while (xml.hasNext()) {
                        if (xml.next() == START_ELEMENT && xml.localName == "gloss" && xml.getAttributeValue(null, "desc") == "wsd") {
                            xml.readTaggedGloss { passage, labels ->
                                if (passageKey(passage) in excluded) {
                                    duplicates++
                                } else {
                                    for (label in labels) consume(passage, label.start, label.word, label.key)
                                }
                            }
                        }
                    }
                } finally {
                    xml.close()
                }
            }
        }
    }
    return duplicates
}

private class TaggedWord(val start: Int, val word: String, val key: String)

private fun XMLStreamReader.readTaggedGloss(consume: (String, List<TaggedWord>) -> Unit) {
    val text = StringBuilder()
    val labels = mutableListOf<TaggedWord>()
    while (hasNext()) {
        when (next()) {
            START_ELEMENT -> if (localName == "wf" || localName == "cf") {
                val token = localName
                val manual = token == "wf" && getAttributeValue(null, "tag") == "man"
                val surface = StringBuilder()
                var key: String? = null
                var senses = 0
                while (hasNext()) {
                    when (next()) {
                        START_ELEMENT -> if (manual && localName == "id") {
                            senses++
                            key = getAttributeValue(null, "sk")
                        }
                        CHARACTERS -> if (!isWhiteSpace) surface.append(getText())
                        END_ELEMENT -> if (localName == token) break
                    }
                }
                val word = surface.toString().trim()
                if (word.isEmpty()) continue
                if (text.isNotEmpty()) text.append(' ')
                if (senses == 1 && key != null && word.all(Char::isLetter)) {
                    labels.add(TaggedWord(text.length, word, "oewn-" + key.replace("%", "__").replace(':', '.')))
                }
                text.append(word)
            }
            END_ELEMENT -> when (localName) {
                "def", "ex" -> {
                    if (labels.isNotEmpty()) consume(text.toString(), labels)
                    labels.clear()
                    text.clear()
                }
                "gloss" -> return
            }
        }
    }
}
