package app.quokka.library

import android.content.ContentResolver
import android.database.sqlite.SQLiteDatabaseCorruptException
import android.database.sqlite.SQLiteException
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.database.sqlite.transaction
import app.quokka.engine.epub.EpubException
import app.quokka.engine.position.Locators
import app.quokka.pace.PaceStore
import app.quokka.pace.Rate
import app.quokka.reader.viewport.ReadingState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong

/** A book on its way into the library, shown in the grid until it has its cover. [name] is its file name without the extension. */
data class Adding(val key: Long, val name: String)

/** What the library shows. [books] is null until the library is first read. */
data class ShelfState(
    val books: List<Shelved>? = null,
    val adding: List<Adding> = emptyList(),
    val unavailable: Boolean = false,
    /** Files the reader tried to open or add that Quokka can't read, until the reader has seen why. */
    val cantOpen: List<CantOpen> = emptyList(),
    /** The book the reader just took out, kept whole until they can no longer put it back. It isn't in [books]. */
    val removed: Shelved? = null,
) {
    /** The book the reader is in the middle of: the one opened last, unless they finished it. */
    val current: Shelved? get() = books?.filter { it.openedAt != null }?.maxByOrNull { it.openedAt!! }?.takeUnless { it.finished }

    /** These [rows] of the database on the shelf, without the book the reader took out. */
    internal fun shelving(rows: List<Shelved>) = copy(books = rows.filterNot { it.id == removed?.id }, unavailable = false)

    /** Book [id] taken out, in place of any taken out before it. */
    internal fun without(id: String): ShelfState {
        val book = books?.firstOrNull { it.id == id } ?: return this
        return copy(books = books - book, removed = book)
    }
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
    paceFolder: File? = null,
) {
    internal val paces = paceFolder?.let { PaceStore(it, disk) }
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
        if (loaded && !state.value.unavailable) return
        // A retry in the same process can overlap a picker import.
        if (!loaded) books.discardUnfinished()
        try {
            readLibrary()
        } catch (_: SQLiteDatabaseCorruptException) {
            // SQLite retries corruption during open itself. A query can discover it later.
            library.close()
            readLibrary()
        }
        loaded = true
    }

    private fun readLibrary() {
        val shelved = library.ids()
        val rebuilding = library.needsRebuild
        var complete = true
        for (id in books.ids()) {
            if (id in shelved) continue
            if (rebuilding) {
                // Never discard an original just because its conversion failed during recovery.
                if (books.exists(id) && !describeStored(id)) complete = false
            } else if (!loaded) {
                // Interrupted addition or removal, with an intact index.
                books.remove(id)
            }
        }
        if (rebuilding && complete) library.rebuilt()
        val undescribed = library.undescribed().filter(books::exists)
        val rows = visibleRows()
        if (!loaded && paces != null) paces.load(rows.mapTo(mutableSetOf()) { it.id })
        val rated = rated(rows)
        mutable.update { it.shelving(rated) }
        if (undescribed.isNotEmpty()) converter.launch {
            try {
                for (id in undescribed) {
                    val saved = onDisk { library.position(id) }
                    val prepared = prepareStored(id, saved) ?: continue
                    onDisk {
                        applyStored(id, prepared)
                        refresh()
                    }
                }
            } catch (_: SQLiteException) {
                unavailable()
            }
        }
    }

    fun unavailable() = mutable.update { it.copy(unavailable = true) }

    /** A cloud restore has the reader's place but no local conversion or thumbnail. */
    fun needsDescription(id: String) = state.value.books.orEmpty().none { it.id == id }

    /** Record only a book accepted by the reader screen. Keep this write ordered with later saves. */
    fun opened(id: String) = write {
        library.opened(id)
        refresh()
    }

    private fun write(change: () -> Unit) {
        disk.launch {
            try {
                change()
            } catch (_: SQLiteException) {
                unavailable()
            }
        }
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
                converter.launch {
                    try {
                        add(uri, item, name)
                    } catch (_: SQLiteException) {
                        mutable.update { it.copy(unavailable = true, adding = it.adding - item) }
                    }
                }
            }
        }
    }

    private suspend fun <T> onDisk(block: () -> T): T = withContext(disk.coroutineContext.minusKey(Job)) { block() }

    private suspend fun add(uri: Uri, item: Adding, name: String) {
        var addedId: String? = null
        var facts: BookFacts? = null
        val problem = try {
            if (!isEpub(resolver, uri, null, name)) {
                Problem.NOT_EPUB
            } else {
                val id = (resolver.openInputStream(uri) ?: throw IOException("No content at $uri")).use(books::add)
                currentCoroutineContext().ensureActive()
                addedId = id
                putBack(id)
                if (needsDescription(id) || !onDisk { library.touch(id) }) {
                    facts = open(id).use { book ->
                        currentCoroutineContext().ensureActive()
                        describe(book)
                    }
                    currentCoroutineContext().ensureActive()
                }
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
        onDisk {
            if (problem == null && addedId != null && facts != null) library.describe(addedId, facts, added = true)
            refresh { state ->
                state.copy(
                    adding = state.adding - item,
                    cantOpen = if (problem == null) state.cantOpen else state.cantOpen + CantOpen(name, problem),
                )
            }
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

    private class PreparedStored(val facts: BookFacts, val saved: ReadingState?, val wordsRead: Int)

    private fun prepareStored(id: String, saved: ReadingState?): PreparedStored? = try {
        books.open(id).use { book ->
            val wordsRead = saved?.let { book.words.before(Locators.resolve(book.book, it.place.locator)) } ?: 0
            PreparedStored(describe(book), saved, wordsRead)
        }
    } catch (_: EpubException) {
        null
    } catch (_: IOException) {
        null
    }

    private fun applyStored(id: String, prepared: PreparedStored) {
        library.describe(id, prepared.facts)
        prepared.saved?.let { saved -> library.savePosition(id, saved, prepared.wordsRead, finished = false) }
    }

    private fun describeStored(id: String): Boolean {
        val prepared = prepareStored(id, library.position(id)) ?: return false
        applyStored(id, prepared)
        return true
    }

    /**
     * Takes book [id] off the shelf at once. Nothing is deleted until [finishRemoval], so [putBack]
     * returns it with the reader's place and highlights. A process that dies in between keeps the book.
     */
    fun takeOut(id: String) {
        if (state.value.removed?.id != id) finishRemoval()
        mutable.update { it.without(id) }
    }

    /** Returns book [id] to the shelf if the reader took it out: they asked for it back, or are adding or opening it again. */
    fun putBack(id: String) {
        if (state.value.removed?.id != id) return
        mutable.update { if (it.removed?.id == id) it.copy(removed = null) else it }
        write { refresh() }
    }

    /** The book taken out goes for good; only if it is still book [id], when one is given. */
    fun finishRemoval(id: String? = null) {
        val book = state.value.removed ?: return
        if (id == null || id == book.id) remove(book.id)
    }

    /** Removes book [id] from the library for good: its files, the reader's place in it, and its highlights. */
    fun remove(id: String) {
        mutable.update { state ->
            state.copy(books = state.books?.filterNot { it.id == id }, removed = state.removed?.takeUnless { it.id == id })
        }
        write {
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
        paces?.forget(id)
    }

    /** Tells the reader why a file they opened can't be read. */
    fun report(problem: CantOpen) = mutable.update { it.copy(cantOpen = it.cantOpen + problem) }

    /** The reader has read why their files can't be opened. */
    fun dismissCantOpen() = mutable.update { it.copy(cantOpen = emptyList()) }

    /** Load only tiles requested by the lazy grid. A reader open on the same book shares the result. */
    internal fun restoreTime(id: String) {
        val store = paces ?: return
        disk.launch { published(id, store.restore(id)) }
    }

    /** The visible time label, including on a tile, sets the limit for later corrections. */
    internal fun sawBook(book: Shelved) {
        val minutes = book.minutesLeft ?: return
        if (book.finished || minutes <= 0) return
        val record = paces?.record(book.id) ?: return
        val current = record.value
        if (current.rates.book == book.bookRate) record.update(current.shown(-1, null, minutes))
    }

    internal fun published(id: String, rate: Rate) {
        mutable.update { state ->
            state.copy(books = state.books?.map { if (it.id == id) it.copy(bookRate = rate) else it })
        }
    }

    /** A settled reading line changes one tile. Avoid rereading the library on every scroll. */
    fun savePosition(book: OpenBook, saved: ReadingState, finished: Boolean) {
        write {
            val wordsRead = if (finished) book.words.total else book.words.before(Locators.resolve(book.book, saved.place.locator))
            library.savePosition(book.id, saved, wordsRead, finished)
            mutable.update { state ->
                state.copy(books = state.books?.map { if (it.id == book.id) it.copy(wordsRead = wordsRead, finished = finished) else it })
            }
        }
    }

    /** Reads the books again after the database changed, applying [change] in the same step. */
    fun refresh(change: (ShelfState) -> ShelfState = { it }) {
        val books = rated(visibleRows())
        mutable.update { state -> change(state.shelving(books)) }
    }

    // Keep missing rows and their annotations for an identical EPUB imported later.
    private fun visibleRows() = library.shelf().filter { books.exists(it.id) }

    private fun rated(rows: List<Shelved>) = if (paces == null) rows else rows.map { it.copy(bookRate = paces.rate(it.id)) }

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
