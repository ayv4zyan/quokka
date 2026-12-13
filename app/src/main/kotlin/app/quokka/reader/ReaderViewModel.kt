package app.quokka.reader

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.quokka.QuokkaApp
import app.quokka.engine.epub.EpubException
import app.quokka.engine.position.Locator
import app.quokka.library.CantOpen
import app.quokka.library.EXTRA_BOOK_ID
import app.quokka.library.OpenBook
import app.quokka.library.Problem
import app.quokka.library.Shelf
import app.quokka.library.shortcutBookId
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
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

    data class Reading(val book: OpenBook) : Screen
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
    var resumeAt: Locator? = null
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
        attempt(book.title, current) {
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
    private fun openLast() = load {
        val last = app.library.lastOpened()?.takeUnless { it.finished }
        if (last == null) Screen.Library else attempt(last.title, null) { reading(last.id) }
    }

    /** Opens book [id] from the library, at the reader's place in it. */
    fun open(id: String, title: String) = load {
        val current = state.value as? Screen.Reading
        if (current?.book?.id == id) current else attempt(title, current) { reading(id) }
    }

    /** Puts the open book away and shows the library. The reader view saves its place as it goes. */
    fun close() {
        loading?.cancel()
        show(Screen.Library)
    }

    /** Remembers where the reader is in [book]: at [locator], with the end of the book on screen when [atEnd]. */
    fun save(book: OpenBook, locator: Locator, atEnd: Boolean) {
        if ((state.value as? Screen.Reading)?.book === book) resumeAt = locator
        val wordsRead = book.words.before(locator.position)
        app.diskScope.launch {
            app.library.savePosition(book.id, locator, wordsRead, atEnd)
            app.shelf.refresh()
        }
    }

    /** The reader reached the end of [book]. */
    fun finished(book: OpenBook) {
        app.diskScope.launch {
            app.library.finished(book.id)
            app.shelf.refresh()
        }
    }

    private fun open(uri: Uri, declaredType: String?) = load {
        val resolver = app.contentResolver
        // A book being read stays on screen until the new one is ready, and when it can't be opened.
        val reading = state.value as? Screen.Reading
        val name = Shelf.fileName(resolver, uri)
        if (!Shelf.isEpub(resolver, uri, declaredType)) return@load cantOpen(name, Problem.NOT_EPUB, reading)
        attempt(name, reading) {
            // The library stays too while the file is copied; converting it says so.
            if (state.value == Screen.Starting) state.value = Screen.Opening
            val id = (resolver.openInputStream(uri) ?: throw IOException("No content at $uri")).use { app.books.add(it) }
            // Opening the book that is already open keeps it as it is, at the reader's place.
            val opened = if (reading?.book?.id == id) reading else reading(id)
            // Why an earlier file couldn't be opened is old news now.
            app.shelf.dismissCantOpen()
            opened
        }
    }

    /**
     * Opens stored book [id] at its saved place, adding it to the library if it is new. A book that
     * can't be read as a book leaves the library. Runs on the disk dispatcher.
     */
    private fun reading(id: String): Screen.Reading {
        val book = try {
            app.books.open(id) {
                if (state.value !is Screen.Reading) state.value = Screen.Opening
            }
        } catch (e: EpubException) {
            app.shelf.forget(id)
            app.shelf.refresh()
            throw e
        }
        if (id !in app.library) app.library.describe(id, app.shelf.describe(book))
        app.library.opened(id)
        app.shelf.refresh()
        resumeAt = app.library.position(id)
        app.shortcuts.reportUsed(id)
        return Screen.Reading(book)
    }

    /**
     * Runs [work], which opens a book. When the book can't be opened, the reader hears why, under
     * the [name] they know it by, over the book they were [reading] or else over the library.
     */
    private inline fun attempt(name: String, reading: Screen.Reading?, work: () -> Screen): Screen {
        val problem = try {
            return work()
        } catch (e: EpubException) {
            Problem.of(e)
        } catch (_: IOException) {
            Problem.UNREADABLE
        } catch (_: SecurityException) {
            Problem.UNREADABLE
        }
        return cantOpen(name, problem, reading)
    }

    private fun cantOpen(name: String, problem: Problem, reading: Screen.Reading?): Screen {
        app.shelf.report(CantOpen(name, problem))
        return reading ?: Screen.Library
    }

    /** Runs [work] on the disk dispatcher, after the library has been read, and shows the screen it returns. */
    private fun load(work: suspend () -> Screen) {
        loading?.cancel()
        loading = viewModelScope.launch {
            val next = withContext(app.disk) {
                app.shelf.load()
                work()
            }
            show(next)
        }
    }

    private fun show(next: Screen) {
        val previous = (state.value as? Screen.Reading)?.book
        val book = (next as? Screen.Reading)?.book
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
