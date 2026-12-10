package app.quokka.style

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import app.quokka.reader.layout.Typography

/**
 * Material You on everything around the text: the library, the sheets, the bar. Light or dark
 * follows the configuration, which carries the reader's theme, so it changes live with it.
 */
@Composable
fun QuokkaTheme(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val scheme = if (isSystemInDarkTheme()) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    MaterialTheme(colorScheme = scheme, content = content)
}

/** The reading page's colors in the theme on screen, read again when the theme changes. */
@Composable
fun readingColors(): Typography.Colors {
    val context = LocalContext.current
    val uiMode = LocalConfiguration.current.uiMode
    return remember(context, uiMode) { Typography.Colors.of(context) }
}
