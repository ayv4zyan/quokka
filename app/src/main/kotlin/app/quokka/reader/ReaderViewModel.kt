package app.quokka.reader

import android.app.Application
import android.content.Intent
import android.database.sqlite.SQLiteException
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.quokka.QuokkaApp
import app.quokka.engine.epub.EpubException
import app.quokka.library.CantOpen
import app.quokka.library.EXTRA_BOOK_ID
import app.quokka.library.OpenBook
import app.quokka.library.Problem
import app.quokka.library.Shelf
import app.quokka.library.shortcutBookId
import app.quokka.reader.viewport.ReadingState
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.file.NoSuchFileException

sealed interface Screen {
    /** Loading the last book; the system splash stays up meanwhile. */
    data object Starting : Screen

    /** The reader's books. It is also what shows when no book is open. */
    data object Library : Screen

    /** Copying or converting a book; shown only when that takes a moment. */
    data object Opening : Screen

    class Reading(val book: OpenBook, val initialPlace: ReadingState?) : Screen
}

/** Opens books from the library, from other apps and from the last session, and keeps the reader's place. */
class ReaderViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as QuokkaApp
    private val state = MutableStateFlow<Screen>(Screen.Starting)
    val screen: StateFlow<Screen> = state

    private val highlightsSheet = MutableStateFlow(false)

    /** Whether the sheet listing the open book's highlights is up. The bottom bar's highlights button opens it. */
    val highlightsOpen: StateFlow<Boolean> = highlightsSheet

    fun openHighlights() {
        highlightsSheet.value = true
    }

    fun closeHighlights() {
        highlightsSheet.value = false
    }

    /** Where the open book was left; a reader view created for it starts there. */
    var resumeAt: ReadingState? = null
        private set

    private var started = false
    private var loading: Job? = null

    /**
     * Opens the book [intent] carries. Without one, the first start and every start from the
     * launcher open the book read last, unless a book is open already.
     */
    fun start(intent: Intent?) {
        val id = intent?.let { shortcutBookId(it.action, it.flags) { it.getStringExtra(EXTRA_BOOK_ID) } }
        val uri = intent?.let(::bookIn)
        when {
            id != null -> openShortcut(id)
            uri != null -> open(uri, intent.type)
            !started -> openLast()
            intent?.action == Intent.ACTION_MAIN && state.value == Screen.Library -> openLast()
        }
        started = true
    }

    /** A shortcut can outlive its book. Leave the reader where they are if it has been removed. */
    private fun openShortcut(id: String) = load {
        val current = state.value as? Screen.Reading
        if (current?.book?.id == id) return@load current
        val fallback = current ?: Screen.Library
        val book = app.shelf.state.value.books?.firstOrNull { it.id == id }
        if (book == null || id !in app.library || !app.books.exists(id)) return@load fallback
        attempt(book.title, current, id) {
            try {
                reading(id)
            } catch (e: EpubException.NotAnEpub) {
                if (e.cause is FileNotFoundException || e.cause is NoSuchFileException) fallback else throw e
            } catch (e: IOException) {
                if (id !in app.library || !app.books.exists(id)) fallback else throw e
            }
        }
    }

    /** Opens the book read last at the reader's place; the library when there is none, or when they finished it. */
    fun openLast() = load {
        val last = app.shelf.state.value.current
        if (last == null) Screen.Library else attempt(last.title, null, last.id) { reading(last.id, resuming = true) }
    }

    /** Opens book [id] from the library, at the reader's place in it. */
    fun open(id: String, title: String) = load {
        val current = state.value as? Screen.Reading
        if (current?.book?.id == id) current else attempt(title, current, id) { reading(id) }
    }

    /** Puts the open book away and shows the library. The reader view saves its place as it goes. */
    fun close() {
        loading?.cancel()
        show(Screen.Library)
    }

    /** Remembers where the reader is in [book]: at [place], with the end of the book on screen when [atEnd]. */
    fun save(book: OpenBook, place: ReadingState, atEnd: Boolean) {
        if ((state.value as? Screen.Reading)?.book === book) resumeAt = place
        app.shelf.savePosition(book, place, atEnd)
    }

    private fun open(uri: Uri, declaredType: String?) = load {
        val resolver = app.contentResolver
        // A book being read stays on screen until the new one is ready, and when it can't be opened.
        val reading = state.value as? Screen.Reading
        val name = Shelf.fileName(resolver, uri)
        attempt(name, reading) {
            if (!Shelf.isEpub(resolver, uri, declaredType, name)) return@attempt cantOpen(name, Problem.NOT_EPUB, reading)
            // The library stays too while the file is copied; converting it says so.
            state.compareAndSet(Screen.Starting, Screen.Opening)
            val id = (resolver.openInputStream(uri) ?: throw IOException("No content at $uri")).use { app.books.add(it) }
            // Opening the book that is already open keeps it as it is, at the reader's place.
            val opened = if (reading?.book?.id == id) reading else reading(id)
            currentCoroutineContext().ensureActive()
            // Why an earlier file couldn't be opened is old news now.
            app.shelf.dismissCantOpen()
            opened
        }
    }

    /** Opens book [id] at its saved place, adding it to the library if it is new. Runs on the disk dispatcher. */
    private suspend fun Pending.reading(id: String, resuming: Boolean = false): Screen.Reading {
        val context = currentCoroutineContext()
        context.ensureActive()
        app.shelf.putBack(id)
        val book = app.shelf.open(id) {
            context.ensureActive()
            viewModelScope.launch {
                if (context.isActive && state.value !is Screen.Reading) state.value = Screen.Opening
            }
        }
        acquired = book
        context.ensureActive()
        if (app.shelf.needsDescription(id)) {
            val facts = app.shelf.describe(book)
            context.ensureActive()
            app.library.describe(id, facts)
        }
        // An explicit book choice always brings up the controls. Automatic resume restores the screen as it was.
        val saved = app.library.position(id)
        app.shelf.paces?.restore(id)
        val initial = if (resuming || saved == null) saved else ReadingState(saved.place.copy(controlsHidden = false, fromSearch = false))
        return Screen.Reading(book, initial)
    }

    /**
     * Runs [work], which opens a book. When the book can't be opened, the reader hears why, under
     * the [name] they know it by, over the book they were [reading] or else over the library.
     */
    private suspend inline fun attempt(name: String, reading: Screen.Reading?, id: String? = null, work: () -> Screen): Screen {
        val problem = try {
            return work()
        } catch (e: EpubException) {
            Problem.of(e)
        } catch (_: IOException) {
            Problem.UNREADABLE
        } catch (_: SecurityException) {
            Problem.UNREADABLE
        }
        currentCoroutineContext().ensureActive()
        return cantOpen(name, if (id != null && id in app.library) Problem.STORED else problem, reading)
    }

    private fun cantOpen(name: String, problem: Problem, reading: Screen.Reading?): Screen {
        app.shelf.report(CantOpen(name, problem))
        return reading ?: Screen.Library
    }

    /** Owns only a newly opened archive, never a screen reused as a fallback. */
    private class Pending {
        var acquired: OpenBook? = null
    }

    private fun load(work: suspend Pending.() -> Screen) {
        loading?.cancel()
        loading = viewModelScope.launch {
            // withContext can discard its result even after all the disk work has succeeded.
            val pending = Pending()
            try {
                val next = withContext(app.disk) {
                    app.shelf.load()
                    ensureActive()
                    pending.work()
                }
                show(next)
                if (next is Screen.Reading && next.book === pending.acquired) {
                    pending.acquired = null
                    app.shelf.opened(next.book.id)
                    app.shortcuts.reportUsed(next.book.id)
                }
            } catch (_: SQLiteException) {
                ensureActive()
                app.shelf.unavailable()
                show(Screen.Library)
            } finally {
                pending.acquired?.close()
            }
        }
    }

    private fun show(next: Screen) {
        val previous = (state.value as? Screen.Reading)?.book
        val book = (next as? Screen.Reading)?.book
        // Publish the new place on the main thread so a final save from the old book can't replace it.
        if (next is Screen.Reading && previous !== book) resumeAt = next.initialPlace
        // Undo belongs to the library. Reading on settles what was removed there.
        if (next is Screen.Reading) app.shelf.finishRemoval()
        if (previous?.id != book?.id) closeHighlights()
        state.value = next
        if (previous != null && previous !== book) previous.close()
    }

    override fun onCleared() {
        (state.value as? Screen.Reading)?.book?.close()
    }

    private companion object {
        fun bookIn(intent: Intent): Uri? = when (intent.action) {
            Intent.ACTION_VIEW -> intent.data
            Intent.ACTION_SEND -> intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java) ?: intent.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.uri
            else -> null
        }
    }
}
