package app.quokka.reader.highlights

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import app.quokka.R
import app.quokka.library.BookFileProvider
import app.quokka.library.OpenBook
import app.quokka.reader.selection.TextApps
import app.quokka.reader.selection.source
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * All of a book's highlights as plain text, which any app takes: the book, [source], then the
 * highlights in reading order, each passage a paragraph, under the title of its place in the
 * contents. [highlights] are pairs of that title and the passage.
 */
fun highlightsText(source: String, highlights: List<Pair<String, String>>): String = buildString {
    append(source)
    var under: String? = null
    for ((title, passage) in highlights) {
        if (title != under) append("\n\n\n").append(title)
        under = title
        append("\n\n").append(passage.trim())
    }
    append('\n')
}

/**
 * Offers all of [book]'s [highlights] to the apps that take text. They go as a message; a message
 * too long for Android to pass between apps goes as a text file instead, so none is left out.
 */
suspend fun shareHighlights(context: Context, book: OpenBook, highlights: List<PlacedHighlight>) {
    val title = book.book.metadata.title
    val subject = context.getString(R.string.highlights_of, title)
    val text = withContext(Dispatchers.Default) {
        highlightsText(
            source(context.resources, book),
            highlights.map { book.contents.sections[book.contents.sectionAt(it.range.start.index)].title to it.highlight.text },
        )
    }
    if (text.length <= LONGEST_MESSAGE) return TextApps.share(context, text, subject)

    val uri = withContext(Dispatchers.IO) {
        val file = File(context.cacheDir, "highlights/${book.id}.txt")
        file.parentFile!!.mkdirs()
        file.writeText(text)
        BookFileProvider.uri(context, file, subject, "txt")
    }
    val send = Intent(Intent.ACTION_SEND)
        .setType("text/plain")
        .putExtra(Intent.EXTRA_STREAM, uri)
        .putExtra(Intent.EXTRA_SUBJECT, subject)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    // The chooser shows the file too, so it gets the same grant.
    send.clipData = ClipData.newRawUri(subject, uri)
    try {
        context.startActivity(Intent.createChooser(send, null))
    } catch (_: ActivityNotFoundException) {
        // No app takes a file; there is nowhere to send it.
    }
}

/** Android passes at most a megabyte between apps at once, at two bytes a character, shared with everything else in flight. */
private const val LONGEST_MESSAGE = 100_000
