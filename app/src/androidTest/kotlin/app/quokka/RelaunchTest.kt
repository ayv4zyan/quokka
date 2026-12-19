package app.quokka

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.quokka.Device.flingForward
import app.quokka.Device.onMain
import app.quokka.Device.openFromAnotherApp
import app.quokka.Device.reader
import app.quokka.Device.screenshot
import app.quokka.Device.settled
import app.quokka.engine.position.Position
import app.quokka.pace.ReadingPace
import app.quokka.reader.ReentryMark
import app.quokka.reader.Screen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Relaunching after the process is killed lands on the same line. `scripts/e2e.sh` runs [leave],
 * kills the app, then runs [returnAfterKill] in a new process; each step runs only when asked for.
 */
@RunWith(AndroidJUnit4::class)
class RelaunchTest {
    private val step = InstrumentationRegistry.getArguments().getString("relaunch")

    @Test
    fun leave() {
        assumeTrue(step == "leave")
        openFromAnotherApp(Books.FRANKENSTEIN)
        val view = reader(Books.FRANKENSTEIN_TITLE)
        // One valid fragment before a series of jumps. The process must retain the fragment
        // without counting any of the jumps or time away as reading.
        val id = (Device.viewModel().screen.value as Screen.Reading).book.id
        val record = checkNotNull(QuokkaApp.of(view.context).shelf.paces).record(id)
        var now = 0L
        onMain {
            record.update(ReadingPace())
            checkNotNull(view.pace).clock = { now }
        }
        Device.restoreAt(view, Position(6, 4))
        settled(view)
        onMain { now = 25_000L }
        Device.readOn(view.height / 3)
        settled(view)
        val fragment = Device.waitFor(what = "a reading fragment") { record.value.takeIf { it.elapsed == 25_000 } }
        Device.writeShared(FRAGMENT, fragment.words.toString())
        Device.restoreAt(view, Position(13, 3))
        Device.readOn(-Device.px(12f).toInt())
        val origin = settled(view).position
        val top = checkNotNull(onMain { view.lineTopOf(origin) })
        Device.writeShared(ORIGIN, "${origin.chapter} ${origin.block} ${origin.offset} $top")
        onMain { view.jumpTo(Position(10, 2)) }
        settled(view)
        onMain { view.jumpTo(Position(8, 2)) }
        settled(view)
        flingForward()
        val here = settled(view).position
        val lineTop = checkNotNull(onMain { view.lineTopOf(here) })
        Device.waitFor(what = "the status bar to hide") { Unit.takeUnless { Device.statusBarVisible() } }
        screenshot("relaunch-before")
        val before = textPixels()
        baseline.outputStream().use { before.compress(Bitmap.CompressFormat.PNG, 100, it) }
        before.recycle()
        Device.writeShared(FILE, "${here.chapter} ${here.block} ${here.offset} $lineTop")
        // Leaving the app saves the place, as the reader's home gesture would.
        Device.ui.pressHome()
        Device.waitForStopped()
    }

    @Test
    fun returnAfterKill() {
        assumeTrue(step == "return")
        val (chapter, block, offset, lineTop) = Device.readShared(FILE)!!.trim().split(' ').map(String::toInt)
        val context = Device.instrumentation.targetContext
        context.startActivity(context.packageManager.getLaunchIntentForPackage(context.packageName)!!.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val view = reader(Books.FRANKENSTEIN_TITLE)
        val now = settled(view).position
        val id = (Device.viewModel().screen.value as Screen.Reading).book.id
        val pace = checkNotNull(QuokkaApp.of(context).shelf.paces).record(id).value
        assertEquals(25_000, pace.elapsed)
        assertEquals(Device.readShared(FRAGMENT)!!.trim().toInt(), pace.words)
        Device.waitFor(what = "the status bar to stay hidden on resume") { Unit.takeUnless { Device.statusBarVisible() } }
        screenshot("relaunch-after")
        assertEquals(Position(chapter, block, offset), now)
        assertEquals(lineTop, onMain { view.lineTopOf(now) })

        // The line where reading stopped carries the re-entry mark in the margin, until a few seconds of reading pass.
        assertEquals(now, onMain { view.markedLine })
        val lineHeight = Device.px(onMain { view.textSizeSp }) * 1.5f
        val marked = Device.waitFor { Device.markPixels(lineTop, lineHeight.toInt()).takeIf { it > 100 } }
        assertTrue("Only $marked accent pixels beside the line", marked > 100)
        screenshot("reentry-mark")
        val before = checkNotNull(BitmapFactory.decodeFile(baseline.path))
        val after = textPixels()
        try {
            assertTrue("Text pixels changed after relaunch", before.sameAs(after))
        } finally {
            before.recycle()
            after.recycle()
            baseline.delete()
        }
        Device.waitFor(ReentryMark.HOLD_MS + 1_500, "the re-entry mark to fade") {
            Unit.takeIf { onMain { view.markedLine } == null && Device.markPixels(lineTop, lineHeight.toInt()) == 0 }
        }

        // Both steps survived the process, including a partially scrolled first screen.
        Device.ui.pressBack()
        assertEquals(Position(10, 2), settled(view).position)
        Device.ui.pressBack()
        val (c, b, o, y) = Device.readShared(ORIGIN)!!.trim().split(' ').map(String::toInt)
        val origin = Position(c, b, o)
        assertEquals(origin, settled(view).position)
        assertEquals(y, onMain { view.lineTopOf(origin) })
        assertEquals(origin, onMain { view.markedLine })
        assertTrue(!onMain { view.goBack() })
    }

    private val baseline get() = File(Device.instrumentation.targetContext.cacheDir, "relaunch-text.png")

    /** The whole text column, leaving the re-entry mark in the margin out of the comparison. */
    private fun textPixels(): Bitmap {
        val screen = Device.pixels()
        val inset = screen.width / 20
        val text = Bitmap.createBitmap(screen, inset, 0, screen.width - 2 * inset, screen.height)
        screen.recycle()
        return text
    }

    private companion object {
        const val FRAGMENT = "relaunch-pace.txt"
        const val ORIGIN = "relaunch-origin.txt"
        const val FILE = "relaunch-position.txt"
    }
}
