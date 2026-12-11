package app.quokka

import android.graphics.Color
import android.graphics.Rect
import android.os.SystemClock
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import app.quokka.Device.ui
import org.junit.Assert.assertNull

/** The fullscreen picture viewer, watched the way a reader sees it: a picture on black. */
object Viewing {
    fun viewer(): UiObject2 = checkNotNull(ui.wait(Until.findObject(By.res("picture-viewer")), 5_000)) {
        "The picture never opened"
    }

    fun viewerGone() {
        val deadline = SystemClock.uptimeMillis() + 5_000
        while (SystemClock.uptimeMillis() < deadline) {
            if (ui.findObject(By.res("picture-viewer")) == null) return
            SystemClock.sleep(100)
        }
        assertNull("The picture stayed open", ui.findObject(By.res("picture-viewer")))
    }

    /** Waits until the picture stops moving, and returns where on screen it is: what isn't black. */
    fun still(): Rect {
        var last = Rect()
        var since = SystemClock.uptimeMillis()
        val deadline = since + 8_000
        while (SystemClock.uptimeMillis() < deadline) {
            SystemClock.sleep(50)
            val now = pictureOnScreen()
            if (now != last) {
                last = now
                since = SystemClock.uptimeMillis()
            } else if (SystemClock.uptimeMillis() - since > 200) {
                return now
            }
        }
        error("The picture never stopped moving")
    }

    /** The smallest rectangle holding everything that isn't black, below the status bar and above the navigation bar. */
    private fun pictureOnScreen(): Rect {
        val pixels = Device.pixels()
        try {
            val bars = Device.px(48f).toInt()
            val found = Rect(pixels.width, pixels.height, 0, 0)
            for (y in bars until pixels.height - bars step 6) {
                for (x in 0 until pixels.width step 6) {
                    if (!black(pixels.getPixel(x, y))) found.union(x, y)
                }
            }
            return found
        } finally {
            pixels.recycle()
        }
    }

    fun isBlack(x: Int, y: Int): Boolean {
        val pixels = Device.pixels()
        return try {
            black(pixels.getPixel(x, y))
        } finally {
            pixels.recycle()
        }
    }

    private fun black(color: Int) = Color.red(color) + Color.green(color) + Color.blue(color) < 40
}
