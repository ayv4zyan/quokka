package app.quokka

import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.os.Bundle
import android.view.ViewTreeObserver
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.core.graphics.drawable.toDrawable
import app.quokka.reader.ReaderViewModel
import app.quokka.reader.Screen

class MainActivity : ComponentActivity() {
    private val viewModel: ReaderViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        followTheme()
        super.onCreate(savedInstanceState)
        // A recreated activity keeps its book in the view model; only a fresh start reads the intent.
        viewModel.start(if (savedInstanceState == null) intent else null)
        setContent { QuokkaScreen(viewModel) }
        keepSplashWhileStarting()
    }

    /** Light and dark change in place, so the reader keeps their line; the window follows here, Compose by itself. */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        followTheme()
    }

    /**
     * The system bars' icons are dark on a light page and light on a dark one, and the window
     * behind everything is the page's color, so nothing flashes white in the dark.
     */
    private fun followTheme() {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT),
        )
        window.setBackgroundDrawable(getColor(R.color.reading_page).toDrawable())
    }

    /** Leaving the app settles a removal, as undo is no longer on screen. */
    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) QuokkaApp.of(this).shelf.finishRemoval()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        viewModel.start(intent)
    }

    /** The system splash stays until the last book is loaded, so the reader lands straight on their line. */
    private fun keepSplashWhileStarting() {
        val content = findViewById<android.view.View>(android.R.id.content)
        content.viewTreeObserver.addOnPreDrawListener(
            object : ViewTreeObserver.OnPreDrawListener {
                override fun onPreDraw(): Boolean {
                    if (viewModel.screen.value is Screen.Starting) return false
                    content.viewTreeObserver.removeOnPreDrawListener(this)
                    return true
                }
            },
        )
    }
}
