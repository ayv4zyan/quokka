package app.quokka.dictionary.compiler

import app.quokka.dictionary.Dictionary
import app.quokka.dictionary.PartOfSpeech
import app.quokka.dictionary.Ranking
import app.quokka.dictionary.WordContext
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale
import java.util.zip.GZIPInputStream

/** Evaluate the reader's real lookup including all possible headwords and parts of speech. */
fun main(args: Array<String>) {
    val (xml, corpus, binary) = args.map(Path::of)
    val net = GZIPInputStream(Files.newInputStream(xml)).use(::readWordNet)
    val dictionary = FileChannel.open(binary).use { Dictionary(it.map(FileChannel.MapMode.READ_ONLY, 0, it.size())) }
    // Sentence and paragraph runs use the same selections. Pool only the reader's paragraph results.
    val paragraphs = listOf(Corpus.FICTION, Corpus.VERBS).map { split ->
        evaluate(net, dictionary, corpus, split, paragraphs = false)
        evaluate(net, dictionary, corpus, split, paragraphs = true)
    }
    val count = paragraphs.sumOf { it.count }
    val first = paragraphs.sumOf { it.first }
    val compact = paragraphs.sumOf { it.compact }
    val marked = paragraphs.sumOf { it.marked }
    val correctMarked = paragraphs.sumOf { it.correctMarked }
    val shortfall = ((count * 95 + 99) / 100 - first).coerceAtLeast(0)
    println("Overall first definition: $first/$count (${percent(first, count)}), $shortfall more correct needed for 95%")
    println("Overall compact view: $compact/$count (${percent(compact, count)})")
    println("Overall Likely here: ${percent(correctMarked, marked)} precision at ${percent(marked, count)} coverage")
}

private class Totals(val count: Int, val first: Int, val compact: Int, val marked: Int, val correctMarked: Int)

