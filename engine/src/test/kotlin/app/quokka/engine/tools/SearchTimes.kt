package app.quokka.engine.tools

import app.quokka.engine.convert.EpubConverter
import app.quokka.engine.position.Contents
import app.quokka.engine.position.ReadingStream
import app.quokka.engine.search.BookSearch
import java.io.File

/**
 * Times search on a real book: building the folded text once, then each query, as medians of
 * several runs after a warm-up. Prints what each run found, so a fast run that found nothing shows.
 *
 *     ./gradlew :engine:searchTimes --args="corpus/gutenberg/pg2600.epub3.epub the borodino"
 */
fun main(args: Array<String>) {
    val book = EpubConverter.convert(File(args[0]))
    val queries = args.drop(1).ifEmpty { listOf("the") }
    val stream = ReadingStream(book)
    val contents = Contents(stream)
    val runs = 15

    var search = BookSearch(stream, contents)
    repeat(3) { search = BookSearch(stream, contents) }
    val builds = List(runs) { time { search = BookSearch(stream, contents) } }
    println("${book.metadata.title}: ${stream.size} blocks, ${search.length} folded characters")
    println("build  ${summary(builds)}")

    for (query in queries) {
        var count = 0
        repeat(5) { count = search.find(query).matches.size }
        val finds = List(runs) { time { count = search.find(query).matches.size } }
        // The same query again with a checkpoint, as the app calls it to cancel stale searches.
        var checks = 0
        val checked = List(runs) { time { count = search.find(query) { checks++ }.matches.size } }
        println("\"$query\"  $count matches  find ${summary(finds)}  with checkpoint ${summary(checked)}")
    }
}

private inline fun time(block: () -> Unit): Double {
    val start = System.nanoTime()
    block()
    return (System.nanoTime() - start) / 1e6
}

private fun summary(ms: List<Double>): String {
    val sorted = ms.sorted()
    return "median %.1f ms (%.1f to %.1f, %d runs)".format(sorted[sorted.size / 2], sorted.first(), sorted.last(), sorted.size)
}
