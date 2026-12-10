package app.quokka

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.ViewTreeObserver
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import app.quokka.reader.QuokkaScreen
import app.quokka.reader.ReaderViewModel
import app.quokka.reader.Screen

class MainActivity : ComponentActivity() {
    private val viewModel: ReaderViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        // The reading page is light, so the system bars keep dark icons in every system theme.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        // A recreated activity keeps its book in the view model; only a fresh start reads the intent.
        viewModel.start(if (savedInstanceState == null) intent else null)
        setContent { QuokkaScreen(viewModel) }
        keepSplashWhileStarting()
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
