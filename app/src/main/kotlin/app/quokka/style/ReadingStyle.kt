package app.quokka.style

import android.app.UiModeManager
import android.content.SharedPreferences
import androidx.annotation.StringRes
import androidx.core.content.edit
import app.quokka.R
import app.quokka.reader.ReaderView
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Light or dark: following the phone, or always one of them. */
enum class Theme(@StringRes val label: Int, val nightMode: Int) {
    AUTO(R.string.theme_auto, UiModeManager.MODE_NIGHT_AUTO),
    LIGHT(R.string.theme_light, UiModeManager.MODE_NIGHT_NO),
    DARK(R.string.theme_dark, UiModeManager.MODE_NIGHT_YES),
}

/**
 * The reader's style, the same in every book: the text size they pinched, their typeface, and
 * light or dark. It is the whole settings budget.
 *
 * The theme is handed to the system as the app's own night mode, so everything Android draws for
 * the app follows it: resources, the window, the splash screen at the next start. A change
 * arrives as a configuration change that the activity handles in place.
 */
class ReadingStyle(private val prefs: SharedPreferences, private val uiModes: UiModeManager) {
    /** Body text size in scale-independent pixels, set by pinching the text. */
    var textSizeSp: Float
        get() = prefs.getFloat(TEXT_SIZE, ReaderView.DEFAULT_TEXT_SIZE)
        set(value) = prefs.edit { putFloat(TEXT_SIZE, value) }

    private val faceState = MutableStateFlow(read(FACE, Face.DEFAULT))
    val face: StateFlow<Face> = faceState

    private val themeState = MutableStateFlow(read(THEME, Theme.AUTO))
    val theme: StateFlow<Theme> = themeState

    fun choose(face: Face) {
        prefs.edit { putString(FACE, face.name) }
        faceState.value = face
    }

    fun choose(theme: Theme) {
        prefs.edit { putString(THEME, theme.name) }
        themeState.value = theme
        uiModes.setApplicationNightMode(theme.nightMode)
    }

    /**
     * Hands the reader's theme back to the system when the app starts [night] or not against it.
     * The system keeps the app's night mode apart from the app's data, so a reader's style
     * restored from a backup on a new phone arrives without it.
     */
    fun reconcile(night: Boolean) {
        val theme = themeState.value
        if (theme != Theme.AUTO && night != (theme == Theme.DARK)) uiModes.setApplicationNightMode(theme.nightMode)
    }

    private inline fun <reified T : Enum<T>> read(key: String, default: T): T =
        prefs.getString(key, null)?.let { name -> enumValues<T>().firstOrNull { it.name == name } } ?: default

    private companion object {
        const val TEXT_SIZE = "text_size_sp"
        const val FACE = "face"
        const val THEME = "theme"
    }
}
