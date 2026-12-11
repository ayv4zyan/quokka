package app.quokka.reader.selection

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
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
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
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
import kotlin.math.roundToInt

/**
 * The selection's actions, in a bar floating just below the handle the finger let go of: a short
 * move for the thumb however long the selection is, not at the bottom of the screen, where the
 * selecting hand rests. The bar shows as soon as the selection settles, moves with the text as it
 * scrolls, and fades away cleanly when the selection clears or scrolls out of sight.
 *
 * [anchor] reads where the selection is in the window, without composing the bar again on every
 * scroll frame. [sheetTop] reads the sheet's top row in this layout while it is up, so the bar
 * stays above it. [onFit] hears how many of the actions fit on the bar; the others wait behind the
 * more button, which [onMore] opens, with the other apps when [BarActions.hasMore] is true.
 * [onHeight] hears the room the bar needs under the selection, and TalkBack takes focus on the
 * first button once [defines] is false.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FloatingActions(
    actions: BarActions?,
    anchor: () -> SelectionAnchor?,
    sheetTop: () -> Int?,
    exploring: Boolean,
    defines: Boolean?,
    onFit: (Int) -> Unit,
    onHeight: (Int) -> Unit,
    onAction: (BarActions, Action) -> Unit,
    onMore: () -> Unit,
) {
    // The last selection's actions, including its more button, stay unchanged while the bar fades away.
    val kept = remember { arrayOfNulls<BarActions>(1) }
    if (actions != null) kept[0] = actions
    val current = actions ?: kept[0]

    val latestActions by rememberUpdatedState(actions)
    val shownState = remember(anchor) { derivedStateOf { latestActions != null && anchor() != null } }
    val shown = shownState.value
    val alphaState = animateFloatAsState(
        targetValue = if (shown) 1f else 0f,
        animationSpec = tween(
            durationMillis = if (shown) SHOW_MILLIS else HIDE_MILLIS,
            easing = if (shown) LinearOutSlowInEasing else FastOutLinearInEasing,
        ),
        label = "actions",
    )
    val mounted by remember(shownState, alphaState) { derivedStateOf { shownState.value || alphaState.value > 0f } }

    val focus = remember { FocusRequester() }
    LaunchedEffect(actions, defines, exploring) {
        if (exploring && actions != null && defines == false) {
            withFrameNanos { }
            focus.requestFocus()
        }
    }

    val density = LocalDensity.current
    val insets = WindowInsets.systemBarsIgnoringVisibility.union(WindowInsets.displayCutout)
    val origin = remember { mutableStateOf(Offset.Zero) }
    val lastPosition = remember { IntArray(2) }
    val hasPosition = remember { BooleanArray(1) }
    Box(Modifier.fillMaxSize().onPlaced { origin.value = it.positionInWindow() }) {
        if (!mounted || current == null) return@Box
        Bar(
            current.plan.actions,
            more = current.hasMore,
            enabled = shown,
            focus = focus,
            onFit = onFit,
            onAction = { onAction(current, it) },
            onMore = onMore,
            modifier = Modifier.layout { measurable, constraints ->
                val margin = MARGIN.roundToPx()
                val gap = GAP.roundToPx()
                val elevationPx = ELEVATION.toPx()
                val placeable = measurable.measure(Constraints(maxWidth = (constraints.maxWidth - 2 * margin).coerceAtLeast(0)))
                onHeight(placeable.height + 2 * gap)
                layout(constraints.maxWidth, constraints.maxHeight) {
                    val alpha = alphaState.value
                    val at = if (shownState.value) anchor() else null
                    val x: Int
                    val y: Int
                    if (at != null) {
                        val dx = origin.value.x.roundToInt()
                        val dy = origin.value.y.roundToInt()
                        val areaTop = insets.getTop(density)
                        val areaBottom = minOf(constraints.maxHeight - insets.getBottom(density), sheetTop() ?: Int.MAX_VALUE)
                        val local = SelectionAnchor(at.top?.minus(dy), at.bottom?.minus(dy), at.x - dx)
                        y = barTop(local, placeable.height, gap, areaTop, areaBottom)
                        x = barLeft(local.x, placeable.width, margin, constraints.maxWidth - margin)
                        lastPosition[0] = x
                        lastPosition[1] = y
                        hasPosition[0] = true
                    } else {
                        if (!hasPosition[0]) return@layout
                        x = lastPosition[0]
                        y = lastPosition[1]
                    }
                    if (alpha == 0f) return@layout
                    // Shadow, shape, scale and alpha share one layer so the shadow fades smoothly instead of clipping.
                    placeable.placeWithLayer(x, y) {
                        this.alpha = alpha
                        val scale = SHOWN_FROM + (1f - SHOWN_FROM) * alpha
                        scaleX = scale
                        scaleY = scale
                        shape = CircleShape
                        shadowElevation = elevationPx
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
        shadowElevation = 0.dp,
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
private val ELEVATION = 6.dp

private const val SHOW_MILLIS = 120
private const val HIDE_MILLIS = 100

/** The bar grows into place from this share of its size. */
private const val SHOWN_FROM = 0.92f
