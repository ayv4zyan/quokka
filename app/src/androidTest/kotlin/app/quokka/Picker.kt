package app.quokka

import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import app.quokka.Device.ui
import org.junit.Assert.assertTrue
import java.util.regex.Pattern

/** The system's file picker, driven the way a reader picks books in it. */
object Picker {
    private val app = Pattern.compile(".*documentsui")

    private fun id(name: String) = Pattern.compile(".*:id/$name")

    /**
     * Picks [names] from Downloads in the picker the app just opened: the first with a long press,
     * which starts choosing several, the rest with a tap each, then Select. `scripts/e2e.sh` puts
     * the test books in Downloads.
     */
    fun pickFromDownloads(vararg names: String) {
        assertTrue("The file picker didn't open", ui.wait(Until.hasObject(By.pkg(app)), 10_000))
        openDownloads()
        // The list shows whole names and more of them than the grid.
        if (ui.hasObject(By.desc("List view"))) act(By.desc("List view")) { it.click() }
        assertTrue("Downloads is empty", ui.wait(Until.hasObject(By.res(id("item_root"))), 5_000))
        for ((picked, name) in names.withIndex()) {
            var count: UiObject2? = null
            for (attempt in 1..3) {
                retrying {
                    val item = find(name)
                    if (picked == 0) item.longClick() else item.click()
                }
                count = ui.wait(Until.findObject(By.res(id("action_bar_title")).textStartsWith("${picked + 1} ")), 2_500)
                if (count != null) break
            }
            assertTrue("$name wasn't picked", count != null)
        }
        act(By.res(id("action_menu_select"))) { it.click() }
        assertTrue("The file picker didn't close", ui.wait(Until.gone(By.pkg(app)), 10_000))
    }

    /** Opens the Downloads root and waits until the navigation drawer is gone and Downloads is showing. */
    private fun openDownloads() {
        repeat(ATTEMPTS) {
            if (!ui.hasObject(By.res(id("drawer_roots")))) {
                if (inDownloads()) return
                act(By.desc("Show roots")) { it.click() }
                ui.wait(Until.hasObject(By.res(id("drawer_roots"))), 5_000)
            }
            val downloads = waitForStable(By.res("android:id/title").text("Downloads"))
            if (downloads != null) {
                retrying { ui.findObject(By.res("android:id/title").text("Downloads"))?.click() }
            }
            if (ui.wait(Until.gone(By.res(id("drawer_roots"))), 3_000) &&
                ui.wait(Until.hasObject(By.res(id("dir_list"))), 5_000) &&
                inDownloads()
            ) {
                return
            }
        }
        error("Downloads didn't open")
    }

    private fun inDownloads(): Boolean {
        if (ui.hasObject(By.res(id("drawer_roots")))) return false
        return ui.findObject(By.res(id("toolbar")))?.hasObject(By.text("Downloads")) == true ||
            ui.hasObject(By.res(id("header_title")).textContains("Downloads")) ||
            ui.hasObject(By.res(id("breadcrumb_text")).text("Downloads"))
    }

    /** Waits for [selector] to appear and stop moving (e.g. while the roots drawer slides in). */
    private fun waitForStable(selector: BySelector): UiObject2? {
        Device.waitForOrNull(5_000) { ui.findObject(selector) } ?: return null
        return Device.steadyNode(selector, timeoutMs = 5_000)
    }

    /** The file named [name] in the list, scrolled clear of the toolbar and bottom edge. */
    private fun find(name: String): UiObject2 {
        val list = ui.findObject(By.res(id("dir_list")))
        var file = ui.findObject(By.text(name))
        if (file == null) {
            file = list.scrollUntil(Direction.DOWN, Until.findObject(By.text(name)))
                ?: list.scrollUntil(Direction.UP, Until.findObject(By.text(name)))
                ?: error("$name is not in Downloads; run scripts/e2e.sh, which puts the test books there")
            file = Device.steadyNode(By.text(name))
        }
        // dir_list runs behind the toolbar/action bar, and a name near either edge may be covered or clipped.
        val topBar = (ui.findObject(By.res(id("action_mode_bar"))) ?: ui.findObject(By.res(id("toolbar"))))?.visibleBounds?.bottom
            ?: list.visibleBounds.top
        if (file.visibleBounds.bottom > list.visibleBounds.bottom - EDGE) {
            list.scroll(Direction.DOWN, 0.3f)
            return Device.steadyNode(By.text(name))
        }
        if (file.visibleBounds.top < topBar + EDGE) {
            list.scroll(Direction.UP, 0.3f)
            return Device.steadyNode(By.text(name))
        }
        return file
    }

    /** Does [action] to what [selector] finds once it shows, looking again when the picker redraws it meanwhile. */
    private fun act(selector: BySelector, action: (UiObject2) -> Unit) = retrying {
        action(ui.wait(Until.findObject(selector), 5_000) ?: error("Nothing matches $selector in the picker"))
    }

    private fun retrying(action: () -> Unit) {
        repeat(ATTEMPTS) { attempt ->
            try {
                return action()
            } catch (e: StaleObjectException) {
                if (attempt == ATTEMPTS - 1) throw e
            }
        }
    }

    private const val EDGE = 120
    private const val ATTEMPTS = 5
}
