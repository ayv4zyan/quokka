package app.quokka

import android.content.Intent
import android.graphics.Color
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.quokka.Device.flingForward
import app.quokka.Device.onMain
import app.quokka.Device.openFromAnotherApp
import app.quokka.Device.reader
import app.quokka.Device.screenshot
import app.quokka.Device.settled
import app.quokka.engine.position.Position
import app.quokka.reader.ReentryMark
import app.quokka.reader.layout.Typography
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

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
        onMain { view.jumpTo(Position(8, 2)) }
        settled(view)
        flingForward()
        val here = settled(view).position
        screenshot("relaunch-before")
        Device.writeShared(FILE, "${here.chapter} ${here.block} ${here.offset}")
        // Leaving the app saves the place, as the reader's home gesture would.
        Device.ui.pressHome()
        Device.ui.waitForIdle()
        Thread.sleep(1000)
    }

    @Test
    fun returnAfterKill() {
        assumeTrue(step == "return")
        val (chapter, block, offset) = Device.readShared(FILE)!!.trim().split(' ').map(String::toInt)
        val context = Device.instrumentation.targetContext
        context.startActivity(context.packageManager.getLaunchIntentForPackage(context.packageName)!!.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val view = reader(Books.FRANKENSTEIN_TITLE)
        val now = settled(view).position
        screenshot("relaunch-after")
        assertEquals(Position(chapter, block, offset), now)
        // The line is at the top, just below the status bar and the camera cutout.
        val lineTop = Device.readingTop(view)
        assertEquals(lineTop, onMain { view.lineTopOf(now) })

        // The line where reading stopped carries the re-entry mark in the margin, until a few seconds of reading pass.
        assertEquals(now, onMain { view.markedLine })
        val lineHeight = Device.px(onMain { view.textSizeSp }) * 1.5f
        val marked = markPixels(lineTop, lineHeight.toInt())
        assertTrue("Only $marked accent pixels beside the line", marked > 100)
        screenshot("reentry-mark")
        SystemClock.sleep(ReentryMark.HOLD_MS + 1_500)
        assertEquals(null, onMain { view.markedLine })
        assertEquals(0, markPixels(lineTop, lineHeight.toInt()))
    }

    /** Pixels of the accent color in the left margin beside the line from [top], [height] pixels tall. */
    private fun markPixels(top: Int, height: Int): Int {
        val context = Device.instrumentation.targetContext
        val accent = Typography.Colors.of(context).accent
        val margin = (24 * context.resources.displayMetrics.density).toInt()
        val shot = Device.instrumentation.uiAutomation.takeScreenshot()
        var count = 0
        for (x in 0 until margin) {
            for (y in top until top + height) {
                val pixel = shot.getPixel(x, y)
                val distance = abs(Color.red(pixel) - Color.red(accent)) + abs(Color.green(pixel) - Color.green(accent)) + abs(Color.blue(pixel) - Color.blue(accent))
                if (distance < 24) count++
            }
        }
        shot.recycle()
        return count
    }

    private companion object {
        const val FILE = "relaunch-position.txt"
    }
}
