package app.quokka.reader

import android.app.Application
import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.annotation.StringRes
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.quokka.QuokkaApp
import app.quokka.R
import app.quokka.engine.epub.EpubException
import app.quokka.engine.position.Locator
import app.quokka.library.Library
import app.quokka.library.OpenBook
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

sealed interface Screen {
    /** Loading the last book; the system splash stays up meanwhile. */
    data object Starting : Screen

    /** No book yet. */
    data object Welcome : Screen

    /** Copying or converting a book; shown only when that takes a moment. */
    data object Opening : Screen

    data class Reading(val book: OpenBook) : Screen

    data class CantOpen(val problem: Problem, val lastBook: Library.Shelved?) : Screen
}

/** Why a file can't be read, in the words the reader sees. */
enum class Problem(@param:StringRes val message: Int) {
    FIXED_LAYOUT(R.string.problem_fixed_layout),
    DRM(R.string.problem_drm),
    DAMAGED(R.string.problem_damaged),
    EMPTY(R.string.problem_empty),
    NOT_EPUB(R.string.problem_not_epub),
    UNREADABLE(R.string.problem_unreadable),
}

/** Opens books from other apps and from the last session, and keeps the reader's place. */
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

    /** Opens the book [intent] carries, or on the first start without one, the book read last. */
    fun start(intent: Intent?) {
        val uri = intent?.let(::bookIn)
        if (uri != null) {
            open(uri, intent.type)
        } else if (!started) {
            openLast()
        }
        started = true
    }

    fun openLast() = load {
        val last = app.library.lastOpened()
        if (last == null) Screen.Welcome else open(last.id)
    }

    /** Puts the open book away and shows the welcome screen. The reader view saves its place as it goes. */
    fun close() {
        loading?.cancel()
        show(Screen.Welcome)
    }

    /** Remembers where the reader is in book [id]. */
    fun save(id: String, locator: Locator) {
        if ((state.value as? Screen.Reading)?.book?.id == id) resumeAt = locator
        app.diskScope.launch { app.library.savePosition(id, locator) }
    }

    private fun open(uri: Uri, declaredType: String?) = load {
        val resolver = app.contentResolver
        val type = declaredType ?: resolver.getType(uri)
        if (type != EPUB_TYPE && displayName(resolver, uri)?.endsWith(".epub", ignoreCase = true) != true) {
            return@load Screen.CantOpen(Problem.NOT_EPUB, app.library.lastOpened())
        }
        // A book being read stays on screen until the new one is ready.
        val reading = state.value as? Screen.Reading
        if (reading == null) state.value = Screen.Opening
        val id = (resolver.openInputStream(uri) ?: throw IOException("No content at $uri")).use { app.books.add(it) }
        // Opening the book that is already open keeps it as it is, at the reader's place.
        if (reading?.book?.id == id) reading else open(id)
    }

    /** Opens stored book [id] at its saved place. Runs on the disk dispatcher. */
    private fun open(id: String): Screen {
        val book = app.books.open(id) { state.value = Screen.Opening }
        app.library.opened(id, book.book.metadata.title)
        resumeAt = app.library.position(id)
        return Screen.Reading(book)
    }

    private fun load(work: suspend () -> Screen) {
        loading?.cancel()
        loading = viewModelScope.launch {
            val next = withContext(app.disk) {
                try {
                    work()
                } catch (e: EpubException) {
                    Screen.CantOpen(problemOf(e), app.library.lastOpened())
                } catch (_: IOException) {
                    Screen.CantOpen(Problem.UNREADABLE, app.library.lastOpened())
                } catch (_: SecurityException) {
                    Screen.CantOpen(Problem.UNREADABLE, app.library.lastOpened())
                }
            }
            show(next)
        }
    }

    private fun show(next: Screen) {
        val previous = (state.value as? Screen.Reading)?.book
        state.value = next
        if (previous != null && previous !== (next as? Screen.Reading)?.book) previous.close()
    }

    override fun onCleared() {
        (state.value as? Screen.Reading)?.book?.close()
    }

    private companion object {
        const val EPUB_TYPE = "application/epub+zip"

        fun bookIn(intent: Intent): Uri? = when (intent.action) {
            Intent.ACTION_VIEW -> intent.data
            Intent.ACTION_SEND -> intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java) ?: intent.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.uri
            else -> null
        }

        fun displayName(resolver: ContentResolver, uri: Uri): String? =
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            } ?: uri.lastPathSegment

        fun problemOf(e: EpubException) = when (e) {
            is EpubException.FixedLayout -> Problem.FIXED_LAYOUT
            is EpubException.DrmProtected -> Problem.DRM
            is EpubException.Empty -> Problem.EMPTY
            is EpubException.NotAnEpub -> Problem.DAMAGED
        }
    }
}
