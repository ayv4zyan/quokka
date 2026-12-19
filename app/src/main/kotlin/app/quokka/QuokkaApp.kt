package app.quokka

import android.app.Application
import android.app.UiModeManager
import android.content.Context
import app.quokka.dictionary.Dictionary
import app.quokka.library.BookShortcuts
import app.quokka.library.Books
import app.quokka.library.Highlights
import app.quokka.library.Library
import app.quokka.library.Shelf
import app.quokka.reader.selection.TextAppsCache
import app.quokka.style.Fonts
import app.quokka.style.ReadingStyle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileInputStream
import java.nio.channels.FileChannel

class QuokkaApp : Application() {
    override fun onCreate() {
        super.onCreate()
        val night = resources.configuration.isNightModeActive
        // The reader's face loads beside the last book, so the first page draws without waiting for it.
        CoroutineScope(Dispatchers.Default).launch {
            style.reconcile(night)
            fonts.of(style.face.value)
            shortcuts
        }
    }

    val books by lazy { Books(File(filesDir, "books")) }
    val library by lazy { Library(this) }
    val highlights by lazy { Highlights(library) }
    val shelf by lazy {
        // The adaptive estimator is under reader validation. Releases retain the fixed estimate.
        val paceFolder = if (BuildConfig.DEBUG) File(noBackupFilesDir, "pace") else null
        Shelf(books, library, highlights, contentResolver, diskScope, paceFolder)
    }
    val shortcuts by lazy { BookShortcuts(this, ::shelf) }

    /** The offline English dictionary, read in place from its uncompressed asset. Any thread may use it. */
    val dictionary: Dictionary by lazy {
        assets.openFd(DICTIONARY_ASSET).use { file ->
            FileInputStream(file.fileDescriptor).channel.use { Dictionary(it.map(FileChannel.MapMode.READ_ONLY, file.startOffset, file.declaredLength)) }
        }
    }

    /** Other apps' text actions and icons, kept ready so the selection sheet opens without waiting on the package manager. */
    val textApps by lazy { TextAppsCache(this) }

    /** Disk work runs one task at a time, so a position being saved is never read back half-written. */
    val disk = Dispatchers.IO.limitedParallelism(1)
    val diskScope = CoroutineScope(SupervisorJob() + disk)

    /** The reader's text size, typeface and theme, the same in every book. */
    val style by lazy { ReadingStyle(getSharedPreferences("reader", MODE_PRIVATE), getSystemService(UiModeManager::class.java)) }

    /** The bundled typefaces, each loaded the first time it is drawn. */
    val fonts by lazy { Fonts(resources) }

    companion object {
        /** The asset the build packages the compiled dictionary as. */
        private const val DICTIONARY_ASSET = "dictionary.bin"

        fun of(context: Context) = context.applicationContext as QuokkaApp
    }
}
