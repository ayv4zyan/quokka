package app.quokka.dictionary.encoder

import app.quokka.dictionary.ContextualEncoder
import app.quokka.dictionary.Dictionary
import app.quokka.dictionary.WordContext
import app.quokka.dictionary.compiler.Corpus
import app.quokka.dictionary.compiler.passageKey
import app.quokka.dictionary.compiler.readGlosses
import app.quokka.dictionary.compiler.readSemCor
import app.quokka.dictionary.compiler.readWordNet
import app.quokka.dictionary.stressCases
import app.quokka.dictionary.tools.readInstances
import app.quokka.dictionary.tools.readings
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.zip.GZIPInputStream

private fun map(path: Path) = FileChannel.open(path).use { it.map(FileChannel.MapMode.READ_ONLY, 0, it.size()) }

private class Results {
    var total = 0
    var before = 0
    var correct = 0
    var compact = 0
    var priorCompact = 0
    var fixed = 0
    var lost = 0
    var marked = 0
    var reliable = 0

    private fun pct(n: Int, d: Int = total) = if (d == 0) "n/a" else String.format(Locale.ROOT, "%.2f%%", n * 100.0 / d)
    override fun toString() = "$total first $before (${pct(before)}) -> $correct (${pct(correct)}) +$fixed -$lost, " +
        "compact $priorCompact -> $compact (${pct(compact)}), label $reliable/$marked (${pct(reliable, marked)} at ${pct(marked)})"
}

