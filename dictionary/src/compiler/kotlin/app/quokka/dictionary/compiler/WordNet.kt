package app.quokka.dictionary.compiler

import app.quokka.dictionary.PartOfSpeech
import java.io.InputStream
import javax.xml.stream.XMLInputFactory
import javax.xml.stream.XMLStreamConstants.END_ELEMENT
import javax.xml.stream.XMLStreamConstants.START_ELEMENT
import javax.xml.stream.XMLStreamReader

/** A WN-LMF lexical entry: one written form in one part of speech, its senses in frequency order and its irregular forms. */
internal class LexicalEntry(
    val writtenForm: String,
    val partOfSpeech: PartOfSpeech,
    val synsets: List<String>,
    val forms: List<String>,
    val derivations: List<String>,
)

/** A WN-LMF synset. [members] are lexical entry ids, in WordNet's order. */
internal class Synset(
    val definition: String,
    val examples: List<String>,
    val members: List<String>,
    val parents: List<String>,
    val topics: List<String>,
    val lexfile: String,
)

internal class SenseLabel(val headword: String, val part: PartOfSpeech, val synset: String)

/** A WordNet as read from WN-LMF XML, keyed by id, in file order. */
internal class WordNet(val entries: Map<String, LexicalEntry>, val synsets: Map<String, Synset>, val labels: Map<String, SenseLabel>)

internal fun readWordNet(input: InputStream): WordNet {
    val factory = XMLInputFactory.newFactory().apply {
        setProperty(XMLInputFactory.SUPPORT_DTD, false)
        setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false)
    }
    val reader = factory.createXMLStreamReader(input, "UTF-8")
    val entries = LinkedHashMap<String, LexicalEntry>()
    val synsets = LinkedHashMap<String, Synset>()
    val labels = HashMap<String, SenseLabel>()
    while (reader.hasNext()) {
        if (reader.next() != START_ELEMENT) continue
        when (reader.localName) {
            "LexicalEntry" -> entries[reader.attribute("id")] = reader.lexicalEntry(labels)
            "Synset" -> synsets[reader.attribute("id")] = reader.synset()
        }
    }
    return WordNet(entries, synsets, labels)
}

private fun XMLStreamReader.lexicalEntry(labels: MutableMap<String, SenseLabel>): LexicalEntry {
    val id = attribute("id")
    var lemma: Pair<String, PartOfSpeech>? = null
    val synsets = ArrayList<String>()
    val forms = ArrayList<String>()
    val derivations = ArrayList<String>()
    while (true) {
        when (next()) {
            START_ELEMENT -> when (localName) {
                "Lemma" -> lemma = attribute("writtenForm") to partOfSpeech(attribute("partOfSpeech"), id)
                "Form" -> forms += attribute("writtenForm")
                "SenseRelation" -> if (attribute("relType") == "derivation") derivations += attribute("target")
                "Sense" -> {
                    val synset = attribute("synset")
                    synsets += synset
                    val (headword, part) = checkNotNull(lemma)
                    labels[attribute("id")] = SenseLabel(headword, part, synset)
                }
            }
            END_ELEMENT -> if (localName == "LexicalEntry") {
                val (writtenForm, partOfSpeech) = checkNotNull(lemma) { "$id has no lemma" }
                return LexicalEntry(writtenForm, partOfSpeech, synsets, forms, derivations)
            }
        }
    }
}

private fun XMLStreamReader.synset(): Synset {
    val lexfile = attribute("lexfile")
    val members = attribute("members").split(' ')
    val definitions = ArrayList<String>()
    val examples = ArrayList<String>()
    val parents = ArrayList<String>()
    val topics = ArrayList<String>()
    while (true) {
        when (next()) {
            START_ELEMENT -> when (localName) {
                "SynsetRelation" -> when (attribute("relType")) {
                    "hypernym" -> parents += attribute("target")
                    "domain_topic" -> topics += attribute("target")
                }
                "Definition" -> definitions += elementText.trim()
                "Example" -> examples += elementText.trim()
            }
            END_ELEMENT -> if (localName == "Synset") return Synset(definitions.joinToString("; "), examples, members, parents, topics, lexfile)
        }
    }
}

/** WN-LMF codes. "s" is an adjective satellite, which a reader knows as an adjective. */
private fun partOfSpeech(code: String, id: String): PartOfSpeech = when (code) {
    "n" -> PartOfSpeech.NOUN
    "v" -> PartOfSpeech.VERB
    "a", "s" -> PartOfSpeech.ADJECTIVE
    "r" -> PartOfSpeech.ADVERB
    else -> error("$id has part of speech \"$code\", which the dictionary doesn't support")
}

private fun XMLStreamReader.attribute(name: String): String =
    checkNotNull(getAttributeValue(null, name)) { "<$localName> at line ${location.lineNumber} has no $name" }
