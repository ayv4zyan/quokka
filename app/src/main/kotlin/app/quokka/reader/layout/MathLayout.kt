package app.quokka.reader.layout

import app.quokka.engine.model.Align
import app.quokka.engine.model.Enclosure
import app.quokka.engine.model.MathCell
import app.quokka.engine.model.MathEnclosed
import app.quokka.engine.model.MathFraction
import app.quokka.engine.model.MathLength
import app.quokka.engine.model.MathLimits
import app.quokka.engine.model.MathNode
import app.quokka.engine.model.MathOperator
import app.quokka.engine.model.MathPadded
import app.quokka.engine.model.MathPhantom
import app.quokka.engine.model.MathRoot
import app.quokka.engine.model.MathRow
import app.quokka.engine.model.MathScripts
import app.quokka.engine.model.MathSpace
import app.quokka.engine.model.MathStyled
import app.quokka.engine.model.MathTable
import app.quokka.engine.model.MathText
import app.quokka.engine.model.core
import kotlin.math.max
import kotlin.math.min

internal data class MathFace(val italic: Boolean = false, val bold: Boolean = false)

/** The edges of what a run of glyphs draws, from where it starts on the baseline; y grows downwards. */
internal class Ink(val left: Float, val top: Float, val right: Float, val bottom: Float)

/** What the layout needs to know of the reader's typeface. */
internal interface MathFont {
    /** [text] in characters the phone has glyphs for. */
    fun shown(text: String): String = text
    fun advance(text: String, face: MathFace, size: Float): Float
    fun ink(text: String, face: MathFace, size: Float): Ink
}

/** Something drawn, placed from its box's left on the baseline. */
internal sealed interface Mark {
    /** Glyphs stretched by [scaleX] and [scaleY] from their start. */
    class Glyphs(val text: String, val face: MathFace, val size: Float, val x: Float, val y: Float, val scaleX: Float = 1f, val scaleY: Float = 1f) : Mark

    /** A line of [width] through [outline], or its inside when [width] is 0. */
    class Shape(val outline: Outline, val width: Float) : Mark
}

/** Lines and curves, in the order they are drawn: each step is a letter and its points. */
internal class Outline {
    val steps = StringBuilder()
    val points = ArrayList<Float>()

    private fun step(kind: Char, vararg at: Float) = apply {
        steps.append(kind)
        at.forEach(points::add)
    }

    fun move(x: Float, y: Float) = step('M', x, y)
    fun line(x: Float, y: Float) = step('L', x, y)
    fun curve(x1: Float, y1: Float, x2: Float, y2: Float, x: Float, y: Float) = step('C', x1, y1, x2, y2, x, y)
    fun close() = step('Z')

    fun circle(x: Float, y: Float, rx: Float, ry: Float = rx) = apply {
        val kx = rx * 0.5523f
        val ky = ry * 0.5523f
        move(x + rx, y).curve(x + rx, y + ky, x + kx, y + ry, x, y + ry).curve(x - kx, y + ry, x - rx, y + ky, x - rx, y)
            .curve(x - rx, y - ky, x - kx, y - ry, x, y - ry).curve(x + kx, y - ry, x + rx, y - ky, x + rx, y).close()
    }

    /** This outline turned upside down in a box [height] tall. */
    fun flipped(height: Float) = Outline().also { copy ->
        copy.steps.append(steps)
        points.forEachIndexed { i, value -> copy.points += if (i % 2 == 0) value else height - value }
    }

    fun mirrored(width: Float) = Outline().also { copy ->
        copy.steps.append(steps)
        points.forEachIndexed { i, value -> copy.points += if (i % 2 == 0) width - value else value }
    }

    /** Rows for columns: what stood upright lies on its side. */
    fun turned() = Outline().also { copy ->
        copy.steps.append(steps)
        for (i in points.indices step 2) {
            copy.points += points[i + 1]
            copy.points += points[i]
        }
    }
}

/** A laid-out part of a formula: how far it reaches above and below its baseline, and what it draws. */
internal class MathBox(
    val width: Float,
    val ascent: Float,
    val descent: Float,
    val marks: List<Mark> = emptyList(),
    val parts: List<Part> = emptyList(),
    /** How far a slanted last letter leans out of [width]. */
    val overhang: Float = 0f,
) {
    /** A box with its baseline's start at ([x], [y]) in the box around it. */
    class Part(val box: MathBox, val x: Float, val y: Float)

    val height get() = ascent + descent
}

/**
 * Sets formulas in the reader's own typeface, by the rules TeX set for mathematics: how far a
 * script rises, the air around a fraction's bar, which operators grow. A text typeface has no
 * tall fences, braces and radicals, so those are drawn as shapes in the weight of its strokes.
 */
internal class MathLayout(private val font: MathFont, private val size: Float, private val bold: Boolean = false) {
    /** How a part is set: [display] on its own line or tighter, [level] steps smaller than the text. */
    private data class Style(val display: Boolean, val level: Int) {
        val script get() = Style(display = false, level + 1)
        val tight get() = copy(display = false)
    }

