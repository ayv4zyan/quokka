package app.quokka.dictionary.compiler

import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.GZIPInputStream

/** Compiles the dictionary from WordNet, SemCor and the four annotated gloss archives. */
fun main(args: Array<String>) {
    require(args.size == 8) { "usage: <english-wordnet.xml.gz> <semcor.zip> <dictionary.bin> <glove.gz> <four gloss archives>" }
    val (input, corpus, output) = args.map(Path::of)
    val wordNet = GZIPInputStream(Files.newInputStream(input), 1 shl 16).use(::readWordNet)
    // Training assigns vector IDs in encounter order. Keep command-line builds
    // reproducible even when a shell expands the archives in a different order.
    val glosses = args.drop(4).map(Path::of).sortedBy { it.fileName.toString() }
    val passages = corpusPassages(corpus)
    val sentences = trainSentences(wordNet, corpus, glosses, Path.of(args[3]), passages)
    val bytes = writeDictionary(wordNet, train(wordNet, corpus, glosses, passages), sentences)
    Files.createDirectories(output.parent)
    Files.write(output, bytes)
    println("$output: ${bytes.size} bytes, ${wordNet.entries.size} lexical entries, ${wordNet.synsets.size} synsets")
}
