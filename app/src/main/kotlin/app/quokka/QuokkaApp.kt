package app.quokka

import android.app.Application
import android.content.Context
import androidx.core.content.edit
import app.quokka.library.Books
import app.quokka.library.Highlights
import app.quokka.library.Library
import app.quokka.reader.ReaderView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import java.io.File

class QuokkaApp : Application() {
    val books by lazy { Books(File(filesDir, "books")) }
    val library by lazy { Library(this) }
    val highlights by lazy { Highlights(library) }

    /** Disk work runs one task at a time, so a position being saved is never read back half-written. */
    val disk = Dispatchers.IO.limitedParallelism(1)
    val diskScope = CoroutineScope(SupervisorJob() + disk)

    private val prefs by lazy { getSharedPreferences("reader", MODE_PRIVATE) }

    /** The one text size for every book, set by pinching the text. */
    var textSizeSp: Float
        get() = prefs.getFloat(TEXT_SIZE, ReaderView.DEFAULT_TEXT_SIZE)
        set(value) = prefs.edit { putFloat(TEXT_SIZE, value) }

    companion object {
        private const val TEXT_SIZE = "text_size_sp"

        fun of(context: Context) = context.applicationContext as QuokkaApp
    }
}