    /** What a stretching operator reaches for: around the axis [above] and [below] the baseline, or [across]. */
    private class Reach(val above: Float = 0f, val below: Float = 0f, val across: Float = 0f)

    private val xHeight = -font.ink("x", MathFace(), size).top / size
    private val axis = font.ink("\u2212", MathFace(), size).let { -(it.top + it.bottom) / 2 / size }.takeIf { it in 0.15f..0.45f } ?: (xHeight / 2)

    fun layout(node: MathNode, display: Boolean): MathBox = box(node, Style(display, 0))

    private fun em(style: Style) = size * SCALES[style.level.coerceIn(0, SCALES.size - 1)]
    private fun stroke(em: Float) = max(em * if (bold) 0.085f else 0.055f, 1f)

    private fun box(node: MathNode, style: Style, reach: Reach? = null): MathBox = when (node) {
        is MathText -> glyphs(node.text, MathFace(node.italic, node.bold || bold), em(style))
        is MathOperator -> operator(node, style, reach)
        is MathSpace -> MathBox(node.width * em(style) * if (node.soft && style.level > 0) SCRIPT_ROOM else 1f, 0f, 0f)
        is MathRow -> row(node.children, style, reach)
        is MathFraction -> fraction(node, style)
        is MathRoot -> root(node, style)
        is MathScripts -> scripts(node.base, node.sub, node.sup, style, reach)
        is MathLimits -> limits(node, style, reach)
        is MathTable -> table(node, style)
        is MathEnclosed -> enclosed(node, style)
        is MathPhantom -> box(node.content, style).let { MathBox(it.width, it.ascent, it.descent) }
        is MathPadded -> padded(node, style)
        is MathStyled -> box(
            node.content,
            Style(node.display ?: style.display, node.level?.let { if (node.relative) style.level + it else it }?.coerceIn(0, SCALES.size - 1) ?: style.level),
            reach,
        )
    }

    // region Glyphs and operators

    private fun glyphs(raw: String, face: MathFace, em: Float): MathBox {
        val text = font.shown(raw)
        val ink = font.ink(text, face, em)
        val width = font.advance(text, face, em)
        // Slanted letters lean over what follows them; upright ones stay in their place.
        val overhang = if (face.italic) (ink.right - width).coerceIn(0f, em * 0.3f) else 0f
        return MathBox(width, max(0f, -ink.top), max(0f, ink.bottom), listOf(Mark.Glyphs(text, face, em, 0f, 0f)), overhang = overhang)
    }

    private fun operator(node: MathOperator, style: Style, reach: Reach?): MathBox {
        val em = em(style)
        if (node.text.isEmpty() || node.text == APPLY) return MathBox(0f, 0f, 0f)
        val face = MathFace(bold = bold)
        // A text face's asterisk is raised already; the operator stands on the axis.
        val text = if (node.text == "*") "\u2217" else node.text
        if (node.large) return large(text, face, em, integral = text[0] in '\u222B'..'\u2233' || text[0] in '\u2A0B'..'\u2A1C', style.display)
        val natural = glyphs(text, face, em)
        if (!node.stretchy) return natural
        if (reach != null && reach.across > 0) return lying(text, reach.across, em) ?: widened(text, face, em, reach.across)
        if (text !in UPRIGHT) return natural
        val center = axis * em
        val half = reach?.let { max(it.above - center, it.below + center) } ?: 0f
        // As in TeX, a fence may fall a little short of what it holds.
        var tall = max(2 * half * 0.92f, 2 * half - em * 0.3f)
        node.minSize?.let { tall = max(tall, it * natural.height) }
        node.maxSize?.let { tall = min(tall, max(natural.height, it * natural.height)) }
        if (tall <= natural.height * 1.12f) return natural
        return fence(text, tall, em, center) ?: glyphStretchedTo(text, face, em, tall, center)
    }

    /** A sum or an integral, centered on the axis, and grown when the formula has a line to itself. */
    private fun large(text: String, face: MathFace, em: Float, integral: Boolean, display: Boolean): MathBox {
        val grown = em * if (!display) 1.1f else if (integral) 1.35f else 1.5f
        val tall = if (!integral) 1f else if (display) 1.45f else 1.1f
        val shown = font.shown(text)
        val ink = font.ink(shown, face, grown)
        val top = ink.top * tall
        val bottom = ink.bottom * tall
        val y = -axis * em - (top + bottom) / 2
        val x = max(0f, -ink.left)
        val width = max(font.advance(shown, face, grown), ink.right + x)
        return MathBox(width, -(y + top), y + bottom, listOf(Mark.Glyphs(shown, face, grown, x, y, scaleY = tall)))
    }

    private fun glyphStretchedTo(text: String, face: MathFace, em: Float, tall: Float, center: Float): MathBox {
        val shown = font.shown(text)
        val ink = font.ink(shown, face, em)
        val scale = tall / max(1f, ink.bottom - ink.top)
        val y = -center - (ink.top + ink.bottom) / 2 * scale
        return MathBox(font.advance(shown, face, em), center + tall / 2, tall / 2 - center, listOf(Mark.Glyphs(shown, face, em, 0f, y, scaleY = scale)))
    }

