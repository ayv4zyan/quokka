package app.quokka.reader.selection

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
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
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.toRect
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.quokka.R
import kotlin.math.roundToInt

/**
 * The selection's actions, in a bar floating just below the handle the finger let go of: a short
 * move for the thumb however long the selection is, not at the bottom of the screen, where the
 * selecting hand rests. The handle's lower half overlaps the bar's top edge, so the bar sits close
 * to the text. Handles stay in front of the bar and a press on one moves it rather than pressing an
 * action. The bar shows as soon as the selection settles, moves with the text as it scrolls, and
 * fades away cleanly when the selection clears or scrolls out of sight.
 *
 * [anchor] reads where the selection is in the window, without composing the bar again on every
 * scroll frame. [sheetTop] reads the sheet's top row in this layout while it is up, so the bar
 * stays above it. [onFit] hears how many of the actions fit on the bar; the others wait behind the
 * more button, which [onMore] opens, with the other apps when [BarActions.hasMore] is true.
 * [onHeight] hears the room the bar needs under the middle of the handle, and TalkBack takes focus
 * on the first button once [defines] is false.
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
    val context = LocalContext.current
    val handles = remember(context) { SelectionHandles(context) }
    val insets = WindowInsets.systemBarsIgnoringVisibility.union(WindowInsets.displayCutout)
    val origin = remember { mutableStateOf(Offset.Zero) }
    val lastPosition = remember { IntArray(2) }
    val hasPosition = remember { BooleanArray(1) }
    val barSize = remember { IntArray(2) }
    // Where handles reach into the bar, in the bar's own pixels.
    val notches = remember { mutableStateOf(emptyList<Rect>()) }
    val clip = remember { Path() }

    /** Where the bar's top left goes, in a box [boxWidth] by [boxHeight] pixels, for a selection at [at]. */
    fun place(at: SelectionAnchor, boxWidth: Int, boxHeight: Int): IntOffset = with(density) {
        val dx = origin.value.x.roundToInt()
        val dy = origin.value.y.roundToInt()
        val margin = MARGIN.roundToPx()
        val areaTop = insets.getTop(density)
        val areaBottom = minOf(boxHeight - insets.getBottom(density), sheetTop() ?: Int.MAX_VALUE)
        val local = SelectionAnchor(at.top?.minus(dy), at.bottom?.minus(dy), at.x - dx)
        IntOffset(
            barLeft(local.x, barSize[0], margin, boxWidth - margin),
            barTop(local, barSize[1], GAP.roundToPx(), areaTop, areaBottom),
        )
    }

    Box(Modifier.fillMaxSize().onPlaced { origin.value = it.positionInWindow() }) {
        if (!mounted || current == null) return@Box
        Bar(
            current.plan.actions,
            more = current.hasMore,
            enabled = shown,
            focus = focus,
            notches = { notches.value },
            onFit = onFit,
            onAction = { onAction(current, it) },
            onMore = onMore,
            modifier = Modifier
                .drawWithContent {
                    drawContent()
                    // The handles again, over the bar and its shadow, exactly where the text draws them under it.
                    if (!shownState.value) return@drawWithContent
                    val at = anchor() ?: return@drawWithContent
                    if (at.handles.isEmpty()) return@drawWithContent
                    val position = place(at, size.width.roundToInt(), size.height.roundToInt())
                    val scale = SHOWN_FROM + (1f - SHOWN_FROM) * alphaState.value
                    val reach = 2 * ELEVATION.toPx()
                    val width = barSize[0] * scale
                    val height = barSize[1] * scale
                    val left = position.x + (barSize[0] - width) / 2 - reach
                    val top = position.y + (barSize[1] - height) / 2 - reach
                    clip.rewind()
                    clip.addRoundRect(RoundRect(left, top, left + width + 2 * reach, top + height + 2 * reach, CornerRadius(height / 2 + reach)))
                    val dx = -origin.value.x.roundToInt()
                    val dy = -origin.value.y.roundToInt()
                    clipPath(clip) {
                        drawIntoCanvas { canvas -> for (spot in at.handles) handles.draw(canvas.nativeCanvas, spot, dx, dy) }
                    }
                }
                .layout { measurable, constraints ->
                    val margin = MARGIN.roundToPx()
                    val elevationPx = ELEVATION.toPx()
                    val placeable = measurable.measure(Constraints(maxWidth = (constraints.maxWidth - 2 * margin).coerceAtLeast(0)))
                    barSize[0] = placeable.width
                    barSize[1] = placeable.height
                    onHeight(placeable.height + GAP.roundToPx())
                    layout(constraints.maxWidth, constraints.maxHeight) {
                        val alpha = alphaState.value
                        val at = if (shownState.value) anchor() else null
                        val position = if (at != null) {
                            place(at, constraints.maxWidth, constraints.maxHeight).also { position ->
                                lastPosition[0] = position.x
                                lastPosition[1] = position.y
                                hasPosition[0] = true
                                val left = origin.value.x.roundToInt() + position.x
                                val top = origin.value.y.roundToInt() + position.y
                                notches.value = at.handles.map {
                                    Rect((it.left - left).toFloat(), (it.top - top).toFloat(), (it.right - left).toFloat(), (it.bottom - top).toFloat())
                                }
                            }
                        } else {
                            if (!hasPosition[0]) return@layout
                            IntOffset(lastPosition[0], lastPosition[1])
                        }
                        if (alpha == 0f) return@layout
                        // Shadow, shape, scale and alpha share one layer so the shadow fades smoothly instead of clipping.
                        placeable.placeWithLayer(position.x, position.y) {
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

/**
 * The bar: as many actions as fit, the likeliest first, and the more button when anything waits
 * behind it. A press on one of the [notches], where a handle reaches into the bar, goes past the bar
 * to the handle under it.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun Bar(
    actions: List<Action>,
    more: Boolean,
    enabled: Boolean,
    focus: FocusRequester,
    notches: () -> List<Rect>,
    onFit: (Int) -> Unit,
    onAction: (Action) -> Unit,
    onMore: () -> Unit,
    modifier: Modifier,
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
        modifier = modifier
            .semantics {
                isTraversalGroup = true
                testTagsAsResourceId = true
            }
            .testTag("selection-actions")
            .background(MaterialTheme.colorScheme.surfaceContainerHigh, CircleShape)
            // Presses only land on the bar outside the handles' notches.
            .graphicsLayer {
                shape = NotchedPill(notches())
                clip = true
            }
            // Anywhere else on the bar, a press stays with it and never reaches the text under it.
            .pointerInput(Unit) {}
            .padding(horizontal = 4.dp, vertical = 4.dp),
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

/**
 * The bar's pill, with an oval cut where each handle in [notches] reaches into it, so a press there
 * passes through the bar to the handle.
 */
private data class NotchedPill(val notches: List<Rect>) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val pill = RoundRect(size.toRect(), CornerRadius(size.minDimension / 2))
        if (notches.none { it.overlaps(size.toRect()) }) return Outline.Rounded(pill)
        val holes = Path().apply { notches.forEach { addOval(it) } }
        return Outline.Generic(Path.combine(PathOperation.Difference, Path().apply { addRoundRect(pill) }, holes))
    }
}

/** Room between the bar and the text above it, and between the bar and the screen's sides. */
private val GAP = 8.dp
private val MARGIN = 8.dp
private val ELEVATION = 6.dp

private const val SHOW_MILLIS = 120
private const val HIDE_MILLIS = 100

/** The bar grows into place from this share of its size. */
private const val SHOWN_FROM = 0.92f
