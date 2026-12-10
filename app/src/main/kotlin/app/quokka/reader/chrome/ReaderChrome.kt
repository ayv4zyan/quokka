package app.quokka.reader.chrome

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsIgnoringVisibility
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.quokka.R

/**
 * Everything around the text: the bottom bar in the thumb zone. It comes and goes together with
 * the system bars, and never moves the text.
 *
 * [actions] are the feature buttons at the right of the bar, one per feature.
 */
@Composable
fun ReaderChrome(
    state: ChromeState,
    page: Color,
    onLibrary: () -> Unit,
    modifier: Modifier = Modifier,
    actions: @Composable RowScope.() -> Unit = {},
) {
    // Tags double as resource ids, so UI Automator finds the chrome the way it finds views.
    Box(modifier.fillMaxSize().semantics { testTagsAsResourceId = true }) {
        AnimatedVisibility(
            visible = state.shown && state.ready,
            modifier = Modifier.align(Alignment.BottomCenter),
            enter = slideInVertically(tween(ENTER_MS, easing = EmphasizedDecelerate)) { it } + fadeIn(tween(ENTER_MS / 2)),
            exit = slideOutVertically(tween(EXIT_MS, easing = EmphasizedAccelerate)) { it } + fadeOut(tween(EXIT_MS)),
        ) {
            BottomBar(state, page, onLibrary, actions)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BottomBar(state: ChromeState, page: Color, onLibrary: () -> Unit, actions: @Composable RowScope.() -> Unit) {
    val bar = page.copy(alpha = BAR_ALPHA)
    Column(Modifier.fillMaxWidth()) {
        // The text dissolves into the bar instead of meeting an edge.
        Box(Modifier.fillMaxWidth().height(BAR_FADE).background(Brush.verticalGradient(listOf(bar.copy(alpha = 0f), bar))))
        Surface(color = bar, modifier = Modifier.testTag(TAG_BAR)) {
            Row(
                Modifier
                    .windowInsetsPadding(WindowInsets.navigationBarsIgnoringVisibility)
                    .fillMaxWidth()
                    .height(BAR_HEIGHT)
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onLibrary, modifier = Modifier.testTag(TAG_LIBRARY)) {
                    Icon(painterResource(R.drawable.ic_library), contentDescription = stringResource(R.string.library), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Column(Modifier.weight(1f).padding(horizontal = 8.dp), verticalArrangement = Arrangement.Center) {
                    Text(
                        state.sections[state.section].title,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag(TAG_TITLE),
                    )
                    Text(
                        timeLeft(state.minutesLeft, wholeBook = state.sections.size == 1),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        modifier = Modifier.testTag(TAG_TIME_LEFT),
                    )
                }
                actions()
            }
        }
    }
}

/** "6 min left in chapter": reading time, never pages. */
@Composable
private fun timeLeft(minutes: Int, wholeBook: Boolean): String {
    val shown = minutes.coerceAtLeast(1)
    val time = when {
        shown < 60 -> stringResource(R.string.duration_minutes, shown)
        shown % 60 == 0 -> stringResource(R.string.duration_hours, shown / 60)
        else -> stringResource(R.string.duration_hours_minutes, shown / 60, shown % 60)
    }
    return stringResource(if (wholeBook) R.string.time_left_in_book else R.string.time_left_in_chapter, time)
}

// Material 3 emphasized motion: things arrive decelerating and leave accelerating.
private val EmphasizedDecelerate = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)
private val EmphasizedAccelerate = CubicBezierEasing(0.3f, 0f, 0.8f, 0.15f)
private const val ENTER_MS = 350
private const val EXIT_MS = 200

private const val BAR_ALPHA = 0.96f
private val BAR_HEIGHT = 64.dp
private val BAR_FADE = 20.dp

const val TAG_BAR = "chrome"
const val TAG_LIBRARY = "library"
const val TAG_TITLE = "chapter-title"
const val TAG_TIME_LEFT = "time-left"