    /** An arrow Quokka has no shape for, drawn out to [across]. */
    private fun widened(text: String, face: MathFace, em: Float, across: Float): MathBox {
        val box = glyphs(text, face, em)
        if (box.width >= across || box.width <= 0f) return box
        return MathBox(across, box.ascent, box.descent, listOf(Mark.Glyphs(font.shown(text), face, em, 0f, 0f, scaleX = across / box.width)))
    }

    private fun row(children: List<MathNode>, style: Style, reach: Reach?): MathBox {
        val boxes = arrayOfNulls<MathBox>(children.size)
        var above = 0f
        var below = 0f
        for ((i, child) in children.withIndex()) {
            if (child.grows()) continue
            val box = box(child, style)
            boxes[i] = box
            above = max(above, box.ascent)
            below = max(below, box.descent)
        }
        val all = reach ?: Reach(above, below)
        val held = if (reach == null) held(children) else emptyMap()
        val parts = ArrayList<MathBox.Part>(children.size)
        var x = 0f
        var ascent = 0f
        var descent = 0f
        for ((i, child) in children.withIndex()) {
            val box = boxes[i] ?: held[i]?.mapNotNull { boxes[it] }?.let { inside ->
                box(child, style, Reach(inside.maxOfOrNull { it.ascent } ?: 0f, inside.maxOfOrNull { it.descent } ?: 0f))
            } ?: box(child, style, all)
            parts += MathBox.Part(box, x, 0f)
            x += box.width
            if (i < children.size - 1) x += box.overhang
            ascent = max(ascent, box.ascent)
            descent = max(descent, box.descent)
        }
        return MathBox(max(0f, x), ascent, descent, parts = parts, overhang = parts.lastOrNull()?.box?.overhang ?: 0f)
    }

    /**
     * What each fence in a row grows with: the parts between it and the fence it is paired with, so
     * the parentheses of "f(x)" stay small beside a tall brace. One without a pair reaches to the
     * row's end, or back to its start.
     */
    private fun held(children: List<MathNode>): Map<Int, IntRange> {
        val held = HashMap<Int, IntRange>()
        val open = ArrayDeque<Int>()
        fun text(index: Int) = children[index].core!!.text
        for (i in children.indices) {
            if (!children[i].grows()) continue
            val fence = text(i)
            when (fence) {
                in RIGHT_FENCES -> {
                    // Bars left open inside, as in "{x | x > 0}", are as tall as the pair around them.
                    val inner = ArrayList<Int>()
                    while (open.isNotEmpty() && text(open.last()) in BARS) inner += open.removeLast()
                    val start = open.removeLastOrNull()
                    val range = (start ?: -1) + 1 until i
                    (inner + listOfNotNull(start, i)).forEach { held[it] = range }
                }
                in BARS -> if (open.isNotEmpty() && text(open.last()) == fence) {
                    val start = open.removeLast()
                    held[start] = start + 1 until i
                    held[i] = start + 1 until i
                } else {
                    open += i
                }
                in LEFT_FENCES -> open += i
            }
        }
        for (i in open) if (text(i) in LEFT_FENCES) held[i] = i + 1 until children.size
        return held
    }

    /** Whether this grows with its row: a fence, or one with scripts or limits. */
    private fun MathNode.grows() = core?.let { it.stretchy && it.text in UPRIGHT } ?: false

    // endregion

    // region Scripts and limits

    private fun scripts(base: MathNode, sub: MathNode?, sup: MathNode?, style: Style, reach: Reach?): MathBox {
        val em = em(style)
        val nucleus = box(base, style, reach)
        // A text face's primes and degree signs are raised and small already.
        val raised = (sup as? MathOperator ?: sup as? MathText)?.let { if (it is MathOperator) it.text else (it as MathText).text }?.takeIf { text -> text.isNotEmpty() && text.all { it in RAISED } }
        if (raised != null) {
            val mark = glyphs(raised.replace('\'', '\u2032'), MathFace(bold = bold), em)
            val body = if (sub == null) nucleus else scripts(base, sub, null, style, reach)
            val lift = max(0f, nucleus.ascent - mark.ascent)
            val x = nucleus.width + nucleus.overhang
            return MathBox(max(body.width, x + mark.width), max(body.ascent, mark.ascent + lift), body.descent, parts = listOf(MathBox.Part(body, 0f, 0f), MathBox.Part(mark, x, -lift)))
        }
        val simple = base is MathText && base.text.codePointCount(0, base.text.length) == 1
        val small = em(style.script)
        val subBox = sub?.let { box(it, style.script) }
        val supBox = sup?.let { box(it, style.script) }
        val ex = xHeight * em
        var up = 0f
        var down = 0f
        if (supBox != null) {
            up = maxOf(em * if (style.display) 0.413f else 0.363f, if (simple) 0f else nucleus.ascent - 0.386f * small, supBox.descent + ex / 4)
        }
        if (subBox != null) {
            down = max(em * if (supBox == null) 0.17f else 0.247f, if (simple) 0f else nucleus.descent + 0.05f * small)
            if (supBox == null) {
                down = max(down, subBox.ascent - 0.8f * ex)
            } else {
                val gap = (up - supBox.descent) - (subBox.ascent - down)
                val wanted = 3.2f * stroke(em)
                if (gap < wanted) {
                    down += wanted - gap
                    // What the pair needs, it takes from both sides once the upper one hangs too low.
                    val hang = 0.8f * ex - (up - supBox.descent)
                    if (hang > 0) {
                        up += hang
                        down -= hang
                    }
                }
            }
        }
        val parts = mutableListOf(MathBox.Part(nucleus, 0f, 0f))
        val supX = nucleus.width + nucleus.overhang + em * 0.03f
        var width = nucleus.width
        supBox?.let {
            parts += MathBox.Part(it, supX, -up)
            width = max(width, supX + it.width + it.overhang)
        }
        subBox?.let {
            parts += MathBox.Part(it, nucleus.width, down)
            width = max(width, nucleus.width + it.width + it.overhang)
        }
        return MathBox(
            width + em * 0.05f,
            max(nucleus.ascent, supBox?.let { up + it.ascent } ?: 0f),
            max(nucleus.descent, subBox?.let { down + it.descent } ?: 0f),
            parts = parts,
        )
    }

