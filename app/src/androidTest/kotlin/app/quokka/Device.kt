package app.quokka

import android.app.Activity
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.TypedValue
import android.view.WindowInsets
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.test.uiautomator.UiDevice
import app.quokka.engine.position.Locator
import app.quokka.reader.ReaderView
import java.io.FileInputStream

/**
 * Drives the app the way a reader does, from outside: books arrive through content URIs that
 * another app grants, and gestures go through the system's input pipeline.
 */
object Device {
    val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    val ui: UiDevice get() = UiDevice.getInstance(instrumentation)

    /** Where screenshots and hand-off files go; `scripts/e2e.sh` pulls them into `build/e2e/`. */
    const val OUTPUT = "/data/local/tmp/quokka-e2e"

    /** Runs [command] as the shell user, which is another app as far as Quokka knows, and returns its output. */
    fun shell(command: String): String {
        val output = instrumentation.uiAutomation.executeShellCommand(command)
        return FileInputStream(output.fileDescriptor).use { it.readBytes().toString(Charsets.UTF_8) }.also { output.close() }
    }

    /**
     * Opens [fileName] from Downloads the way Files does: an implicit VIEW intent with a content
     * URI and a read grant. `scripts/e2e.sh` puts the corpus books there.
     */
    fun openFromAnotherApp(fileName: String) {
        val row = shell("content query --uri content://media/external/downloads --projection _id:_display_name")
            .lines().firstOrNull { it.endsWith("_display_name=$fileName") }
            ?: error("$fileName is not in Downloads; run scripts/e2e.sh, which puts the test books there")
        val id = row.substringAfter("_id=").substringBefore(',')
        shell("am start -a android.intent.action.VIEW -d content://media/external/downloads/$id -t application/epub+zip --grant-read-uri-permission")
    }

    fun <T> onMain(block: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(block) }
        return result!!.getOrThrow()
    }

    private fun resumedActivity(): Activity? = onMain {
        ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).firstOrNull()
    }

    /** Waits until the reader shows the book whose title starts with [title] and has laid it out. */
    fun reader(title: String, timeoutMs: Long = 60_000): ReaderView {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            val view = resumedActivity()?.let { activity -> onMain { activity.findViewById<ReaderView>(R.id.reader) } }
            if (view != null && onMain { view.book?.metadata?.title?.startsWith(title) == true && view.currentLocator() != null }) return view
            SystemClock.sleep(100)
        }
        error("The reader never showed \"$title\"")
    }

    /** Waits until the text has stopped moving, and returns where the reader is. */
    fun settled(view: ReaderView): Locator {
        fun now() = onMain { view.currentLocator()?.let { it to view.lineTopOf(it.position) } }
        var last = now()
        var stableSince = SystemClock.uptimeMillis()
        val deadline = stableSince + 15_000
        while (SystemClock.uptimeMillis() < deadline) {
            SystemClock.sleep(50)
            val now = now()
            if (now != last) {
                last = now
                stableSince = SystemClock.uptimeMillis()
            } else if (SystemClock.uptimeMillis() - stableSince > 500) {
                return now!!.first
            }
        }
        error("The text never stopped moving")
    }

    /** Where the reader's line sits: below the status bar and the display cutout. */
    fun readingTop(view: ReaderView): Int = onMain {
        val insets = view.rootWindowInsets
        maxOf(
            insets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars()).top,
            insets.getInsets(WindowInsets.Type.displayCutout()).top,
        )
    }

    fun screenshot(name: String) {
        shell("mkdir -p $OUTPUT")
        shell("screencap -p $OUTPUT/$name.png")
    }

    /** Leaves [text] in [OUTPUT] for a later test run, which may be in a new process. */
    fun writeShared(name: String, text: String) {
        shell("mkdir -p $OUTPUT")
        val (output, input) = instrumentation.uiAutomation.executeShellCommandRw("tee $OUTPUT/$name")
        ParcelFileDescriptor.AutoCloseOutputStream(input).use { it.write(text.toByteArray()) }
        ParcelFileDescriptor.AutoCloseInputStream(output).use { it.readBytes() }
    }

    fun readShared(name: String): String? = shell("cat $OUTPUT/$name").takeIf { it.isNotEmpty() && !it.startsWith("cat:") }

    fun px(sp: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sp, instrumentation.targetContext.resources.displayMetrics)

    /** A quick flick up the screen, which flings the book forward. */
    fun flingForward() {
        val x = ui.displayWidth / 2
        ui.swipe(x, ui.displayHeight * 3 / 4, x, ui.displayHeight / 4, 8)
    }
}
