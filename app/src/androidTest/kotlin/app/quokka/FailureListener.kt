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
        val name = "failures/${failure.description.testClass.simpleName}.${failure.description.methodName}"
        Device.shell("mkdir -p ${Device.OUTPUT}/failures")
        Device.shell("screencap -p ${Device.OUTPUT}/$name.png")
        runCatching {
            val views = ByteArrayOutputStream().also { Device.ui.dumpWindowHierarchy(it) }
            Device.writeShared("$name.views.xml", views.toString(Charsets.UTF_8.name()))
        }
        val windows = Device.shell("dumpsys window").lines().filter { "mCurrentFocus" in it || "mFocusedApp" in it || "Window #" in it }
        val keyboard = Device.shell("dumpsys input_method").lines().filter { "mInputShown" in it || "mWindowVisible" in it }
        Device.writeShared("$name.system.txt", (listOf(failure.trace) + windows + keyboard).joinToString("\n", postfix = "\n"))
        Device.shell("logcat -d -t 3000 -f ${Device.OUTPUT}/$name.log")
    }
}