fun main(args: Array<String>) {
    val (cache, root, binary) = args.map(Path::of)
    val previous = Dictionary(map(binary))
    val net = GZIPInputStream(Files.newInputStream(cache.resolve("english-wordnet-2025-plus.xml.gz"))).use(::readWordNet)
    val corpus = cache.resolve("semcor-3.0.zip")
    val counts = mutableMapOf<Pair<String, String>, Int>()
    val exclude = hashSetOf<String>()
    var last: String? = null
    fun remember(text: String) {
        if (last !== text) exclude.add(passageKey(text))
        last = text
    }
    readSemCor(corpus, Corpus.TRAIN) { sample ->
        net.labels[sample.sense]?.let { counts.merge(it.headword to it.synset, 1, Int::plus) }
        remember(sample.sentence)
    }
    val archives = listOf("adj", "adv", "noun", "verb").map { cache.resolve("glosstag/$it.zip") }
    readGlosses(archives, emptySet()) { text, _, _, _ -> remember(text) }
    val report = linkedMapOf<String, Results>()
    val failures = mutableListOf<String>()
    fun requireForRelease(name: String, ok: Boolean) {
        if (!ok) failures.add(name)
    }
    val pool = Executors.newFixedThreadPool(5)
    try {
        ContextualEncoder(1) { map(root.resolve(it)) }.use { encoder ->
            val candidate = encoder.dictionary
            val jobs = mutableListOf<Callable<Unit>>()
            fun flush() {
                pool.invokeAll(jobs).forEach { it.get() }
                jobs.clear()
            }
            fun record(set: String, split: String, text: String, start: Int, word: String, key: String) {
                val label = net.labels[key] ?: return
                val gold = net.synsets.getValue(label.synset).definition
                val plain = previous.lookup(word) ?: return
                val senses = plain.entries.flatMap { it.senses }
                if (senses.size < 2 || senses.count { it.definition == gold } != 1) return
                val n = counts[label.headword to label.synset] ?: 0
                val band = when (n) {
                    0 -> "unseen"
                    in 1..4 -> "1-4"
                    in 5..49 -> "5-49"
                    else -> "50+"
                }
                val groups = listOf(set, split, "$set $band", "$set ${label.part}").map { report.getOrPut(it) { Results() } }
                jobs.add(Callable {
                    val context = WordContext.around(text, start, start + word.length)
                    val old = checkNotNull(previous.lookup(word, context)).entries.first()
                    val lookup = checkNotNull(candidate.lookup(word, context))
                    val entry = lookup.entries.first()
                    val answer = entry.senses.first()
                    check(answer == entry.compactSenses().first())
                    check(lookup.entries.sumOf { it.senses.size } == senses.size)
                    val was = old.senses.first().definition == gold
                    val now = answer.definition == gold
                    for (group in groups) synchronized(group) {
                        group.total++
                        if (was) group.before++
                        if (now) group.correct++
                        if (old.compactSenses().any { it.definition == gold }) group.priorCompact++
                        if (entry.compactSenses().any { it.definition == gold }) group.compact++
                        if (now && !was) group.fixed++
                        if (!now && was) group.lost++
                        if (lookup.strongMatch) {
                            group.marked++
                            if (now) group.reliable++
                        }
                    }
                })
                if (jobs.size == 512) flush()
            }
            var first = 0
            var shown = 0
            for (sample in readings) {
                val word = sample.passage.substringAfter('[').substringBefore(']')
                val start = sample.passage.indexOf('[')
                val text = sample.passage.replace("[", "").replace("]", "")
                val entry = checkNotNull(candidate.lookup(word, WordContext.around(text, start, start + word.length))).entries.first()
                if (sample.accepts(entry.senses.first())) first++ else println("Miss: ${sample.passage} -> ${entry.senses.first().definition}")
                if (entry.compactSenses().any(sample::accepts)) shown++
            }
            println("Reading examples: $first/${readings.size} first, $shown compact")
            check(readings.size == 24)
            requireForRelease("reading examples", first >= 21)
            requireForRelease("stress cases", stressCases(candidate) >= 24)
            val base = cache.resolve("evaluation")
            val labels = Files.readAllLines(base.resolve("ALL.gold.key.txt")).associate { line ->
                val fields = line.trim().split(Regex("""\s+"""))
                fields.first() to fields.drop(1).singleOrNull()
            }
            readInstances(base.resolve("ALL.data.xml")) { text, targets ->
                if (passageKey(text) !in exclude) {
                    for ((id, word, start) in targets) {
                        if (!word.all(Char::isLetter)) continue
                        val key = labels[id] ?: continue
                        record("External", id.substringBefore('.'), text, start, word, "oewn-" + key.replace("%", "__").replace(':', '.'))
                    }
                }
            }
            flush()
            println(report.getValue("External"))
            for (split in listOf(Corpus.FICTION, Corpus.VERBS)) {
                readSemCor(corpus, split, paragraphs = true) { record("SemCor", split.name, it.sentence, it.start, it.word, it.sense) }
                flush()
                println(report.getValue(split.name))
            }
        }
    } finally {
        pool.shutdown()
    }
    for ((key, value) in report) println("$key: $value")
    val external = report.getValue("External")
    val unseen = report.getValue("SemCor unseen")
    val frequent = report.getValue("SemCor 50+")
    check(external.total == 5634 && report.getValue("SemCor").total == 29910)
    requireForRelease("external first", (external.correct - external.before) * 100 >= 6 * external.total)
    requireForRelease("external compact", external.compact * 100 >= 90 * external.total)
    requireForRelease("unseen senses", (unseen.correct - unseen.before) * 100 >= 10 * unseen.total)
    requireForRelease("frequent senses", frequent.correct * 100 >= 84 * frequent.total)
    requireForRelease("Likely here precision", external.marked > 0 && external.reliable * 100 >= 95 * external.marked)
    requireForRelease("Likely here coverage", external.marked * 100 >= 8 * external.total)
    val bytes = listOf("lexicon.bin", "encoder.onnx", "senses.bin", "projection.bin", "vocab.txt").sumOf { Files.size(root.resolve(it)) }
    requireForRelease("asset size", bytes <= 45_000_000)
    println("$bytes bytes. " + if (failures.isEmpty()) "Offline checks passed. Check Android p95 separately." else "Keep the default. Failed checks: $failures")
}
