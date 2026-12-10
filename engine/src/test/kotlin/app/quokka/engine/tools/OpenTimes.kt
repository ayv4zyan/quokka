package app.quokka.engine.tools

import app.quokka.engine.convert.EpubConverter
import app.quokka.engine.position.Contents
import app.quokka.engine.position.ReadingStream
import app.quokka.engine.position.WordIndex
import app.quokka.engine.storage.BookCodec
import java.io.File

/**
 * Times the engine's part of opening a book, step by step, as medians of several runs after a
 * warm-up: converting the EPUB, which only its first opening does, storing the conversion, and
 * what every opening does, loading the conversion and indexing its words and contents.
 *
 *     ./gradlew :engine:openTimes --args="corpus/gutenberg/pg2600.epub3.epub"
 */
fun main(args: Array<String>) {
    val file = File(args[0])
    val runs = 7

    var book = EpubConverter.convert(file)
    val converts = List(runs) { time { book = EpubConverter.convert(file) } }
    var bytes = BookCodec.encode(book)
    val encodes = List(runs) { time { bytes = BookCodec.encode(book) } }
    var loaded = book
    val decodes = List(runs) { time { loaded = checkNotNull(BookCodec.decode(bytes)) { "The conversion didn't load" } } }
    var words = 0
    val indexes = List(runs) {
        time {
            val stream = ReadingStream(loaded)
            words = WordIndex(stream).total
            Contents(stream)
        }
    }

    val blocks = loaded.chapters.sumOf { it.blocks.size }
    println("${loaded.metadata.title}: EPUB ${file.length() / 1024} KB, conversion ${bytes.size / 1024} KB, $blocks blocks, $words words")
    println("convert  ${summary(converts)}")
    println("store    ${summary(encodes)}")
    println("load     ${summary(decodes)}")
    println("index    ${summary(indexes)}")
}

private inline fun time(block: () -> Unit): Double {
    val start = System.nanoTime()
    block()
    return (System.nanoTime() - start) / 1e6
}

private fun summary(ms: List<Double>): String {
    val sorted = ms.sorted()
    return "median %.0f ms (%.0f to %.0f, %d runs)".format(sorted[sorted.size / 2], sorted.first(), sorted.last(), sorted.size)
}
