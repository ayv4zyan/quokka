package app.quokka

import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.quokka.library.ACTION_OPEN_BOOK
import app.quokka.library.EXTRA_BOOK_ID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith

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
        val id = app.books.add(Books.epub(title, withCover).inputStream())
        added += id
        app.books.open(id).use { book ->
            val facts = app.shelf.describe(book)
            if (withCover) assertNotNull(facts.cover)
            app.library.describe(id, facts)
        }
        app.shelf.refresh()
        id
    }
}