    private fun limits(node: MathLimits, style: Style, reach: Reach?): MathBox {
        val em = em(style)
        val core = node.base.core
        if (core?.movableLimits == true && !style.display && !node.accentUnder && !node.accentOver) return scripts(node.base, node.under, node.over, style, reach)

        fun reaches(part: MathNode?) = part?.core?.let { it.stretchy && it.text !in UPRIGHT } ?: false
        val underStyle = if (node.accentUnder) style.tight else style.script
        val overStyle = if (node.accentOver) style.tight else style.script
        var under = node.under?.takeUnless(::reaches)?.let { box(it, underStyle) }
        var over = node.over?.takeUnless(::reaches)?.let { box(it, overStyle) }
        val labels = max(under?.width ?: 0f, over?.width ?: 0f)
        val base = if (reaches(node.base)) box(node.base, style, Reach(across = max(labels + em * 0.6f, em))) else box(node.base, style, reach)
        val across = max(base.width, 1f)
        if (node.under != null && under == null) under = box(node.under!!, underStyle, Reach(across = across))
        if (node.over != null && over == null) over = box(node.over!!, overStyle, Reach(across = across))

        val gap = em * 0.14f
        val accentGap = em * 0.07f
        val width = maxOf(base.width, under?.width ?: 0f, over?.width ?: 0f)
        val baseX = (width - base.width) / 2
        val parts = mutableListOf(MathBox.Part(base, baseX, 0f))
        var ascent = base.ascent
        var descent = base.descent
        over?.let {
            val lift = base.ascent + (if (node.accentOver) accentGap else gap) + it.descent
            // The top of a slanted letter is to the right of its middle.
            val lean = if (node.accentOver && (node.base as? MathText)?.italic == true) em * 0.05f else 0f
            parts += MathBox.Part(it, (width - it.width) / 2 + lean, -lift)
            ascent = lift + it.ascent
        }
        under?.let {
            val drop = base.descent + (if (node.accentUnder) accentGap else gap) + it.ascent
            parts += MathBox.Part(it, (width - it.width) / 2, drop)
            descent = drop + it.descent
        }
        return MathBox(width, ascent, descent, parts = parts)
    }

    // endregion

    // region Fractions, roots and boxes

    private fun fraction(node: MathFraction, style: Style): MathBox {
        val em = em(style)
        val inner = if (style.display) style.tight else style.script
        val numerator = box(node.numerator, inner)
        val denominator = box(node.denominator, inner)
        val center = axis * em
        val line = if (node.bar == 0f) 0f else max(1f, stroke(em) * node.bar)
        val air = if (style.display) 2.6f * stroke(em) else 1.4f * stroke(em)
        var up = max(em * if (style.display) 0.677f else 0.394f, center + line / 2 + air + numerator.descent)
        var down = max(em * if (style.display) 0.686f else 0.345f, denominator.ascent + air + line / 2 - center)
        if (node.bar == 0f) {
            val short = (if (style.display) 5 else 3) * stroke(em) - ((up - numerator.descent) - (denominator.ascent - down))
            if (short > 0) {
                up += short / 2
                down += short / 2
            }
        }
        val side = em * 0.1f
        val reach = max(numerator.width + numerator.overhang, denominator.width + denominator.overhang) + em * 0.12f
        val bar = if (line == 0f) emptyList() else listOf(Mark.Shape(Outline().move(side, -center).line(side + reach, -center), line))
        return MathBox(
            reach + 2 * side, up + numerator.ascent, down + denominator.descent, bar,
            listOf(
                MathBox.Part(numerator, side + (reach - numerator.width) / 2, -up),
                MathBox.Part(denominator, side + (reach - denominator.width) / 2, down),
            ),
        )
    }

