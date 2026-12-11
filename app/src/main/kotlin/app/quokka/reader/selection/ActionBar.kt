package app.quokka.reader.selection

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsIgnoringVisibility
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import app.quokka.R
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/**
 * The selection's actions, in a bar floating just below the handle the finger let go of: a short
 * move for the thumb however long the selection is, not at the bottom of the screen, where the
 * selecting hand rests. The bar shows once the selection is at rest, fades while the text under it
 * moves, as Android's own text toolbar does, and comes back where the text stops.
 *
 * [anchor] is where the selection is in the window; [resting] is false while the sheet rises and
 * the text may move with it. [sheetTop] is the sheet's top row in this layout while it is up, so
 * the bar stays above it. [onFit] hears how many of the actions fit on the bar; the others wait
 * behind the more button, which [onMore] opens, with the other apps when [more] is true.
 * [onHeight] hears the room the bar takes under the selection, and [focus] takes TalkBack's focus
 * for a selection with no sheet.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FloatingActions(
    content: SheetContent?,
    anchor: SelectionAnchor?,
    resting: Boolean,
    sheetTop: () -> Float?,
    more: Boolean,
    exploring: Boolean,
    onFit: (Int) -> Unit,
    onHeight: (Int) -> Unit,
    onAction: (SheetContent, Action) -> Unit,
    onMore: () -> Unit,
) {
    // The last selection's actions stay on the bar while it fades away.
    val kept = remember { arrayOfNulls<SheetContent>(1) }
    if (content != null) kept[0] = content
    val actions = content ?: kept[0] ?: return

    // Where the bar shows, or null while it is hidden, and where it last showed, to fade out there.
    var placed by remember { mutableStateOf<SelectionAnchor?>(null) }
    var faded by remember { mutableStateOf<SelectionAnchor?>(null) }
    var shownFor by remember { mutableStateOf<SheetContent?>(null) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(content, anchor, resting) {
        val wanted = anchor.takeIf { content != null && resting }
        if (wanted == placed) return@LaunchedEffect
        placed = null
        if (wanted == null) return@LaunchedEffect
        // A new selection shows its actions at once; one that moved waits until the text holds still.
        val first = shownFor !== content
        if (!first) delay(STILL_MILLIS)
        placed = wanted
        faded = wanted
        shownFor = content
        if (first && exploring && content?.defines == false) {
            withFrameNanos { }
            focus.requestFocus()
        }
    }
    val shown = placed != null
    val alpha by animateFloatAsState(if (shown) 1f else 0f, tween(if (shown) SHOW_MILLIS else HIDE_MILLIS), label = "actions")

    val density = LocalDensity.current
    val insets = WindowInsets.systemBarsIgnoringVisibility.union(WindowInsets.displayCutout)
    var origin by remember { mutableStateOf(Offset.Zero) }
    Box(Modifier.fillMaxSize().onPlaced { origin = it.positionInWindow() }) {
        Bar(
            actions.plan.actions,
            more = more,
            enabled = shown,
            focus = focus,
            onFit = onFit,
            onAction = { onAction(actions, it) },
            onMore = onMore,
            modifier = Modifier.layout { measurable, constraints ->
                val margin = MARGIN.roundToPx()
                val gap = GAP.roundToPx()
                val placeable = measurable.measure(Constraints(maxWidth = (constraints.maxWidth - 2 * margin).coerceAtLeast(0)))
                onHeight(placeable.height + gap)
                layout(constraints.maxWidth, constraints.maxHeight) {
                    val at = faded ?: return@layout
                    if (alpha == 0f) return@layout
                    val dx = origin.x.roundToInt()
                    val dy = origin.y.roundToInt()
                    val areaTop = insets.getTop(density)
                    val areaBottom = minOf(constraints.maxHeight - insets.getBottom(density), sheetTop()?.roundToInt() ?: Int.MAX_VALUE)
                    val local = SelectionAnchor(at.top?.minus(dy), at.bottom?.minus(dy), at.x - dx)
                    val y = barTop(local, placeable.height, gap, areaTop, areaBottom)
                    val x = barLeft(local.x, placeable.width, margin, constraints.maxWidth - margin)
                    placeable.placeWithLayer(x, y) {
                        this.alpha = alpha
                        val scale = SHOWN_FROM + (1 - SHOWN_FROM) * alpha
                        scaleX = scale
                        scaleY = scale
                    }
                }
            },
        )
    }
}

/** The bar: as many actions as fit, the likeliest first, and the more button when anything waits behind it. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun Bar(
    actions: List<Action>,
    more: Boolean,
    enabled: Boolean,
    focus: FocusRequester,
    onFit: (Int) -> Unit,
    onAction: (Action) -> Unit,
    onMore: () -> Unit,
    modifier: Modifier,
) {
    Surface(
        modifier.semantics { testTagsAsResourceId = true }.testTag("selection-actions"),
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shadowElevation = 6.dp,
    ) {
        Layout(
            content = {
                for ((i, action) in actions.withIndex()) {
                    ActionButton(
                        action.icon,
                        stringResource(action.label),
                        enabled,
                        (if (i == 0) Modifier.focusRequester(focus) else Modifier).testTag("action-${action.name.lowercase()}"),
                    ) { onAction(action) }
                }
                ActionButton(R.drawable.ic_more, stringResource(R.string.action_more), enabled, Modifier.testTag("action-more"), onMore)
            },
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
        ) { measurables, constraints ->
            val loose = constraints.copy(minWidth = 0, minHeight = 0)
            val placeables = measurables.map { it.measure(loose) }
            val buttons = placeables.dropLast(1)
            val moreButton = placeables.last()
            val count = fitting(buttons.map { it.width }, moreButton.width, constraints.maxWidth, more)
            onFit(count)
            val shown = buttons.take(count) + listOfNotNull(moreButton.takeIf { more || count < buttons.size })
            val height = shown.maxOf { it.height }
            layout(shown.sumOf { it.width }, height) {
                var x = 0
                for (placeable in shown) {
                    placeable.place(x, (height - placeable.height) / 2)
                    x += placeable.width
                }
            }
        }
    }
}

/**
 * One action, as its icon. A long-press names it in a tooltip above the finger, for a reader who
 * doesn't know an icon yet, and TalkBack says its name.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ActionButton(@DrawableRes icon: Int, label: String, enabled: Boolean, modifier: Modifier, onClick: () -> Unit) {
    TooltipBox(
        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above),
        tooltip = { PlainTooltip { Text(label) } },
        state = rememberTooltipState(),
        enableUserInput = enabled,
    ) {
        Box(
            modifier
                .size(52.dp)
                .clip(CircleShape)
                .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            Icon(painterResource(icon), contentDescription = label, tint = MaterialTheme.colorScheme.onSurface)
        }
    }
}

internal val Action.icon: Int
    @DrawableRes get() = when (this) {
        Action.TRANSLATE -> R.drawable.ic_translate
        Action.HIGHLIGHT -> R.drawable.ic_action_highlight
        Action.REMOVE_HIGHLIGHT -> R.drawable.ic_remove_highlight
        Action.COPY -> R.drawable.ic_copy
        Action.SHARE -> R.drawable.ic_action_share
    }

internal val Action.label: Int
    @StringRes get() = when (this) {
        Action.TRANSLATE -> R.string.action_translate
        Action.HIGHLIGHT -> R.string.action_highlight
        Action.REMOVE_HIGHLIGHT -> R.string.action_remove_highlight
        Action.COPY -> R.string.action_copy
        Action.SHARE -> R.string.action_share
    }

/** Room between the bar and the text, and between the bar and the screen's sides. */
private val GAP = 8.dp
private val MARGIN = 8.dp

/** How long the text holds still before the bar comes back over it. */
private const val STILL_MILLIS = 120L

private const val SHOW_MILLIS = 150
private const val HIDE_MILLIS = 100

/** The bar grows into place from this share of its size. */
private const val SHOWN_FROM = 0.92f
