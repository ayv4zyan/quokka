package app.quokka.dictionary.compiler

import java.nio.file.Path
import java.util.zip.ZipFile
import javax.xml.stream.XMLInputFactory
import javax.xml.stream.XMLStreamConstants.END_ELEMENT
import javax.xml.stream.XMLStreamConstants.START_ELEMENT

private class Label(val start: Int, val word: String, val sense: String)
internal class Example(val sentence: String, val start: Int, val word: String, val sense: String, val verbOnly: Boolean)

internal enum class Corpus { TRAIN, FICTION, VERBS }

/** Reserve entire documents, never individual sentences. Keep the verb-only books separate. */
internal fun readSemCor(
    path: Path,
    corpus: Corpus,
    paragraphs: Boolean = false,
    observe: ((String, String, String?) -> Unit)? = null,
    consume: (Example) -> Unit,
) {
    val sentenceEnds = setOf('.', '!', '?', '…')
    val unit = if (paragraphs) "p" else "s"
    val heldOut = Regex("br-[klmnpr][0-9][02468]\\.xml")
    val verbHoldout = Regex("br-[a-z][0-9][05]\\.xml")
    val factory = XMLInputFactory.newFactory().apply {
        setProperty(XMLInputFactory.SUPPORT_DTD, false)
        setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false)
    }
    ZipFile(path.toFile()).use { zip ->
        for (file in zip.entries()) {
            if (!file.name.endsWith(".xml")) continue
            val name = file.name.substringAfterLast('/')
            val verbOnly = "/brownv/" in file.name
            val split = when {
                verbOnly -> if (verbHoldout.matches(name)) Corpus.VERBS else Corpus.TRAIN
                heldOut.matches(name) -> Corpus.FICTION
                else -> Corpus.TRAIN
            }
            if (split != corpus) continue
            zip.getInputStream(file).use { input ->
                val reader = factory.createXMLStreamReader(input)
                val text = StringBuilder()
                val labels = mutableListOf<Label>()
                while (reader.hasNext()) {
                    when (reader.next()) {
                        START_ELEMENT -> if (reader.localName == "wf" || reader.localName == "punc") {
                            val lemma = reader.getAttributeValue(null, "lemma")
                            val key = reader.getAttributeValue(null, "lexsn")
                            val tag = reader.getAttributeValue(null, "pos")
                            val word = reader.elementText
                            if (observe != null && tag != null && word.all { it.isLetter() }) observe(word, tag, key)
                            if (text.isNotEmpty()) text.append(' ')
                            if (lemma != null && key != null && ';' !in key && word.all { it.isLetter() }) {
                                labels += Label(text.length, word, "oewn-${lemma}__${key.replace(':', '.')}")
                            }
                            text.append(word.replace('_', ' '))
                        }
                        END_ELEMENT -> if (paragraphs && reader.localName == "s" && text.lastOrNull() !in sentenceEnds) {
                            // Never merge unfinished dialogue with the next sentence.
                            text.append(';')
                        } else if (reader.localName == unit) {
                            val sentence = text.toString()
                            for (label in labels) consume(Example(sentence, label.start, label.word, label.sense, verbOnly))
                            text.clear()
                            labels.clear()
                        }
                    }
                }
                reader.close()
            }
        }
    }
}

internal fun corpusPassages(corpus: Path): Set<String> {
    // Some dictionary examples quote the books. Exclude matching passages from
    // every split, using text alone. Only TRAIN contributes observations below.
    val passages = HashSet<String>()
    for (split in Corpus.entries) {
        var last: String? = null
        readSemCor(corpus, split) {
            if (it.sentence !== last) passages.add(passageKey(it.sentence))
            last = it.sentence
        }
    }
    return passages
}
