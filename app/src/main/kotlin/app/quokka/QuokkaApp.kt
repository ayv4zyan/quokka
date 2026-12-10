package app.quokka

import android.app.Application
import android.content.Context
import androidx.core.content.edit
import app.quokka.dictionary.Dictionary
import app.quokka.library.Books
import app.quokka.library.Highlights
import app.quokka.library.Library
import app.quokka.library.Shelf
import app.quokka.reader.ReaderView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import java.io.File
import java.io.FileInputStream
import java.nio.channels.FileChannel

class QuokkaApp : Application() {
    val books by lazy { Books(File(filesDir, "books")) }
    val library by lazy { Library(this) }
    val highlights by lazy { Highlights(library) }
    val shelf by lazy { Shelf(books, library, highlights, contentResolver, diskScope) }

    /** The offline English dictionary, read in place from its uncompressed asset. Any thread may use it. */
    val dictionary: Dictionary by lazy {
        assets.openFd(DICTIONARY_ASSET).use { file ->
            FileInputStream(file.fileDescriptor).channel.use { Dictionary(it.map(FileChannel.MapMode.READ_ONLY, file.startOffset, file.declaredLength)) }
        }
    }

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

        /** The asset the build packages the compiled dictionary as. */
        private const val DICTIONARY_ASSET = "dictionary.bin"

        fun of(context: Context) = context.applicationContext as QuokkaApp
    }
}
