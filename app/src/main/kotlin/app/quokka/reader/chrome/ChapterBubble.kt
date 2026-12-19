package app.quokka.reader.chrome

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.quokka.engine.position.Contents.Section
import app.quokka.style.BookTitle
import app.quokka.style.FaceFonts
import app.quokka.style.floatingPillSurface
import kotlin.math.roundToInt

/** One title while skimming, opening into a picker as the thumb leaves the edge. */
@Composable
internal fun ChapterBubble(
    sections: List<Section>,
    index: Int,
    fonts: FaceFonts,
    expansion: Float,
    byChapter: Boolean,
    invite: Boolean,
    peek: Float,
) {
    // Run once per grab until the reader discovers the picker, never per title.
    val cue = remember { Animatable(0f) }
    LaunchedEffect(invite) {
        if (invite) {
            cue.animateTo(0f, keyframes {
                durationMillis = 350
                0f at 0 using FastOutSlowInEasing
                1f at 160 using FastOutSlowInEasing
                0f at 350
            })
        } else cue.snapTo(0f)
    }
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(24.dp)
    val ltr = LocalLayoutDirection.current == LayoutDirection.Ltr
    Box(
        Modifier
            .widthIn(max = 296.dp)
            .graphicsLayer {
                transformOrigin = TransformOrigin(if (ltr) 1f else 0f, 0.5f)
                scaleX = 1f + cue.value * (1 - expansion) * 6.dp.toPx() / size.width.coerceAtLeast(1f)
            }
            .floatingPillSurface(shape, colors.primaryContainer)
            .clip(shape)
            .then(if (byChapter) Modifier.border(1.dp, colors.primary.copy(alpha = 0.42f), shape) else Modifier)
            .clearAndSetSemantics {
                // Only the selection is a destination. Never announce the previews or a departing title.
                text = AnnotatedString(sections[index].label)
                testTag = TAG_BUBBLE
            },
    ) {
        if (byChapter) {
            AnimatedContent(
                targetState = index,
                transitionSpec = {
                    val sign = if (targetState > initialState) 1 else -1
                    val enter = slideInVertically(tween(190)) { sign * it / 3 } + fadeIn(tween(150))
                    val exit = slideOutVertically(tween(190)) { -sign * it / 3 } + fadeOut(tween(115))
                    enter togetherWith exit using SizeTransform { _, _ -> tween(190) }
                },
                label = "step through chapters",
            ) { selected -> ChapterRows(sections, selected, fonts, expansion) }
        } else {
            // No transitions between titles during a fast free drag.
            ChapterRows(sections, index, fonts, expansion, peek) { cue.value }
        }
    }
}

@Composable
private fun ChapterRows(
    sections: List<Section>,
    index: Int,
    fonts: FaceFonts,
    expansion: Float,
    peek: Float = 0f,
    cue: () -> Float = { 0f },
) {
    val current = sections[index]
    val colors = MaterialTheme.colorScheme
    val color = colors.onPrimaryContainer
    val type = MaterialTheme.typography
    // Make both previews legible halfway through the pull, before chapter selection engages.
    val reveal = maxOf(peek, 1f - (1f - expansion) * (1f - expansion))

    // Give the current title first claim on the height, even in landscape with large system text.
    Layout(
        content = {
            Row(
                Modifier
                    .background(colors.primary.copy(alpha = 0.10f * reveal))
                    .padding(horizontal = 18.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f, fill = false)) {
                    current.parent?.let {
                        BookTitle(it, fonts, type.labelMedium, color.copy(alpha = 0.76f))
                    }
                    val titleStyle = type.titleMedium.copy(fontSize = (16 + 2 * reveal).sp, lineHeight = 24.sp)
                    BookTitle(current.title, fonts, titleStyle, color, maxLines = 4)
                }
                if (sections.size > 1 && expansion < 1f) {
                    Canvas(Modifier.padding(start = 10.dp * (1 - expansion)).size(16.dp * (1 - expansion))) {
                        val x = if (layoutDirection == LayoutDirection.Ltr) 1f else -1f
                        val tip = center - Offset(x * (size.width * 0.16f + 5.dp.toPx() * cue()), 0f)
                        for (side in -1..1 step 2) {
                            val end = tip + Offset(x * size.width * 0.32f, side * size.height * 0.32f)
                            drawLine(colors.primary, tip, end, 2.dp.toPx(), StrokeCap.Round, alpha = 1 - expansion)
                        }
                    }
                }
            }
            if (reveal > 0f) {
                for (neighbor in listOf(index - 1, index + 1)) {
                    Box {
                        sections.getOrNull(neighbor)?.let { section ->
                            val title = if (section.parent == current.parent) section.title else section.label
                            BookTitle(
                                title, fonts, type.bodySmall, color.copy(alpha = 0.64f * reveal),
                                Modifier.padding(horizontal = 18.dp, vertical = 10.dp),
                            )
                        }
                    }
                }
            }
        },
    ) { measurables, constraints ->
        // Let all three titles reserve space. Round up in small steps so a change of digit
        // or a few letters doesn't keep resizing the picker as the chapters roll by.
        val minWidth = if (reveal == 0f) 0 else {
            val widest = measurables.maxOf { it.maxIntrinsicWidth(constraints.maxHeight) }
            val width = pickerWidth(widest, constraints.maxWidth, 24.dp.roundToPx())
            (width * reveal).roundToInt()
        }
        val main = measurables.first().measure(constraints.copy(minWidth = minWidth))
        val available = constraints.maxHeight - main.height
        val count = if (index == 0 || index == sections.lastIndex) 1 else 2
        val limit = constraints.copy(minWidth = 0, maxWidth = main.width, maxHeight = available / count)
        val before = measurables.getOrNull(1)?.measure(limit)
        val after = measurables.getOrNull(2)?.measure(limit)
        val top = ((before?.height ?: 0) * reveal).roundToInt()
        val bottom = ((after?.height ?: 0) * reveal).roundToInt()
        layout(main.width, top + main.height + bottom) {
            before?.placeRelative(0, top - before.height)
            main.placeRelative(0, top)
            after?.placeRelative(0, top + main.height)
        }
    }
}

/** A compact minimum of six increments. Long titles wrap at the available width. */
internal fun pickerWidth(widest: Int, available: Int, increment: Int): Int {
    val wanted = widest.coerceAtMost(available)
    val steps = (wanted + increment - 1) / increment
    return (steps.coerceAtLeast(6) * increment).coerceAtMost(available)
}
