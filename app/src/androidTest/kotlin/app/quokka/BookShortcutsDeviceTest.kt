package app.quokka

import android.graphics.Bitmap
import android.graphics.Color
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.createBitmap
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.quokka.library.ACTION_OPEN_BOOK
import app.quokka.library.EXTRA_BOOK_ID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Exercises Android's shortcut service and opens the intent it returns. */
@RunWith(AndroidJUnit4::class)
class BookShortcutsDeviceTest {
    private val app = QuokkaApp.of(Device.instrumentation.targetContext)
    private val added = mutableListOf<String>()

    @Test
    fun aLauncherShortcutSwitchesToItsBookWhichThenGivesUpItsShortcut() {
        try {
            val first = addBook("The Shortcut Book: A Test", withCover = true)
            val second = addBook("The More Recent Book", withCover = false)
            openOnShelf(first)
            openOnShelf(second)
            // Tapping the app resumes the book read last, so the shortcut is for the other one.
            val shortcut = firstShortcut(first)
            assertEquals("The Shortcut Book", shortcut.shortLabel.toString())
            assertEquals("The Shortcut Book: A Test", shortcut.longLabel.toString())
            assertEquals(ACTION_OPEN_BOOK, shortcut.intent.action)
            assertEquals(first, shortcut.intent.getStringExtra(EXTRA_BOOK_ID))
            assertNoShortcut(second)

            ActivityScenario.launch<MainActivity>(shortcut.intent).use {
                Device.reader("The Shortcut Book: A Test")
                firstShortcut(second)
                assertNoShortcut(first)
            }

            // Removing a book clears its dynamic shortcut from the launcher.
            app.shelf.remove(second)
            assertNoShortcut(second)
        } finally {
            runBlocking(app.disk) {
                for (id in added) {
                    app.shelf.forget(id)
                    app.books.remove(id)
                }
                app.shelf.refresh()
            }
            Device.waitFor {
                ShortcutManagerCompat.getDynamicShortcuts(app).none { it.id in added }.takeIf { it }
            }
        }
    }

    private fun assertNoShortcut(id: String) = Device.waitFor {
        ShortcutManagerCompat.getDynamicShortcuts(app).none { it.id == id }.takeIf { it }
    }

    private fun firstShortcut(id: String): ShortcutInfoCompat = Device.waitFor {
        ShortcutManagerCompat.getDynamicShortcuts(app).firstOrNull { it.id == id && it.rank == 0 }
    }

    private fun openOnShelf(id: String) = runBlocking(app.disk) {
        app.library.opened(id)
        app.shelf.refresh()
    }

    private fun addBook(title: String, withCover: Boolean): String = runBlocking(app.disk) {
        app.shelf.load()
        val id = app.books.add(epub(title, withCover).inputStream())
        added += id
        app.books.open(id).use { book ->
            val facts = app.shelf.describe(book)
            if (withCover) assertNotNull(facts.cover)
            app.library.describe(id, facts)
        }
        app.shelf.refresh()
        id
    }

    private fun epub(title: String, withCover: Boolean): ByteArray {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            fun write(path: String, contents: String) {
                zip.putNextEntry(ZipEntry(path))
                zip.write(contents.toByteArray())
                zip.closeEntry()
            }
            write("META-INF/container.xml", """
                <container xmlns="urn:oasis:names:tc:opendocument:xmlns:container" version="1.0">
                  <rootfiles><rootfile full-path="book.opf" media-type="application/oebps-package+xml"/></rootfiles>
                </container>
            """.trimIndent())
            val cover = if (withCover) """<item id="cover" href="cover.png" media-type="image/png" properties="cover-image"/>""" else ""
            write("book.opf", """
                <package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="uid">
                  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                    <dc:identifier id="uid">urn:uuid:${UUID.randomUUID()}</dc:identifier>
                    <dc:title>$title</dc:title><dc:language>en</dc:language>
                  </metadata>
                  <manifest><item id="chapter" href="chapter.xhtml" media-type="application/xhtml+xml"/>$cover</manifest>
                  <spine><itemref idref="chapter"/></spine>
                </package>
            """.trimIndent())
            write("chapter.xhtml", """
                <html xmlns="http://www.w3.org/1999/xhtml">
                  <head><title>$title</title></head>
                  <body><p>The reader returned to the book right where they had left it.</p></body>
                </html>
            """.trimIndent())
            if (withCover) {
                val bitmap = createBitmap(240, 360)
                bitmap.setPixel(120, 180, Color.BLACK)
                zip.putNextEntry(ZipEntry("cover.png"))
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, zip)
                zip.closeEntry()
                bitmap.recycle()
            }
        }
        return bytes.toByteArray()
    }
}