    private fun root(node: MathRoot, style: Style): MathBox {
        val em = em(style)
        val inside = box(node.radicand, style)
        val line = stroke(em)
        val air = line + if (style.display) xHeight * em / 4 else line / 2
        // A root over a small letter is as tall as over a tall one, so a line of them is even.
        val top = max(inside.ascent, em * 0.62f) + air + line / 2
        val bottom = max(inside.descent, em * 0.06f)
        val tall = top + bottom
        val sign = em * (0.46f + 0.05f * min(4f, tall / em))
        val index = node.index?.let { box(it, Style(display = false, style.level + 2)) }
        val signX = index?.let { max(0f, it.width - sign * 0.42f) } ?: 0f
        val end = signX + sign + inside.width + inside.overhang + em * 0.08f
        val hook = -(top - tall * 0.52f)
        val thin = Outline().move(signX + sign * 0.06f, hook + em * 0.06f).line(signX + sign * 0.24f, hook)
            .move(signX + sign * 0.52f, bottom - line / 2).line(signX + sign * 0.96f, -top).line(end, -top)
        val thick = Outline().move(signX + sign * 0.22f, hook).line(signX + sign * 0.52f, bottom - line)
        val parts = mutableListOf(MathBox.Part(inside, signX + sign, 0f))
        var ascent = top + line / 2
        index?.let {
            val lift = -hook + it.descent + em * 0.08f
            parts += MathBox.Part(it, signX + sign * 0.42f - it.width, -lift)
            ascent = max(ascent, lift + it.ascent)
        }
        return MathBox(end + em * 0.05f, ascent, bottom, listOf(Mark.Shape(thin, line), Mark.Shape(thick, line * 1.8f)), parts)
    }

    private fun enclosed(node: MathEnclosed, style: Style): MathBox {
        val em = em(style)
        val inside = box(node.content, style)
        val line = stroke(em)
        val marks = node.marks
        val framed = marks.any { it !in STRIKES }
        val division = Enclosure.LONG_DIVISION in marks
        val round = Enclosure.CIRCLE in marks
        val padY = if (framed) em * 0.2f else 0f
        val padX = if (round) em * 0.2f + inside.width * 0.21f else if (division) em * 0.4f else padY
        val extra = if (round) inside.height * 0.21f else 0f
        val width = inside.width + inside.overhang + 2 * padX
        val top = -(inside.ascent + padY + extra)
        val bottom = inside.descent + padY + extra
        val shape = Outline()
        for (mark in marks) when (mark) {
            Enclosure.LEFT -> shape.move(line / 2, top).line(line / 2, bottom)
            Enclosure.RIGHT -> shape.move(width - line / 2, top).line(width - line / 2, bottom)
            Enclosure.TOP -> shape.move(0f, top + line / 2).line(width, top + line / 2)
            Enclosure.BOTTOM -> shape.move(0f, bottom - line / 2).line(width, bottom - line / 2)
            Enclosure.CIRCLE -> shape.circle(width / 2, (top + bottom) / 2, width / 2 - line, (bottom - top) / 2 - line)
            Enclosure.ROUNDED -> {
                val r = min(em * 0.3f, (bottom - top) / 3)
                val l = line / 2
                val rightEdge = width - l
                shape.move(l + r, top).line(rightEdge - r, top).curve(rightEdge, top, rightEdge, top, rightEdge, top + r).line(rightEdge, bottom - r)
                    .curve(rightEdge, bottom, rightEdge, bottom, rightEdge - r, bottom).line(l + r, bottom).curve(l, bottom, l, bottom, l, bottom - r)
                    .line(l, top + r).curve(l, top, l, top, l + r, top).close()
            }
            Enclosure.UP_STRIKE -> shape.move(0f, bottom).line(width, top)
            Enclosure.DOWN_STRIKE -> shape.move(0f, top).line(width, bottom)
            Enclosure.HORIZONTAL_STRIKE -> shape.move(0f, -axis * em).line(width, -axis * em)
            Enclosure.VERTICAL_STRIKE -> shape.move(width / 2, top).line(width / 2, bottom)
            Enclosure.LONG_DIVISION -> shape.move(line, bottom).curve(em * 0.3f, bottom - (bottom - top) * 0.3f, em * 0.3f, top + (bottom - top) * 0.3f, line, top).line(width, top)
        }
        return MathBox(width, -top + line / 2, bottom + line / 2, listOf(Mark.Shape(shape, line)), listOf(MathBox.Part(inside, padX, 0f)))
    }

    private fun padded(node: MathPadded, style: Style): MathBox {
        val em = em(style)
        val inside = box(node.content, style)
        fun MathLength.value() = this.em * em + ofWidth * inside.width + ofHeight * inside.ascent + ofDepth * inside.descent
        return MathBox(
            max(0f, node.width?.value() ?: inside.width), max(0f, node.height?.value() ?: inside.ascent), max(0f, node.depth?.value() ?: inside.descent),
            parts = listOf(MathBox.Part(inside, node.shift?.value() ?: 0f, -(node.raise?.value() ?: 0f))),
        )
    }

