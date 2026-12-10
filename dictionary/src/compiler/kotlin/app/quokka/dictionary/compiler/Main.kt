package app.quokka.dictionary.compiler

import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.GZIPInputStream

/** Compiles a gzipped WN-LMF file: `<english-wordnet.xml.gz> <dictionary.bin>`. */
fun main(args: Array<String>) {
    require(args.size == 2) { "usage: <english-wordnet.xml.gz> <dictionary.bin>" }
    val (input, output) = args.map(Path::of)
    val wordNet = GZIPInputStream(Files.newInputStream(input), 1 shl 16).use(::readWordNet)
    val bytes = writeDictionary(wordNet)
    Files.createDirectories(output.parent)
    Files.write(output, bytes)
    println("$output: ${bytes.size} bytes, ${wordNet.entries.size} lexical entries, ${wordNet.synsets.size} synsets")
}
