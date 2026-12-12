package app.quokka

import org.junit.runner.notification.Failure
import org.junit.runner.notification.RunListener
import java.io.ByteArrayOutputStream

/**
 * Keeps what the screen and the system looked like when a test failed: a screenshot, the windows'
 * views, which window had focus and whether the keyboard was up, and the log. `scripts/e2e.sh`
 * pulls them into `build/e2e/failures/`, which CI keeps from a failed run.
 */
class FailureListener : RunListener() {
    override fun testFailure(failure: Failure) {
        val className = failure.description.className.substringAfterLast('.')
        val methodName = failure.description.methodName ?: "class"
        val name = "failures/$className.$methodName"
        runCatching { Device.shell("mkdir -p ${Device.OUTPUT}/failures") }
        runCatching { Device.shell("screencap -p ${Device.OUTPUT}/$name.png") }
        runCatching {
            val views = ByteArrayOutputStream().also { Device.ui.dumpWindowHierarchy(it) }
            Device.writeShared("$name.views.xml", views.toString(Charsets.UTF_8.name()))
        }
        runCatching {
            val dump = Device.shell("dumpsys window windows").lines()
            val windows = dump.filter { "mCurrentFocus" in it || "mFocusedApp" in it || "Window #" in it }
            val imeStart = dump.indexOfFirst { it.startsWith("  Window #") && " InputMethod}:" in it }
            val ime = if (imeStart >= 0) {
                val imeEnd = ((imeStart + 1) until dump.size).firstOrNull { dump[it].startsWith("  Window #") } ?: dump.size
                dump.subList(imeStart, imeEnd).filter {
                    "mViewVisibility" in it || "mHasSurface" in it || "mDrawState" in it || "isOnScreen" in it || "isVisible" in it
                }
            } else {
                emptyList()
            }
            Device.writeShared("$name.system.txt", (listOf(failure.trace) + windows + ime).joinToString("\n", postfix = "\n"))
        }
        runCatching { Device.shell("logcat -d -t 3000 -f ${Device.OUTPUT}/$name.log") }
    }
}
