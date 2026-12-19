package app.quokka.library

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.database.sqlite.transaction
import app.quokka.engine.epub.EpubException
import app.quokka.engine.position.Locator
import app.quokka.engine.position.Locators
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong

/** A book on its way into the library, shown in the grid until it has its cover. [name] is its file name without the extension. */
data class Adding(val key: Long, val name: String)

/** What the library shows. [books] is null until the library is first read. */
data class ShelfState(
    val books: List<Shelved>? = null,
    val adding: List<Adding> = emptyList(),
    /** Files the reader tried to open or add that Quokka can't read, until the reader has seen why. */
    val cantOpen: List<CantOpen> = emptyList(),
) {
    /** The book the reader is in the middle of: the one opened last, unless they finished it. */
    val current: Shelved? get() = books?.filter { it.openedAt != null }?.maxByOrNull { it.openedAt!! }?.takeUnless { it.finished }
}

/**
 * The reader's library as the app shows it: the books in it, the books being added, and the files
 * that couldn't be. It lives as long as the app, so a book being added is finished even when the
 * screen that added it is gone.
 *
 * Quick database work runs on [disk]. Adding a book converts it, so that runs on a thread of its
 * own, one book at a time, and never holds up opening a book or saving the reader's place.
 */
class Shelf(
    private val books: Books,
    private val library: Library,
    private val highlights: Highlights,
    private val resolver: ContentResolver,
    private val disk: CoroutineScope,
) {
    private val names = Dispatchers.IO.limitedParallelism(1)
    private val converter = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val mutable = MutableStateFlow(ShelfState())
    val state: StateFlow<ShelfState> = mutable
    private val keys = AtomicLong()

    /** Touched only on the disk dispatcher, which runs one task at a time. */
    private var loaded = false

    /**
     * Reads the library the first time, after clearing away what a process that died while adding
     * a book left behind. Runs on the disk dispatcher before anything adds a book; later calls do nothing.
     */
    fun load() {
        if (loaded) return
        loaded = true
        books.discardUnfinished()
        val shelved = library.ids()
        // A book whose copy was stored but which never made it into the library.
        for (id in books.ids()) if (id !in shelved) books.remove(id)
        refresh()
        // Books stored before the library described them get their cover, author and length once.
        val undescribed = library.undescribed()
        if (undescribed.isNotEmpty()) converter.launch { for (id in undescribed) describeStored(id) }
    }

    /** Adds the EPUBs at [uris], which the reader picked. Each shows at once, and becomes its cover once converted. */
    fun add(uris: List<Uri>) {
        val adding = uris.map { Adding(keys.incrementAndGet(), "") }
        // The newest first, the way the books will stand once added.
        mutable.update { it.copy(adding = adding.asReversed() + it.adding) }
        // Look up each name once, ahead of conversion so a long book doesn't hide the names behind it.
        converter.launch(names) {
            uris.forEachIndexed { index, uri ->
                val name = fileName(resolver, uri)
                val item = adding[index].copy(name = name.substringBeforeLast('.'))
                mutable.update { state -> state.copy(adding = state.adding.map { if (it.key == item.key) item else it }) }
                converter.launch { add(uri, item, name) }
            }
        }
    }

    private fun add(uri: Uri, item: Adding, name: String) {
        val problem = try {
            if (!isEpub(resolver, uri, null, name)) {
                Problem.NOT_EPUB
            } else {
                val id = (resolver.openInputStream(uri) ?: throw IOException("No content at $uri")).use(books::add)
                // A book already in the library only comes to the top.
                if (!library.touch(id)) open(id).use { library.describe(id, describe(it)) }
                null
            }
        } catch (e: EpubException) {
            Problem.of(e)
        } catch (_: IOException) {
            Problem.UNREADABLE
        } catch (_: SecurityException) {
            Problem.UNREADABLE
        }
        // The book takes its place in the same step its placeholder leaves, so nothing jumps.
        refresh { state ->
            state.copy(
                adding = state.adding - item,
                cantOpen = if (problem == null) state.cantOpen else state.cantOpen + CantOpen(name, problem),
            )
        }
    }

    /** Only a rejected new import is disposable. An engine update can fail on a book already owned. */
    fun open(id: String, converting: () -> Unit = {}): OpenBook = try {
        books.open(id, converting)
    } catch (e: EpubException) {
        if (id !in library) books.remove(id)
        throw e
    }

    /** What the library shows about the open [book]. Makes its cover thumbnail. */
    fun describe(book: OpenBook): BookFacts {
        val metadata = book.book.metadata
        return BookFacts(
            title = metadata.title,
            author = metadata.authors.joinToString(", ") { it.name }.ifBlank { null },
            description = metadata.description,
            cover = books.thumbnail(book),
            words = book.words.total,
        )
    }

    private fun describeStored(id: String) {
        try {
            books.open(id).use { book ->
                library.describe(id, describe(book))
                library.position(id)?.let { place ->
                    library.savePosition(id, place, book.words.before(Locators.resolve(book.book, place)), finished = false)
                }
            }
        } catch (_: EpubException) {
            // Keep the book and annotations. A later conversion can try again.
        } catch (_: IOException) {
            // Left as it is; the next start tries again.
        }
        refresh()
    }

    /** Removes book [id] from the library: its files, the reader's place in it, and its highlights. */
    fun remove(id: String) {
        mutable.update { state -> state.copy(books = state.books?.filterNot { it.id == id }) }
        disk.launch {
            forget(id)
            // Files go after the database: a process that dies between the two leaves files that [load] clears away.
            books.remove(id)
            refresh()
        }
    }

    /** Forgets book [id] and its highlights, all at once. */
    fun forget(id: String) {
        library.writableDatabase.transaction {
            highlights.removeBook(id)
            library.remove(id)
        }
    }

    /** Tells the reader why a file they opened can't be read. */
    fun report(problem: CantOpen) = mutable.update { it.copy(cantOpen = it.cantOpen + problem) }

    /** The reader has read why their files can't be opened. */
    fun dismissCantOpen() = mutable.update { it.copy(cantOpen = emptyList()) }

    /** A settled reading line changes one tile. Avoid rereading the library on every scroll. */
    fun savePosition(book: OpenBook, locator: Locator, finished: Boolean) {
        disk.launch {
            val wordsRead = if (finished) book.words.total else book.words.before(Locators.resolve(book.book, locator))
            library.savePosition(book.id, locator, wordsRead, finished)
            mutable.update { state ->
                state.copy(books = state.books?.map { if (it.id == book.id) it.copy(wordsRead = wordsRead, finished = finished) else it })
            }
        }
    }

    /** Reads the books again after the database changed, applying [change] in the same step. */
    fun refresh(change: (ShelfState) -> ShelfState = { it }) {
        mutable.update { change(it.copy(books = library.shelf())) }
    }

    companion object {
        private const val EPUB_TYPE = "application/epub+zip"

        /** Whether [uri] holds an EPUB, by its type, [declaredType] when the sender gave one, or else by its name. */
        fun isEpub(resolver: ContentResolver, uri: Uri, declaredType: String?, name: String): Boolean =
            name.endsWith(".epub", ignoreCase = true) || (declaredType ?: resolver.getType(uri)) == EPUB_TYPE

        /** The name the reader knows the file at [uri] by. */
        fun fileName(resolver: ContentResolver, uri: Uri): String = try {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        } catch (_: SecurityException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        } ?: uri.lastPathSegment.orEmpty()
    }
}
