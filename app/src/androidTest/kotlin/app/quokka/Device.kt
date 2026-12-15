package app.quokka

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PointF
import android.graphics.Rect
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.TypedValue
import android.view.FrameMetrics
import android.view.InputDevice
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.Window
import android.view.WindowInsets
import androidx.activity.ComponentActivity
import androidx.lifecycle.ViewModelProvider
import java.util.Collections
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import app.quokka.engine.position.Locator
import app.quokka.engine.position.Locators
import app.quokka.engine.position.Position
import app.quokka.library.TAG_SHELF
import app.quokka.reader.ReaderView
import app.quokka.reader.ReaderViewModel
import app.quokka.reader.layout.Typography
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore
import kotlin.math.abs

/**
 * Drives the app the way a reader does, from outside: books arrive through content URIs that
 * another app grants, and gestures go through the system's input pipeline.
 */
object Device {
    val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    val ui: UiDevice
        get() {
            configureUiAutomator()
            return UiDevice.getInstance(instrumentation)
        }

    @Volatile private var uiAutomatorConfigured = false

    /**
     * Bounds UI Automator's internal idle and click-ack waits. Default timeouts (10 s idle, 3 s
     * click ack) stall on custom Views (ReaderView/PassageView), blinking cursors, and Compose
     * progress indicators; tests already wait explicitly on the UI state they assert.
     */
    private fun configureUiAutomator() {
        if (uiAutomatorConfigured) return
        Configurator.getInstance().apply {
            waitForIdleTimeout = 500L
            actionAcknowledgmentTimeout = 200L
            scrollAcknowledgmentTimeout = 200L
        }
        uiAutomatorConfigured = true
    }

    /** Where hand-off files go; `scripts/e2e.sh` pulls them into `build/e2e/`. */
    const val OUTPUT = "/data/local/tmp/quokka-e2e"

    private val screenshotsEnabled: Boolean
        get() = InstrumentationRegistry.getArguments().getString("screenshots") != "false"

