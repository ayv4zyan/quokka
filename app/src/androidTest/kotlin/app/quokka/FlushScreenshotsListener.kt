package app.quokka

import org.junit.runner.Result
import org.junit.runner.notification.RunListener

/** Flushes any screenshots still encoding on the background writer thread before the instrumentation process exits. */
class FlushScreenshotsListener : RunListener() {
    override fun testRunFinished(result: Result) {
        Device.flushScreenshots()
    }
}
