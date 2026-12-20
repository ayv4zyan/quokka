package app.quokka.dictionary.tools

import app.quokka.dictionary.Dictionary
import app.quokka.dictionary.Ranking
import app.quokka.dictionary.WordContext
import app.quokka.dictionary.compiler.Corpus
import app.quokka.dictionary.compiler.passageKey
import app.quokka.dictionary.compiler.readGlosses
import app.quokka.dictionary.compiler.readSemCor
import app.quokka.dictionary.compiler.readWordNet
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale
import java.util.zip.GZIPInputStream
import javax.xml.stream.XMLInputFactory
import javax.xml.stream.XMLStreamConstants.END_ELEMENT
import javax.xml.stream.XMLStreamConstants.START_ELEMENT

/** External check only. The compiler has no dependency on these files or their labels. */
fun main(args: Array<String>) {
    val files = args.map(Path::of)
    val (xml, semCor, binary, passages, answers) = files
    val net = GZIPInputStream(Files.newInputStream(xml)).use(::readWordNet)
    val dictionary = FileChannel.open(binary).use { Dictionary(it.map(FileChannel.MapMode.READ_ONLY, 0, it.size())) }
    val labels = Files.readAllLines(answers).associate { line ->
        val parts = line.trim().split(Regex("""\s+"""))
        parts.first() to parts.drop(1).singleOrNull()
    }
    val excluded = hashSetOf<String>()
    var previous: String? = null
    fun remember(text: String) {
        if (previous !== text) excluded.add(passageKey(text))
        previous = text
    }
    readSemCor(semCor, Corpus.TRAIN) { remember(it.sentence) }
    readGlosses(files.drop(5), emptySet()) { text, _, _, _ -> remember(text) }
    val results = linkedMapOf<String, Counts>()
    val all = Counts()
    var seen = 0
    var overlaps = 0
    readInstances(passages) { text, targets ->
        seen += targets.size
        if (passageKey(text) in excluded) {
            overlaps += targets.size
        } else {
            for ((id, word, start) in targets) {
                if (!word.all(Char::isLetter)) continue
                val key = labels[id] ?: continue
                val sense = net.labels["oewn-" + key.replace("%", "__").replace(':', '.')] ?: continue
                val definition = net.synsets.getValue(sense.synset).definition
                val plain = dictionary.lookup(word) ?: continue
                val choices = plain.entries.flatMap { it.senses }
                if (choices.size < 2) continue
                val gold = choices.singleOrNull { it.definition == definition } ?: continue
                val context = WordContext.around(text, start, start + word.length)
                val old = dictionary.rank(plain, context, Ranking.HYBRID).entries.first()
                val lookup = checkNotNull(dictionary.lookup(word, context))
                val new = lookup.entries.first()
                for (counts in listOf(results.getOrPut(id.substringBefore('.')) { Counts() }, all)) {
                    counts.total++
                    if (old.senses.first() == gold) counts.before++
                    if (new.senses.first() == gold) counts.after++
                    if (lookup.strongMatch) {
                        counts.marked++
                        if (new.senses.first() == gold) counts.correctMarked++
                    }
                    if (gold in old.compactSenses()) counts.beforeCompact++
                    if (gold in new.compactSenses()) counts.afterCompact++
                }
            }
        }
    }
    check(seen == labels.size && results.size == 5)
    check(seen == 7_253 && overlaps == 2 && all.total == 5_634) {
        "External benchmark population changed: $seen labels, $overlaps repeated, ${all.total} eligible"
    }
    println("$seen labelled instances, $overlaps excluded for repeated training sentences")
    for ((name, counts) in results) println("$name $counts")
    println("Combined $all")
}

private class Counts {
    var total = 0
    var before = 0
    var after = 0
    var beforeCompact = 0
    var afterCompact = 0
    var marked = 0
    var correctMarked = 0

    private fun percent(count: Int, denominator: Int = total) =
        if (denominator == 0) "n/a" else String.format(Locale.ROOT, "%.2f%%", 100.0 * count / denominator)

    override fun toString() = "$total eligible, first $before to $after (${percent(before)} to ${percent(after)}), " +
        "compact $beforeCompact to $afterCompact (${percent(beforeCompact)} to ${percent(afterCompact)}), " +
        "Likely here $correctMarked/$marked (${percent(correctMarked, marked)} precision at ${percent(marked)} coverage)"
}

internal data class Instance(val id: String, val word: String, val start: Int)

internal fun readInstances(file: Path, consume: (String, List<Instance>) -> Unit) {
    val factory = XMLInputFactory.newFactory().apply {
        setProperty(XMLInputFactory.SUPPORT_DTD, false)
        setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false)
    }
    Files.newInputStream(file).use { input ->
        val xml = factory.createXMLStreamReader(input)
        val sentence = StringBuilder()
        val targets = mutableListOf<Instance>()
        try {
            while (xml.hasNext()) {
                when (xml.next()) {
                    START_ELEMENT -> if (xml.localName == "wf" || xml.localName == "instance") {
                        val id = if (xml.localName == "instance") xml.getAttributeValue(null, "id") else null
                        val word = xml.elementText
                        if (sentence.isNotEmpty()) sentence.append(' ')
                        if (id != null) targets.add(Instance(id, word, sentence.length))
                        sentence.append(word.replace('_', ' '))
                    }
                    END_ELEMENT -> if (xml.localName == "sentence") {
                        consume(sentence.toString(), targets.toList())
                        sentence.clear()
                        targets.clear()
                    }
                }
            }
        } finally {
            xml.close()
        }
    }
}