    private val screenshotWriter = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "e2e-screenshots").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
        }
    }

    /** Caps queued bitmaps so async PNG encoding never spikes emulator RAM. */
    private val screenshotBudget = Semaphore(2)
    @Volatile private var outputDirReady = false
    @Volatile private var downloadIds: Map<String, String>? = null

    /** Runs [command] as the shell user, which is another app as far as Quokka knows, and returns its output. */
    fun shell(command: String): String {
        val output = instrumentation.uiAutomation.executeShellCommand(command)
        return FileInputStream(output.fileDescriptor).use { it.readBytes().toString(Charsets.UTF_8) }.also { output.close() }
    }

    private fun queryDownloadIds(): Map<String, String> {
        val out = shell("content query --uri content://media/external/downloads --projection _id:_display_name")
        val map = HashMap<String, String>()
        for (line in out.lines()) {
            val idStart = line.indexOf("_id=")
            val nameStart = line.indexOf("_display_name=")
            if (idStart >= 0 && nameStart >= 0) {
                val idEnd = line.indexOf(',', idStart).let { if (it > 0) it else line.length }
                val id = line.substring(idStart + 4, idEnd).trim()
                val name = line.substring(nameStart + 14).trim()
                if (name.isNotEmpty() && id.isNotEmpty()) map[name] = id
            }
        }
        return map
    }

    /**
     * Opens [fileName] from Downloads the way Files does: an implicit VIEW intent with a content
     * URI and a read grant. `scripts/e2e.sh` puts the corpus books there. A messenger may label
     * the file with another [type], such as application/octet-stream.
     */
    fun openFromAnotherApp(fileName: String, type: String = "application/epub+zip") {
        val id = downloadIds?.get(fileName) ?: queryDownloadIds().also { downloadIds = it }[fileName]
            ?: error("$fileName is not in Downloads; run scripts/e2e.sh, which puts the test books there")
        shell("am start -a android.intent.action.VIEW -d content://media/external/downloads/$id -t $type --grant-read-uri-permission")
    }

    fun <T> onMain(block: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(block) }
        return result!!.getOrThrow()
    }

    private fun resumedActivity(): Activity? = onMain {
        ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).firstOrNull()
    }

    /** The activity on screen. */
    fun activity(): Activity = resumedActivity() ?: error("No activity on screen")

    /** Waits until the app's activity has actually stopped (ON_STOP delivered) after leaving it. */
    fun waitForStopped(timeoutMs: Long = 5_000) {
        waitFor(timeoutMs) {
            onMain {
                val registry = ActivityLifecycleMonitorRegistry.getInstance()
                registry.getActivitiesInStage(Stage.RESUMED).isEmpty() &&
                    registry.getActivitiesInStage(Stage.STOPPED).isNotEmpty()
            }.takeIf { it }
        }
    }

    /** Waits until the reader shows the book whose title starts with [title] and has laid it out. */
    fun reader(title: String, timeoutMs: Long = 60_000): ReaderView =
        waitFor(timeoutMs, "the reader to lay out \"$title\"") {
            val activity = resumedActivity() ?: return@waitFor null
            onMain {
                activity.findViewById<ReaderView>(R.id.reader)?.takeIf {
                    it.book?.metadata?.title?.startsWith(title) == true && it.currentLocator() != null
                }
            }
        }

    /** Waits for the active activity to expose the new system color after an overlay change. */
    fun activityColor(id: Int): Int? = resumedActivity()?.getColor(id)

    /** Shows [position] with an empty history of reader jumps. */
    fun restoreAt(view: ReaderView, position: Position) = onMain {
        while (view.goBack()) {
            // Each call removes one jump.
        }
        view.restore(Locators.locate(checkNotNull(view.book), position))
    }

    /** Whether the status bar shows over the app on screen. */
    fun statusBarVisible(): Boolean {
        val activity = resumedActivity() ?: return false
        return onMain { activity.window.decorView.rootWindowInsets?.isVisible(WindowInsets.Type.statusBars()) == true }
    }

    /** Waits until the text has stopped moving, and returns where the reader is. */
    fun settled(view: ReaderView): Locator {
        fun state() = onMain {
            val locator = view.currentLocator() ?: return@onMain null
            Triple(locator, view.lineTopOf(locator.position), view.isSettled)
        }
        return waitForStable("the reading line", timeoutMs = 15_000) { state()?.takeIf { it.third } }.first
    }

    /** Where the reader's line sits: below the status bar and the display cutout. */
    fun readingTop(view: ReaderView): Int = onMain {
        val insets = view.rootWindowInsets
        maxOf(
            insets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars()).top,
            insets.getInsets(WindowInsets.Type.displayCutout()).top,
        )
    }

    /** Whether a full line of prose has its midline between rows [top] and [bottom] across the middle third of the screen. */
    fun lineAcross(view: ReaderView, top: Int, bottom: Int): Boolean = onMain {
        val leftX = view.width / 3f
        val rightX = view.width * 2 / 3f
        (top until bottom step 8).any { y ->
            val left = view.positionAt(leftX, y.toFloat()) ?: return@any false
            val right = view.positionAt(rightX, y.toFloat()) ?: return@any false
            if (left.chapter != right.chapter || left.block != right.block || right.offset - left.offset < 5) return@any false
            val center = view.centerOf(left) ?: return@any false
            center.y >= top && center.y < bottom
        }
    }

    /**
     * Time spent on each frame drawn while [action] runs: waiting before the UI thread got to it
     * (the main thread busy elsewhere, such as handling a touch), UI-thread work, and RenderThread
     * work turning it into pixels.
     */
    class Frame(val delayMs: Double, val uiThreadMs: Double, val renderMs: Double, val totalMs: Double)

    fun frames(action: () -> Unit): List<Frame> {
        val activity = resumedActivity() ?: error("No activity on screen")
        val frames = Collections.synchronizedList(ArrayList<Frame>())
        val thread = HandlerThread("frame-metrics").apply { start() }
        val listener = Window.OnFrameMetricsAvailableListener { _, metrics, _ ->
            val ui = metrics.getMetric(FrameMetrics.INPUT_HANDLING_DURATION) + metrics.getMetric(FrameMetrics.ANIMATION_DURATION) +
                metrics.getMetric(FrameMetrics.LAYOUT_MEASURE_DURATION) + metrics.getMetric(FrameMetrics.DRAW_DURATION)
            val render = metrics.getMetric(FrameMetrics.SYNC_DURATION) + metrics.getMetric(FrameMetrics.COMMAND_ISSUE_DURATION) +
                metrics.getMetric(FrameMetrics.SWAP_BUFFERS_DURATION) + metrics.getMetric(FrameMetrics.GPU_DURATION)
            frames += Frame(metrics.getMetric(FrameMetrics.UNKNOWN_DELAY_DURATION) / 1e6, ui / 1e6, render / 1e6, metrics.getMetric(FrameMetrics.TOTAL_DURATION) / 1e6)
        }
        onMain { activity.window.addOnFrameMetricsAvailableListener(listener, Handler(thread.looper)) }
        try {
            action()
        } finally {
            onMain { activity.window.removeOnFrameMetricsAvailableListener(listener) }
            thread.quitSafely()
        }
        return frames.toList()
    }

    fun screenshot(name: String) {
        if (!screenshotsEnabled) return
        val dir = instrumentation.targetContext.getExternalFilesDir("e2e") ?: return
        if (!dir.exists()) dir.mkdirs()
        val bitmap = instrumentation.uiAutomation.takeScreenshot() ?: return
        screenshotBudget.acquire()
        screenshotWriter.execute {
            try {
                FileOutputStream(File(dir, "$name.png")).use { out ->
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                }
            } finally {
                bitmap.recycle()
                screenshotBudget.release()
            }
        }
    }

    /** Waits for any screenshots encoding in the background to finish writing to disk. */
    fun flushScreenshots() {
        if (!screenshotsEnabled) return
        screenshotWriter.submit {}.get()
    }

    private fun ensureOutputDir() {
        if (!outputDirReady) {
            shell("mkdir -p $OUTPUT")
            outputDirReady = true
        }
    }

    /** Leaves [text] in [OUTPUT] for a later test run, which may be in a new process. */
    fun writeShared(name: String, text: String) {
        ensureOutputDir()
        val (output, input) = instrumentation.uiAutomation.executeShellCommandRw("tee $OUTPUT/$name")
        ParcelFileDescriptor.AutoCloseOutputStream(input).use { it.write(text.toByteArray()) }
        ParcelFileDescriptor.AutoCloseInputStream(output).use { it.readBytes() }
    }

    fun readShared(name: String): String? = shell("cat $OUTPUT/$name").takeIf { it.isNotEmpty() && !it.startsWith("cat:") }

    fun px(sp: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sp, instrumentation.targetContext.resources.displayMetrics)

    /**
     * A quick flick up the screen, which flings the book forward. Its touches carry their own times,
     * a few milliseconds apart and already past, and go out together without waiting on the app
     * between down and move, so a busy main thread can't turn the flick into a drag or long press.
     */
    fun flingForward() {
        val x = ui.displayWidth / 2f
        val from = ui.displayHeight * 3 / 4f
        val to = ui.displayHeight / 4f
        val steps = 8
        val down = SystemClock.uptimeMillis() - steps * FLICK_STEP_MS
        touch(down, MotionEvent.ACTION_DOWN, x, from, at = down, sync = false)
        for (step in 1..steps) touch(down, MotionEvent.ACTION_MOVE, x, from + (to - from) * step / steps, at = down + step * FLICK_STEP_MS, sync = false)
        touch(down, MotionEvent.ACTION_UP, x, to, at = down + steps * FLICK_STEP_MS, sync = true)
    }

    private const val FLICK_STEP_MS = 5L

    /** The view model of the activity on screen. */
    fun viewModel(): ReaderViewModel {
        val activity = resumedActivity() as? ComponentActivity ?: error("No activity on screen")
        return onMain { ViewModelProvider(activity)[ReaderViewModel::class.java] }
    }

    /** A finger held still at ([x], [y]) past the long-press timeout, then lifted. */
    fun longPress(x: Float, y: Float) {
        val down = SystemClock.uptimeMillis()
        touch(down, MotionEvent.ACTION_DOWN, x, y)
        try {
            val deadline = down + ViewConfiguration.getLongPressTimeout() + 120L
            while (SystemClock.uptimeMillis() < deadline) {
                pace(40)
                touch(down, MotionEvent.ACTION_MOVE, x, y)
            }
        } finally {
            touch(down, MotionEvent.ACTION_UP, x, y)
        }
    }

    /** A finger put down at [from], moved to [to] at a reader's pace, and lifted; [held] runs while it is still down at [to]. */
    fun drag(from: PointF, to: PointF, held: () -> Unit = {}) {
        val down = SystemClock.uptimeMillis()
        touch(down, MotionEvent.ACTION_DOWN, from.x, from.y)
        val steps = 16
        for (step in 1..steps) {
            pace(12)
            touch(down, MotionEvent.ACTION_MOVE, from.x + (to.x - from.x) * step / steps, from.y + (to.y - from.y) * step / steps)
        }
        repeat(2) {
            pace(60)
            touch(down, MotionEvent.ACTION_MOVE, to.x, to.y)
        }
        // The finger lifts even when a check fails while it is down: a finger left down refuses every later touch.
        try {
            held()
        } finally {
            touch(down, MotionEvent.ACTION_UP, to.x, to.y)
        }
    }

    /** Two quick taps at ([x], [y]), as a double tap. */
    fun doubleTap(x: Float, y: Float) {
        repeat(2) {
            val down = SystemClock.uptimeMillis()
            touch(down, MotionEvent.ACTION_DOWN, x, y)
            pace(30)
            touch(down, MotionEvent.ACTION_UP, x, y)
            pace(60)
        }
    }

    /**
     * Drags the page up by [pixels], or down when they are negative, and holds still before
     * lifting, so the book moves exactly that far and doesn't fling.
     */
    fun readOn(pixels: Int) {
        val x = ui.displayWidth / 2f
        val from = ui.displayHeight * (if (pixels > 0) 3 else 1) / 4f
        val downTime = SystemClock.uptimeMillis()
        touch(downTime, MotionEvent.ACTION_DOWN, x, from)
        val steps = 12
        for (step in 1..steps) {
            touch(downTime, MotionEvent.ACTION_MOVE, x, from - pixels * step / steps.toFloat())
            pace(12)
        }
        repeat(2) {
            pace(40)
            touch(downTime, MotionEvent.ACTION_MOVE, x, from - pixels)
        }
        touch(downTime, MotionEvent.ACTION_UP, x, from - pixels)
    }

    /** Drags the page down by [pixels], slowly enough not to fling, toward the start of the book, as a reader looks back. */
    fun scrollBack(pixels: Int) {
        val x = ui.displayWidth / 2
        val y = ui.displayHeight / 3
        ui.swipe(x, y, x, y + pixels, 40)
    }

    /**
     * A quick tap at ([x], [y]). Both touches go out before the app has read the first, so a main
     * thread busy at that moment still reads a tap, not a finger held down long enough to select.
     */
    fun tap(x: Int, y: Int) {
        val down = SystemClock.uptimeMillis()
        touch(down, MotionEvent.ACTION_DOWN, x.toFloat(), y.toFloat(), at = down, sync = false)
        touch(down, MotionEvent.ACTION_UP, x.toFloat(), y.toFloat(), at = down, sync = false)
    }

    /**
     * One finger's [action] at ([x], [y]) [at] a time, through the system's input pipeline, in the
     * gesture that went down at [downTime]. [sync] waits for the app to have handled it.
     */
    fun touch(downTime: Long, action: Int, x: Float, y: Float, at: Long = SystemClock.uptimeMillis(), sync: Boolean = true) {
        val event = MotionEvent.obtain(downTime, at, action, x, y, 0)
        event.source = InputDevice.SOURCE_TOUCHSCREEN
        check(instrumentation.uiAutomation.injectInputEvent(event, sync)) { "The system refused a touch at ($x, $y)" }
        event.recycle()
    }

    /** Pixels of the accent color in the left margin beside the line from [top], [height] pixels tall: the re-entry mark. */
    fun markPixels(top: Int, height: Int): Int {
        val context = instrumentation.targetContext
        val accent = Typography.Colors.of(context).accent
        val margin = (24 * context.resources.displayMetrics.density).toInt()
        val shot = pixels()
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

    /** The colors on screen now, as a picture to sample. */
    fun pixels(): Bitmap = checkNotNull(instrumentation.uiAutomation.takeScreenshot()) { "No screenshot" }

    /** Starts Quokka the way the launcher does. */
    fun launch() {
        val context = instrumentation.targetContext
        context.startActivity(context.packageManager.getLaunchIntentForPackage(context.packageName)!!.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /** Waits until the library shows. */
    fun library(): UiObject2 = ui.wait(Until.findObject(By.res(TAG_SHELF)), 10_000) ?: error("The library never showed")

    /** Closes any book currently on screen without deleting books from the library. */
    fun closeReader() {
        val app = QuokkaApp.of(instrumentation.targetContext)
        if (resumedActivity() != null) {
            val viewModel = viewModel()
            onMain { viewModel.close() }
        }
        app.shelf.dismissCantOpen()
    }

    /**
     * Empties the library, as before the first start: every book, its files, its place and its
     * highlights. A book on screen is put away first.
     */
    fun emptyLibrary() {
        val app = QuokkaApp.of(instrumentation.targetContext)
        // A book still being added would arrive, or be explained over the screen, in the next test.
        waitFor(CONVERTING_MS) { app.shelf.state.value.adding.isEmpty().takeIf { it } }
        closeReader()
        for (id in app.library.ids() + app.books.ids()) app.shelf.remove(id)
        waitFor(what = "the library to empty") {
            Unit.takeIf { app.library.ids().isEmpty() && app.books.ids().isEmpty() }
        }
    }

    /**
     * How long adding a few books may take: they are converted one at a time, which takes the
     * emulator in CI, drawing in software on two cores, about a minute for Frankenstein and Linear Algebra.
     */
    const val CONVERTING_MS = 180_000L

    /** The InputMethod window's block from WindowManager, or null before any IME window exists. */
    private fun imeWindow(): String? {
        val lines = shell("dumpsys window windows").lines()
        val start = lines.indexOfFirst { it.startsWith("  Window #") && " InputMethod}:" in it }
        if (start < 0) return null
        val end = ((start + 1) until lines.size).firstOrNull { lines[it].startsWith("  Window #") } ?: lines.size
        return lines.subList(start, end).joinToString("\n")
    }

    /**
     * Whether the keyboard window is visible or still hiding, read from WindowManager directly.
     * Calling `dumpsys input_method` asks Gboard to dump its own state and stalls it for seconds.
     */
    fun keyboardShown(): Boolean {
        val ime = imeWindow() ?: return false
        return "mViewVisibility=0x0" in ime || "isVisible=true" in ime || "isOnScreen=true" in ime
    }

    /**
     * Waits until the keyboard has actually drawn on screen. On a fresh emulator Gboard's first
     * frame takes a few seconds; finishing that show before closing a search sheet stops a queued
     * show from landing on the reader afterwards and eating its back press.
     */
    fun keyboardUp(timeoutMs: Long = 15_000) {
        waitFor(timeoutMs) {
            val ime = imeWindow() ?: return@waitFor null
            ("isOnScreen=true" in ime && "isVisible=true" in ime && "mDrawState=HAS_DRAWN" in ime).takeIf { it }
        }
    }

    /** Waits until the keyboard window and its insets are gone, so a back press reaches the app. */
    fun keyboardGone(timeoutMs: Long = 15_000) {
        waitFor(timeoutMs) {
            val insetsGone = resumedActivity()?.let { activity ->
                onMain { activity.window.decorView.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) != true }
            } ?: true
            (insetsGone && !keyboardShown()).takeIf { it }
        }
    }

    /** What [selector] finds on screen, top to bottom, looking again when a list redraws while it's read. */
    fun onScreen(selector: BySelector): List<UiObject2> {
        return waitFor(what = "$selector to finish redrawing") {
            try {
                ui.findObjects(selector).sortedBy { it.visibleBounds.top }
            } catch (_: StaleObjectException) {
                null
            }
        }
    }

    /** Waits for an element to appear and stop moving. */
    fun steadyNode(
        selector: BySelector,
        timeoutMs: Long = 10_000,
        shown: (Rect) -> Boolean = { !it.isEmpty },
    ): UiObject2 {
        waitForStable("$selector to stop moving", timeoutMs) {
            ui.findObject(selector)?.let(::boundsOrNull)?.takeIf(shown)
        }
        return waitFor(what = "$selector to be visible") { ui.findObject(selector) }
    }

    fun boundsOrNull(node: UiObject2): Rect? = try {
        node.visibleBounds
    } catch (_: StaleObjectException) {
        null
    }

    /** Polls an observation until it has held the same non-null value for [stableMs]. */
    fun <T : Any> waitForStable(
        what: String,
        timeoutMs: Long = 10_000,
        stableMs: Long = 150,
        value: () -> T?,
    ): T {
        var last: T? = null
        var since = SystemClock.uptimeMillis()
        return waitFor(timeoutMs, what) {
            val now = value()
            val at = SystemClock.uptimeMillis()
            if (now != last) {
                last = now
                since = at
            }
            now?.takeIf { at - since >= stableMs }
        }
    }

    /** Keeps a finger's injected events at a human cadence. */
    fun pace(ms: Long) {
        require(ms in 1..100)
        SystemClock.sleep(ms)
    }

    /** Checks [holds] throughout an observation window. */
    fun assertStays(forMs: Long, what: String, holds: () -> Boolean) {
        require(forMs >= 0)
        val deadline = SystemClock.uptimeMillis() + forMs
        do {
            check(holds()) { "$what stopped holding during ${forMs} ms" }
            val remaining = deadline - SystemClock.uptimeMillis()
            if (remaining <= 0) return
            SystemClock.sleep(minOf(remaining, 50))
        } while (true)
    }

    private class WaitTimeout(message: String) : IllegalStateException(message)

    fun <T : Any> waitForOrNull(timeoutMs: Long, value: () -> T?): T? = try {
        waitFor(timeoutMs, value = value)
    } catch (_: WaitTimeout) {
        null
    }

    /** Polls [value] until it isn't null, for up to [timeoutMs]. */
    fun <T : Any> waitFor(timeoutMs: Long = 10_000, what: String = "the condition", value: () -> T?): T {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        do {
            value()?.let { return it }
            val remaining = deadline - SystemClock.uptimeMillis()
            if (remaining <= 0) throw WaitTimeout("Waited ${timeoutMs} ms for $what")
            SystemClock.sleep(minOf(remaining, 50))
        } while (true)
    }
}
