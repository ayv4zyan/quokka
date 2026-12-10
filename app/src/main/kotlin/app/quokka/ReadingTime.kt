package app.quokka

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource

/** A reading time as the reader sees it: "6 min", "2 h", "1 h 20 min". Anything left to read takes at least a minute. */
@Composable
fun readingTime(minutes: Int): String {
    val shown = minutes.coerceAtLeast(1)
    return when {
        shown < 60 -> stringResource(R.string.duration_minutes, shown)
        shown % 60 == 0 -> stringResource(R.string.duration_hours, shown / 60)
        else -> stringResource(R.string.duration_hours_minutes, shown / 60, shown % 60)
    }
}