    // endregion

    private class Cell(val row: Int, val column: Int, val source: MathCell, val box: MathBox)

    private fun table(node: MathTable, style: Style): MathBox {
        val em = em(style)
        val inner = style.tight
        val cells = ArrayList<Cell>()
        val taken = HashSet<Pair<Int, Int>>()
        for ((r, row) in node.rows.withIndex()) {
            var column = 0
            for (cell in row) {
                while (r to column in taken) column++
                for (dr in 0 until cell.rowSpan) for (dc in 0 until cell.columnSpan) taken += r + dr to column + dc
                cells += Cell(r, column, cell, box(cell.content, inner))
                column += cell.columnSpan
            }
        }
        val columns = cells.maxOfOrNull { it.column + it.source.columnSpan } ?: return MathBox(0f, 0f, 0f)
        val rows = node.rows.size
        fun gap(column: Int) = if (column >= columns - 1) 0f else (node.columnGaps.getOrNull(column) ?: node.columnGaps.lastOrNull() ?: 0.8f) * em

        val widths = FloatArray(columns)
        for (cell in cells.sortedBy { it.source.columnSpan }) {
            val span = cell.column until cell.column + cell.source.columnSpan
            val have = span.sumOf { widths[it].toDouble() }.toFloat() + (cell.column until span.last).sumOf { gap(it).toDouble() }.toFloat()
            val wanted = cell.box.width + cell.box.overhang
            if (wanted > have) for (c in span) widths[c] += (wanted - have) / span.count()
        }
        val ascents = FloatArray(rows) { em * 0.72f }
        val descents = FloatArray(rows) { em * 0.24f }
        for (cell in cells) if (cell.source.rowSpan == 1) {
            ascents[cell.row] = max(ascents[cell.row], cell.box.ascent)
            descents[cell.row] = max(descents[cell.row], cell.box.descent)
        }
        val rowGap = em * 0.32f
        val framePad = if (node.frame) em * 0.35f else 0f
        val left = FloatArray(columns + 1)
        left[0] = framePad
        for (c in 0 until columns) left[c + 1] = left[c] + widths[c] + gap(c)
        val baselines = FloatArray(rows)
        var y = framePad
        for (r in 0 until rows) {
            baselines[r] = y + ascents[r]
            y = baselines[r] + descents[r] + if (r < rows - 1) rowGap else 0f
        }
        val tall = y + framePad
        val width = left[columns] + framePad
        // The table's middle is on the axis.
        val top = -(axis * em + tall / 2)
        val parts = cells.map { cell ->
            val lastColumn = cell.column + cell.source.columnSpan - 1
            val room = left[lastColumn] + widths[lastColumn] - left[cell.column]
            val x = left[cell.column] + when (cell.source.align) {
                Align.START -> 0f
                Align.CENTER -> (room - cell.box.width) / 2
                Align.END -> room - cell.box.width
            }
            val lastRow = min(rows, cell.row + cell.source.rowSpan) - 1
            val baseline = if (lastRow == cell.row) baselines[cell.row] else {
                val from = baselines[cell.row] - ascents[cell.row]
                val to = baselines[lastRow] + descents[lastRow]
                (from + to) / 2 + (cell.box.ascent - cell.box.descent) / 2
            }
            MathBox.Part(cell.box, x, top + baseline)
        }
        val line = stroke(em)
        val lines = Outline()
        node.columnLines.forEachIndexed { c, drawn ->
            if (!drawn || c >= columns - 1) return@forEachIndexed
            val x = left[c + 1] - gap(c) / 2
            lines.move(x, top).line(x, top + tall)
        }
        node.rowLines.forEachIndexed { r, drawn ->
            if (!drawn || r >= rows - 1) return@forEachIndexed
            val at = top + baselines[r] + descents[r] + rowGap / 2
            lines.move(0f, at).line(width, at)
        }
        if (node.frame) lines.move(0f, top).line(width, top).line(width, top + tall).line(0f, top + tall).close()
        val marks = if (lines.steps.isEmpty()) emptyList() else listOf(Mark.Shape(lines, line))
        return MathBox(width, -top, top + tall, marks, parts)
    }

    // region Shapes

