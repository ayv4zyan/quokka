package app.quokka.reader.search

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import app.quokka.engine.position.ReadingStream
import app.quokka.engine.search.BookSearch
import app.quokka.engine.search.Match
import app.quokka.engine.search.SearchResults
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withContext

/**
 * Search in the open book: what the reader typed, what it found, and whether the search sheet is
 * up. The query, its results and the list's scroll stay when the sheet closes, so reopening it
 * shows them again, one tap from the next result.
 */
@Stable
class SearchState(private val stream: ReadingStream, private val bookSearch: () -> BookSearch) {
    val query = TextFieldState()

    /** The list of results, scrolled where the reader left it. */
    val list = LazyListState()

    var isOpen by mutableStateOf(false)
        private set

    /** What the last finished search found; it may be for an earlier query while a newer one runs. */
    var results by mutableStateOf<Found?>(null)
        private set

    /** A search's results, with its matches in the text ready to mark. */
    class Found(val results: SearchResults, val inStream: StreamMatches)

    fun open() {
        isOpen = true
    }

    fun close() {
        isOpen = false
    }

    /** Where [match], a result the sheet shows, takes the reader. */
    fun destinationOf(match: Match): Destination? = results?.let { Destination.of(stream, match, it.results.query) }

    /**
     * Searches for each query as it is typed, off the main thread, while the sheet is up. A query
     * typed over before its search ends is dropped: its search stops at its next checkpoint.
     */
    suspend fun findAsTyped() {
        snapshotFlow { query.text.toString() }.collectLatest { typed ->
            if (results?.results?.query == typed) return@collectLatest
            val found = withContext(Dispatchers.Default) {
                val results = bookSearch().find(typed) { ensureActive() }
                Found(results, StreamMatches(results))
            }
            results = found
            list.requestScrollToItem(0)
        }
    }
}