private fun evaluate(net: WordNet, dictionary: Dictionary, corpus: Path, split: Corpus, paragraphs: Boolean): Totals {
    println("Held-out $split, paragraphs=$paragraphs")
    var total = 0
    var missing = 0
    val all = Results()
    val samePart = Results()
    val compact = Results()
    val fullFirst = Results("full ranking")
    val fullCompact = Results("full ranking")
    val maskedFirst = Results("masked model")
    val maskedCompact = Results("masked model")
    val semanticFirst = Results("semantic model")
    val semanticCompact = Results("semantic model")
    val sentenceFirst = Results("sentence vectors")
    val sentenceCompact = Results("sentence vectors")
    val byPart = PartOfSpeech.entries.associateWith { Results("sentence vectors") }
    val hybridFirst = Results("definition encoder")
    val hybridCompact = Results("definition encoder")
    val adjustedFirst = Results("calibration")
    val adjustedCompact = Results("calibration")
    var priorMarked = 0
    var priorCorrect = 0
    var marked = 0
    var correctMarked = 0
    val times = ArrayList<Long>()
    readSemCor(corpus, split, paragraphs) { example ->
        total++
        val id = net.labels[example.sense]?.synset
        val expected = net.synsets[id]?.definition
        val plain = dictionary.lookup(example.word)
        val senses = plain?.entries?.flatMap { it.senses }.orEmpty()
        val gold = senses.singleOrNull { it.definition == expected }
        if (gold == null) {
            missing++
            return@readSemCor
        }
        if (senses.size == 1) return@readSemCor
        val start = System.nanoTime()
        val context = WordContext.around(example.sentence, example.start, example.start + example.word.length)
        val lookup = dictionary.lookup(example.word, context)!!
        val entry = lookup.entries.first()
        val answer = entry.senses.first()
        times.add(System.nanoTime() - start)
        if (lookup.strongMatch) {
            marked++
            if (answer == gold) correctMarked++
        }
        val baseline = dictionary.rank(plain!!, context, Ranking.SPARSE)
        val previous = baseline.entries.first()
        val masked = dictionary.rank(plain, context, Ranking.MASKED).entries.first()
        val semantic = dictionary.rank(plain, context, Ranking.SEMANTIC).entries.first()
        val calibrated = dictionary.rank(plain, context, Ranking.CALIBRATED).entries.first()
        val hybrid = dictionary.rank(plain, context, Ranking.HYBRID).entries.first()
        if (baseline.strongMatch) {
            priorMarked++
            if (previous.senses.first() == gold) priorCorrect++
        }
        val visible = gold in entry.compactSenses()
        hybridFirst.record(calibrated.senses.first() == gold, hybrid.senses.first() == gold)
        sentenceFirst.record(hybrid.senses.first() == gold, answer == gold)
        sentenceCompact.record(gold in hybrid.compactSenses(), visible)
        byPart.getValue(gold.partOfSpeech).record(hybrid.senses.first() == gold, answer == gold)
        hybridCompact.record(gold in calibrated.compactSenses(), gold in hybrid.compactSenses())
        adjustedFirst.record(semantic.senses.first() == gold, calibrated.senses.first() == gold)
        adjustedCompact.record(gold in semantic.compactSenses(), gold in calibrated.compactSenses())
        maskedFirst.record(previous.senses.first() == gold, masked.senses.first() == gold)
        maskedCompact.record(gold in previous.compactSenses(), gold in masked.compactSenses())
        semanticFirst.record(masked.senses.first() == gold, semantic.senses.first() == gold)
        semanticCompact.record(gold in masked.compactSenses(), gold in semantic.compactSenses())
        fullFirst.record(previous.senses.first() == gold, answer == gold)
        fullCompact.record(gold in previous.compactSenses(), visible)
        compact.record(gold in plain.entries.first().compactSenses(), visible)
        all.record(senses.first() == gold, answer == gold)
        if (senses.all { it.partOfSpeech == gold.partOfSpeech }) samePart.record(senses.first() == gold, answer == gold)
    }
    println("$total single-word labels, $missing without a unique matching definition")
    println("All ambiguous selections: $all")
    println("In compact view: $compact")
    println("First definition: $fullFirst")
    println("Compact view: $fullCompact")
    println("First definition: $maskedFirst")
    println("Compact view: $maskedCompact")
    println("First definition: $semanticFirst")
    println("Compact view: $semanticCompact")
    println("First definition: $adjustedFirst")
    println("Compact view: $adjustedCompact")
    println("First definition: $hybridFirst")
    println("Compact view: $hybridCompact")
    println("First definition: $sentenceFirst")
    println("Compact view: $sentenceCompact")
    for ((part, results) in byPart) {
        if (results.count > 0) println("First definition for $part: $results")
    }
    println(
        "Likely here with sparse scoring: $priorCorrect/$priorMarked correct (${percent(priorCorrect, priorMarked)} precision), " +
            "$priorMarked/${times.size} marked (${percent(priorMarked, times.size)} coverage)",
    )
    println(
        "Likely here: $correctMarked/$marked correct (${percent(correctMarked, marked)} precision), " +
            "$marked/${times.size} marked (${percent(marked, times.size)} coverage)",
    )
    println("Only one possible part of speech: $samePart")
    val fiction = split == Corpus.FICTION
    // With the pinned corpora a change in eligibility can hide a ranking regression.
    check(times.size == (if (fiction) 23_401 else 6_509) && missing == (if (fiction) 2_926 else 269)) {
        "Benchmark population changed: ${times.size} eligible, $missing unmatched"
    }
    check(maskedFirst.gain > 0 && maskedCompact.gain > 0) { "Masked scoring must improve first and compact definitions" }
    check(fullFirst.gain > 0 && fullCompact.gain > 0) { "Full ranking must improve on sparse scoring for first and compact definitions" }
    check(semanticFirst.gain > 0 && semanticCompact.gain > 0) { "Semantic scoring must improve both first and compact definitions" }
    check(adjustedFirst.gain > 0 && adjustedCompact.gain > 0) { "Calibration must improve both first and compact definitions" }
    check(hybridFirst.gain > 0 && hybridCompact.gain > 0) { "Definition encoder must improve first and compact definitions" }
    check(sentenceFirst.gain > 0 && sentenceCompact.gain > 0) { "Sentence vectors must improve first and compact definitions" }
    if (fiction) check(byPart.getValue(PartOfSpeech.NOUN).gain > 0) { "Sentence vectors must improve first meanings of nouns" }
    check(marked > priorMarked) { "Full ranking must increase coverage over sparse scoring" }
    check(marked * 100 >= times.size * 3) { "Fewer than 3% of ambiguous selections marked" }
    check(correctMarked * 100 >= marked * 95) { "Fewer than 95% of marked definitions correct" }
    times.sort()
    println("Context lookup median ${times[times.size / 2] / 1000} µs, p95 ${times[times.size * 95 / 100] / 1000} µs")
    val minGain = if (fiction) 0.117 else 0.067
    check(all.gain > times.size * minGain && samePart.gain > 0) { "Regression in first meanings or within-part distinctions" }
    check(compact.gain > times.size * (if (fiction) 0.073 else 0.054)) { "Regression in compact definitions" }
    return Totals(times.size, all.correct, compact.correct, marked, correctMarked)
}

private fun percent(n: Int, total: Int) = if (total == 0) "n/a" else String.format(Locale.ROOT, "%.2f%%", n * 100.0 / total)

private class Results(private val signal: String = "context") {
    var count = 0
        private set
    private var plain = 0
    private var context = 0
    private var fixed = 0
    private var lost = 0
    val correct get() = context
    val gain get() = context - plain

    fun record(before: Boolean, after: Boolean) {
        count++
        if (before) plain++
        if (after) context++
        if (!before && after) fixed++
        if (before && !after) lost++
    }

    override fun toString() =
        "$count selections, $plain correct without $signal (${percent(plain, count)}), " +
            "$context with $signal (${percent(context, count)}), $fixed fixed, $lost lost, $gain net"
}