    /** Fence [text] drawn [tall] around [center] above the baseline, or null when it has no shape here. */
    private fun fence(text: String, tall: Float, em: Float, center: Float): MathBox? {
        val line = stroke(em) * 1.15f
        val pad = em * 0.07f
        val right = text in RIGHT_FENCES
        fun standing(width: Float, stroke: Float, outline: Outline): MathBox {
            val shape = Outline()
            val turned = if (right) outline.mirrored(width) else outline
            shape.steps.append(turned.steps)
            turned.points.forEachIndexed { i, value -> shape.points += if (i % 2 == 0) value + pad else value - center - tall / 2 }
            return MathBox(width + 2 * pad, center + tall / 2, tall / 2 - center, listOf(Mark.Shape(shape, stroke)))
        }
        val half = line / 2
        return when (text) {
            "(", ")" -> {
                val width = em * 0.24f + min(tall * 0.045f, em * 0.2f)
                val belly = line * 1.7f
                val outer = -width / 3
                val inner = (belly - width / 4) / 0.75f
                standing(
                    width, 0f,
                    Outline().move(width, 0f).curve(outer, tall * 0.28f, outer, tall * 0.72f, width, tall)
                        .line(width, tall - half).curve(inner, tall * 0.7f, inner, tall * 0.3f, width, half).close(),
                )
            }
            "{", "}" -> {
                val width = em * 0.34f + min(tall * 0.03f, em * 0.16f)
                standing(width, line * 1.2f, brace(width, tall, line * 0.6f, em))
            }
            "[", "]" -> standing(em * 0.22f, line, Outline().move(em * 0.22f, half).line(half, half).line(half, tall - half).line(em * 0.22f, tall - half))
            "\u27E6", "\u27E7" -> standing(
                em * 0.32f, line,
                Outline().move(em * 0.32f, half).line(half, half).line(half, tall - half).line(em * 0.32f, tall - half).move(em * 0.15f, half).line(em * 0.15f, tall - half),
            )
            "\u230A", "\u230B" -> standing(em * 0.22f, line, Outline().move(half, 0f).line(half, tall - half).line(em * 0.22f, tall - half))
            "\u2308", "\u2309" -> standing(em * 0.22f, line, Outline().move(half, tall).line(half, half).line(em * 0.22f, half))
            "\u27E8", "\u27E9", "\u2329", "\u232A", "\u3008", "\u3009" -> {
                val width = em * 0.24f + min(tall * 0.05f, em * 0.2f)
                standing(width, line, Outline().move(width - half, 0f).line(half, tall / 2).line(width - half, tall))
            }
            "|", "\u2223", "\u2758" -> standing(line, line, Outline().move(half, 0f).line(half, tall))
            "\u2016", "\u2225" -> standing(em * 0.2f, line, Outline().move(half, 0f).line(half, tall).move(em * 0.2f - half, 0f).line(em * 0.2f - half, tall))
            "/" -> standing(tall * 0.36f, line, Outline().move(tall * 0.36f, 0f).line(0f, tall))
            else -> null
        }
    }

    /** A left brace [width] wide and [tall], its stroke [half] inside its edges. */
    private fun brace(width: Float, tall: Float, half: Float, em: Float): Outline {
        val stem = width / 2
        val bend = min(tall / 4, em * 0.32f)
        val middle = tall / 2
        return Outline().move(width, half).curve(stem, half, stem, half, stem, half + bend).line(stem, middle - bend)
            .curve(stem, middle, stem, middle, half / 2, middle).curve(stem, middle, stem, middle, stem, middle + bend)
            .line(stem, tall - half - bend).curve(stem, tall - half, stem, tall - half, width, tall - half)
    }

    /**
     * Mark or arrow [text] drawn [across] what it is set over or under, standing on the baseline;
     * null when it has no shape here. Accents keep their size and only wide ones follow the width.
     */
    private fun lying(text: String, across: Float, em: Float): MathBox? {
        val line = stroke(em)
        val half = line / 2
        fun shape(width: Float, height: Float, outline: Outline, stroke: Float = line): MathBox {
            // Drawn from the top down; the box stands on the baseline.
            val lifted = Outline()
            lifted.steps.append(outline.steps)
            outline.points.forEachIndexed { i, value -> lifted.points += if (i % 2 == 0) value else value - height }
            return MathBox(width, height, 0f, listOf(Mark.Shape(lifted, stroke)))
        }
        val c = text.singleOrNull() ?: return null
        val accent = across.coerceIn(em * 0.36f, em * 1.8f) * 0.9f
        val rise = em * 0.13f + min(accent * 0.05f, em * 0.08f)
        return when (c) {
            '\u00AF', '\u203E', '\u0304', '\u0305', '\u02C9', '_', '\u0332' -> shape(across, line, Outline().move(0f, half).line(across, half))
            '\u0333' -> shape(across, line * 4, Outline().move(0f, half).line(across, half).move(0f, line * 3.5f).line(across, line * 3.5f))
            '^', '\u02C6', '\u0302' -> shape(accent, rise, Outline().move(half, rise).line(accent / 2, half).line(accent - half, rise))
            '\u02C7', '\u030C' -> shape(accent, rise, Outline().move(half, 0f).line(accent / 2, rise - half).line(accent - half, 0f))
            '~', '\u02DC', '\u0303' -> shape(accent, rise, Outline().move(half, rise * 0.85f).curve(accent * 0.3f, -rise * 0.7f, accent * 0.7f, rise * 1.7f, accent - half, rise * 0.15f))
            '\u02D8', '\u0306' -> shape(accent, rise, Outline().move(half, 0f).curve(accent * 0.2f, rise * 1.3f, accent * 0.8f, rise * 1.3f, accent - half, 0f))
            '\u02DA', '\u030A' -> shape(em * 0.24f, em * 0.24f, Outline().circle(em * 0.12f, em * 0.12f, em * 0.09f))
            '\u00B4', '\u02CA', '\u0301' -> shape(em * 0.2f, em * 0.17f, Outline().move(em * 0.02f, em * 0.17f).line(em * 0.2f, 0f), line * 1.2f)
            '`', '\u02CB', '\u0300' -> shape(em * 0.2f, em * 0.17f, Outline().move(0f, 0f).line(em * 0.18f, em * 0.17f), line * 1.2f)
            '\u02D9', '\u0307', '.' -> dots(1, em, ::shape)
            '\u00A8', '\u0308' -> dots(2, em, ::shape)
            '\u20DB' -> dots(3, em, ::shape)
            '\u20DC' -> dots(4, em, ::shape)
            '\u23DE', '\uFE37', '\u23DF', '\uFE38' -> {
                val height = em * 0.3f
                val brace = brace(height, across, line * 0.6f, em).turned()
                shape(across, height, if (c == '\u23DF' || c == '\uFE38') brace.flipped(height) else brace, line * 1.15f)
            }
            '\u23DC', '\u23DD' -> {
                val height = em * 0.2f
                val arc = Outline().move(half, height).curve(across * 0.25f, -height * 0.3f, across * 0.75f, -height * 0.3f, across - half, height)
                shape(across, height, if (c == '\u23DD') arc.flipped(height) else arc)
            }
            '\u23B4', '\u23B5' -> {
                val height = em * 0.2f
                val bracket = Outline().move(half, height).line(half, half).line(across - half, half).line(across - half, height)
                shape(across, height, if (c == '\u23B5') bracket.flipped(height) else bracket)
            }
            in ARROWS -> arrow(c, across, em, line, ::shape)
            else -> null
        }
    }

