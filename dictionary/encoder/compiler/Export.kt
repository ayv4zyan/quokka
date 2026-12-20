package app.quokka.dictionary.encoder

import app.quokka.dictionary.Dictionary
import app.quokka.dictionary.compiler.Corpus
import app.quokka.dictionary.compiler.corpusPassages
import app.quokka.dictionary.compiler.readGlosses
import app.quokka.dictionary.compiler.readSemCor
import app.quokka.dictionary.compiler.readWordNet
import app.quokka.dictionary.compiler.writeEncoderLexicon
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.GZIPInputStream

fun main(args: Array<String>) {
    val cache = Path.of(args[0])
    val out = Files.createDirectories(Path.of(args[1]))
    val corpus = cache.resolve("semcor-3.0.zip")
    val archives = listOf("adj", "adv", "noun", "verb").map { cache.resolve("glosstag/$it.zip") }
    val net = GZIPInputStream(Files.newInputStream(cache.resolve("english-wordnet-2025-plus.xml.gz"))).use(::readWordNet)
    val counts = mutableMapOf<Pair<String, String>, Int>()
    readSemCor(corpus, Corpus.TRAIN) { sample ->
        net.labels[sample.sense]?.let { counts.merge(it.headword to it.synset, 1, Int::plus) }
    }
    val buffer = ByteBuffer.wrap(writeEncoderLexicon(net, counts))
    Files.write(out.resolve("lexicon.bin"), buffer.array())
    val dictionary = Dictionary(buffer)
    val rows = net.synsets.keys.withIndex().associate { it.value to it.index }
    Files.newBufferedWriter(out.resolve("definitions.tsv")).use { output ->
        for ((id, concept) in net.synsets) {
            val names = concept.members.map { net.entries.getValue(it).writtenForm }
            val part = net.entries.getValue(concept.members.first()).partOfSpeech
            val text = (names.take(3).joinToString(", ") + " : " + concept.definition).replace(Regex("\\s+"), " ")
            output.appendLine("${rows.getValue(id)}\t${part.ordinal}\t$text")
        }
    }
    val excluded = corpusPassages(corpus)
    fun export(name: String, read: ((String, Int, String, String) -> Unit) -> Unit) {
        Files.newBufferedWriter(out.resolve("$name.tsv")).use { output ->
            var kept = 0
            read sample@{ text, start, word, key ->
                val id = net.labels[key]?.synset ?: return@sample
                val target = rows.getValue(id)
                val lookup = dictionary.lookup(word) ?: return@sample
                val candidates = lookup.entries.flatMap { it.senses }.map { buffer.getInt(it.clues + 2) }.distinct()
                if (candidates.size < 2 || target !in candidates) return@sample
                val safe = text.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ')
                output.appendLine("$target\t$start\t${word.length}\t${candidates.joinToString(",")}\t$safe")
                kept++
            }
            println("$name: $kept training examples")
        }
    }
    export("train") { emit -> readSemCor(corpus, Corpus.TRAIN) { emit(it.sentence, it.start, it.word, it.sense) } }
    export("gloss") { emit -> readGlosses(archives, excluded, emit) }
}
