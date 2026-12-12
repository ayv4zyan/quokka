package app.quokka.style

import android.content.Context
import androidx.annotation.ColorRes
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import app.quokka.R
import app.quokka.reader.layout.Typography

/**
 * Quokka's own palette on everything around the text: the library, the sheets, the bars. It is
 * the same on every phone, never the wallpaper's, and built from the reading page's colors (see
 * art/palette.py). Light or dark follows the configuration, which carries the reader's theme, so
 * it changes live with it.
 */
@Composable
fun QuokkaTheme(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val uiMode = LocalConfiguration.current.uiMode
    val scheme = remember(context, uiMode) { quokkaColorScheme(context) }
    MaterialTheme(colorScheme = scheme, content = content)
}

/** The reading page's colors in the theme on screen, read again when the theme changes. */
@Composable
fun readingColors(): Typography.Colors {
    val context = LocalContext.current
    val uiMode = LocalConfiguration.current.uiMode
    return remember(context, uiMode) { Typography.Colors.of(context) }
}

/** Every Material role from theme_colors.xml, in the theme [context] is in. */
private fun quokkaColorScheme(context: Context): ColorScheme {
    fun c(@ColorRes id: Int) = Color(context.getColor(id))
    return ColorScheme(
        primary = c(R.color.theme_primary),
        onPrimary = c(R.color.theme_on_primary),
        primaryContainer = c(R.color.theme_primary_container),
        onPrimaryContainer = c(R.color.theme_on_primary_container),
        inversePrimary = c(R.color.theme_inverse_primary),
        secondary = c(R.color.theme_secondary),
        onSecondary = c(R.color.theme_on_secondary),
        secondaryContainer = c(R.color.theme_secondary_container),
        onSecondaryContainer = c(R.color.theme_on_secondary_container),
        tertiary = c(R.color.theme_tertiary),
        onTertiary = c(R.color.theme_on_tertiary),
        tertiaryContainer = c(R.color.theme_tertiary_container),
        onTertiaryContainer = c(R.color.theme_on_tertiary_container),
        background = c(R.color.theme_background),
        onBackground = c(R.color.theme_on_background),
        surface = c(R.color.theme_surface),
        onSurface = c(R.color.theme_on_surface),
        surfaceVariant = c(R.color.theme_surface_variant),
        onSurfaceVariant = c(R.color.theme_on_surface_variant),
        surfaceTint = c(R.color.theme_surface_tint),
        inverseSurface = c(R.color.theme_inverse_surface),
        inverseOnSurface = c(R.color.theme_inverse_on_surface),
        error = c(R.color.theme_error),
        onError = c(R.color.theme_on_error),
        errorContainer = c(R.color.theme_error_container),
        onErrorContainer = c(R.color.theme_on_error_container),
        outline = c(R.color.theme_outline),
        outlineVariant = c(R.color.theme_outline_variant),
        scrim = c(R.color.theme_scrim),
        surfaceBright = c(R.color.theme_surface_bright),
        surfaceDim = c(R.color.theme_surface_dim),
        surfaceContainer = c(R.color.theme_surface_container),
        surfaceContainerHigh = c(R.color.theme_surface_container_high),
        surfaceContainerHighest = c(R.color.theme_surface_container_highest),
        surfaceContainerLow = c(R.color.theme_surface_container_low),
        surfaceContainerLowest = c(R.color.theme_surface_container_lowest),
        primaryFixed = c(R.color.theme_primary_fixed),
        primaryFixedDim = c(R.color.theme_primary_fixed_dim),
        onPrimaryFixed = c(R.color.theme_on_primary_fixed),
        onPrimaryFixedVariant = c(R.color.theme_on_primary_fixed_variant),
        secondaryFixed = c(R.color.theme_secondary_fixed),
        secondaryFixedDim = c(R.color.theme_secondary_fixed_dim),
        onSecondaryFixed = c(R.color.theme_on_secondary_fixed),
        onSecondaryFixedVariant = c(R.color.theme_on_secondary_fixed_variant),
        tertiaryFixed = c(R.color.theme_tertiary_fixed),
        tertiaryFixedDim = c(R.color.theme_tertiary_fixed_dim),
        onTertiaryFixed = c(R.color.theme_on_tertiary_fixed),
        onTertiaryFixedVariant = c(R.color.theme_on_tertiary_fixed_variant),
    )
}