    private fun dots(count: Int, em: Float, shape: (Float, Float, Outline, Float) -> MathBox): MathBox {
        val r = em * 0.06f
        val step = em * 0.21f
        val outline = Outline()
        for (i in 0 until count) outline.circle(r + i * step, r, r)
        return shape(2 * r + (count - 1) * step, 2 * r, outline, 0f)
    }

    private fun arrow(c: Char, across: Float, em: Float, line: Float, shape: (Float, Float, Outline, Float) -> MathBox): MathBox {
        val head = em * 0.13f
        val height = 2 * head + line
        val y = height / 2
        val twin = c in "\u21D0\u21D2\u21D4\u27F8\u27F9\u27FA"
        val off = if (twin) em * 0.055f else 0f
        val left = c in "\u2190\u2194\u21BC\u20D6\u21D0\u21D4\u27F5\u27F7\u27F8\u27FA"
        val right = !left || c in "\u2194\u21D4\u27F7\u27FA"
        val half = line / 2
        val outline = Outline()
        for (at in if (twin) listOf(y - off, y + off) else listOf(y)) outline.move(if (left) half + off else 0f, at).line(across - if (right) half + off else 0f, at)
        val harpoon = c == '\u21C0' || c == '\u21BC'
        if (right) {
            outline.move(across - head * 1.1f, half).line(across - half, y)
            if (!harpoon) outline.line(across - head * 1.1f, height - half)
        }
        if (left) {
            outline.move(head * 1.1f, half).line(half, y)
            if (!harpoon) outline.line(head * 1.1f, height - half)
        }
        if (c == '\u21A6') outline.move(half, half).line(half, height - half)
        return shape(across, height, outline, line)
    }

    // endregion

    private companion object {
        /** Text, scripts, and scripts of scripts, which stay large enough to read. */
        val SCALES = floatArrayOf(1f, 0.72f, 0.56f)

        /** Share of its room an operator keeps in a script. */
        const val SCRIPT_ROOM = 0.35f
        const val APPLY = "\u2061"
        const val RAISED = "'\u2032\u2033\u2034\u2057\u00B0"

        val LEFT_FENCES = "([{\u27E8\u2329\u3008\u230A\u2308\u27E6\u27EA".map { it.toString() }.toSet()
        val BARS = "|\u2016\u2223\u2225\u2758".map { it.toString() }.toSet()
        const val RIGHT = ")]}\u27E9\u232A\u3009\u230B\u2309\u27E7\u27EB"
        val RIGHT_FENCES = RIGHT.map { it.toString() }.toSet()

        /** Operators that grow upwards; every other one grows sideways. */
        val UPRIGHT = ("([{\u27E8\u2329\u3008\u230A\u2308\u27E6\u27EA|\u2016\u2223\u2225\u2758/\u2191\u2193\u2195\u21D1\u21D3\u21D5" + RIGHT).map { it.toString() }.toSet()
        const val ARROWS = "\u2190\u2192\u2194\u21C0\u21BC\u20D6\u20D7\u21D0\u21D2\u21D4\u21A6\u27F5\u27F6\u27F7\u27F8\u27F9\u27FA"
        val STRIKES = setOf(Enclosure.UP_STRIKE, Enclosure.DOWN_STRIKE, Enclosure.HORIZONTAL_STRIKE, Enclosure.VERTICAL_STRIKE)
    }
}
