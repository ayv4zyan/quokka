package app.quokka.reader.layout

import android.graphics.Canvas
import android.graphics.Path
import android.graphics.text.LineBreaker
import android.text.Layout
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import android.text.style.LocaleSpan
import android.text.style.MetricAffectingSpan
import androidx.core.graphics.withTranslation
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/*
 * Justified text, broken into lines by Android and set by Quokka. Android's justification puts a
 * line's whole slack into its word spaces, squeezing them by up to a third to fit one more word and
 * stretching them without limit, so on a phone's short line the words of one line run together and
 * the next opens holes. Each line is instead set on its own, its slack shared between word spaces
 * and letters within [Stretch]'s limits.
 *
 * A line set on its own is a one-line layout of just its text, which measures exactly what it
 * draws, so every position in justified text comes from the line that draws it. Text that isn't
 * justified is measured by its own layout, where the caret at a line's very end is measured
 * on that line rather than at the start of the next.
 */

/** The lines of a justified block's [Layout], each set on its own; the layout still says where each line is vertically. */
class JustifiedLines internal constructor(private val lines: Array<SetLine>) {
    operator fun get(line: Int) = lines[line]

    /** Draws every line on [canvas], translated to the layout's top left; lines outside the canvas's clip are skipped. */
    fun draw(canvas: Canvas, layout: Layout) {
        for (line in lines.indices) {
            if (canvas.quickReject(0f, layout.getLineTop(line).toFloat(), layout.width.toFloat(), layout.getLineBottom(line).toFloat())) continue
            val set = lines[line]
            canvas.withTranslation(set.dx, set.dy) { set.layout.draw(this) }
        }
    }
}

/**
 * One line, set on its own: [layout] holds the line's text from [start], [length] characters of
 * the block's text, of which the first [visible] aren't trailing spaces, after [lead] characters a
 * line break may put before them, and ends with the hyphen the break put after them, if any. It is
 * drawn [dx] and [dy] from its block layout's origin, on its line's baseline.
 */
class SetLine internal constructor(
    val layout: StaticLayout,
    val dx: Float,
    val dy: Float,
    private val start: Int,
    private val length: Int,
    private val visible: Int,
    private val lead: Int,
    /** Whether the line ends its paragraph, so a caret may sit after its trailing spaces. */
    private val last: Boolean,
    /** Whether the line holds text running against its paragraph's direction, so its ends aren't its edges. */
    private val mixed: Boolean,
) {
    /** Where the caret before the block layout's [offset] is drawn, from the block layout's left; the line's end is after its hyphen. */
    fun horizontal(offset: Int): Float {
        val local = offset - start
        return dx + layout.getPrimaryHorizontal(if (local >= length) layout.text.length else lead + max(0, local))
    }

    /** The block layout's offset whose caret is drawn nearest to [x]. */
    fun offsetFor(x: Float): Int = start + (layout.getOffsetForHorizontal(0, x - dx) - lead).coerceIn(0, if (last) length else visible)

    /** Where the line's drawn text starts and ends, its trailing spaces left out. */
    val left get() = if (mixed) dx + layout.getLineLeft(0) else min(horizontal(start), horizontal(start + visible))
    val right get() = if (mixed) dx + layout.getLineRight(0) else max(horizontal(start), horizontal(start + visible))

    /** Adds the outline of the block layout's characters from [from] up to [to] on this line to [path], when the line mixes directions. */
    fun selection(from: Int, to: Int, path: Path) {
        val part = Path()
        layout.getSelectionPath(lead + (from - start).coerceIn(0, length), lead + (to - start).coerceIn(0, length), part)
        part.offset(dx, dy)
        path.addPath(part)
    }
}

/**
 * Sets each line of [layout], broken as justified text, on its own, in [paint], the block's: every
 * line but a paragraph's last meets the layout's width.
 */
fun justify(layout: StaticLayout, paint: TextPaint): JustifiedLines {
    val space = paint.measureText(" ")
    val hyphen = if (paint.hasGlyph(HYPHEN)) HYPHEN else "-"
    return JustifiedLines(Array(layout.lineCount) { line -> setLine(layout, line, paint, space, hyphen) })
}

private fun setLine(layout: StaticLayout, line: Int, paint: TextPaint, space: Float, hyphen: String): SetLine {
    val text = layout.text
    val start = layout.getLineStart(line)
    val end = layout.getLineEnd(line)
    val last = line == layout.lineCount - 1 || (end > start && text[end - 1] == '\n')
    val contentEnd = if (end > start && text[end - 1] == '\n') end - 1 else end
    val visibleEnd = min(layout.visibleEnd(line), contentEnd)
    val (leadText, trailText, dropped) = layout.breakHyphens(line, visibleEnd, contentEnd, hyphen)
    val setText = SpannableStringBuilder(text, start, contentEnd - dropped)
    if (trailText.isNotEmpty()) setText.appendStyled(trailText)
    if (leadText.isNotEmpty()) setText.prependStyled(leadText)
    val lead = leadText.length
    // The line's text up to where its trailing spaces start, with its hyphen.
    val visibleSetEnd = if (trailText.isNotEmpty()) setText.length else lead + (visibleEnd - start - dropped).coerceAtLeast(0)

    var linePaint = paint
    val width = layout.width.toFloat()
    val natural = Layout.getDesiredWidth(setText, 0, visibleSetEnd, paint)
    // A paragraph's last line keeps its natural spacing, unless the breaker squeezed it to fit.
    if (!last || natural > width) {
        val spaces = (lead until visibleSetEnd).filter { setText[it] == ' ' || setText[it] == NO_BREAK_SPACE }
        val stretch = Stretch.of(width - natural, spaces.size, visibleSetEnd - lead, space, paint.textSize)
        var perSpace = stretch.perSpace
        var unspaced = natural
        if (stretch.letterSpacing != 0f) {
            val spaced = TextPaint().apply {
                set(paint)
                letterSpacing = stretch.letterSpacing
            }
            linePaint = spaced
            unspaced = Layout.getDesiredWidth(setText, 0, visibleSetEnd, spaced)
            if (spaces.isNotEmpty()) {
                perSpace = ((width - unspaced) / spaces.size).coerceAtMost(Stretch.mostStretch(space, paint.textSize))
            } else if (unspaced != natural) {
                // A line of one word takes its letter spacing as measured, so it ends at the edge rather than near it.
                val wanted = stretch.letterSpacing * (width - natural) / (unspaced - natural)
                spaced.letterSpacing = if (wanted > 0f) min(wanted, Stretch.MAX_LETTER_SPACING) else max(wanted, -Stretch.MAX_TIGHTENING)
            }
        }
        if (spaces.isNotEmpty() && (perSpace != 0f || linePaint.letterSpacing != 0f)) {
            val target = unspaced + perSpace * spaces.size
            // A space loses the letter spacing it had in the line once it is given its own, so it gets that back too.
            val added = perSpace + linePaint.letterSpacing * linePaint.textSize
            widenSpaces(setText, spaces, added)
            // A space in another size or face may take its letter spacing a hair differently, so what's left is shared once more.
            val short = target - Layout.getDesiredWidth(setText, 0, visibleSetEnd, linePaint)
            if (abs(short) > PRECISION) widenSpaces(setText, spaces, added + short / spaces.size)
        }
    }

    val rtl = layout.getParagraphDirection(line) == Layout.DIR_RIGHT_TO_LEFT
    // Room past the column, so a line that rounds a hair wider than it never wraps.
    val room = layout.width + ceil(paint.textSize).toInt()
    val setLayout = StaticLayout.Builder.obtain(setText, 0, setText.length, linePaint, room)
        .setAlignment(Layout.Alignment.ALIGN_NORMAL)
        .setTextDirection(if (rtl) TextDirectionHeuristics.RTL else TextDirectionHeuristics.LTR)
        .setBreakStrategy(LineBreaker.BREAK_STRATEGY_SIMPLE)
        .setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE)
        .setJustificationMode(LineBreaker.JUSTIFICATION_MODE_NONE)
        .setIncludePad(false)
        .setUseLineSpacingFromFallbacks(true)
        .setMaxLines(1)
        .build()
    return SetLine(
        layout = setLayout,
        // A right-to-left line is set against the right edge of its room, which is the column's.
        dx = if (rtl) (layout.width - room).toFloat() else 0f,
        dy = (layout.getLineBaseline(line) - setLayout.getLineBaseline(0)).toFloat(),
        start = start,
        length = contentEnd - dropped - start,
        visible = (visibleEnd - start).coerceAtMost(contentEnd - dropped - start),
        lead = lead,
        last = last,
        mixed = layout.mixed(line),
    )
}

/** Widens each of [spaces] in [text] by [pixels] (or narrows it, when negative). */
private fun widenSpaces(text: SpannableStringBuilder, spaces: List<Int>, pixels: Float) {
    for (at in spaces) {
        for (old in text.getSpans(at, at + 1, WordSpace::class.java)) text.removeSpan(old)
        text.setSpan(WordSpace(pixels), at, at + 1, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
    }
}

/**
 * A word space [pixels] wider than its glyph, as letter spacing on the space alone, which Android
 * measures to the fraction of a pixel and draws as part of the text, so underlines run on across it.
 * It comes after the line's other spans, so the size it divides by is the space's own.
 */
private class WordSpace(private val pixels: Float) : MetricAffectingSpan() {
    override fun updateMeasureState(paint: TextPaint) = apply(paint)

    override fun updateDrawState(paint: TextPaint) = apply(paint)

    private fun apply(paint: TextPaint) {
        paint.letterSpacing = pixels / paint.textSize
    }
}

/** Adds [added] at the end of the text, in the style of the character before it. */
private fun SpannableStringBuilder.appendStyled(added: String) {
    val at = length
    append(added)
    if (at == 0) return
    for (span in getSpans(at - 1, at, Any::class.java)) {
        if (getSpanEnd(span) == at) setSpan(span, getSpanStart(span), length, getSpanFlags(span))
    }
}

/** Puts [added] before the text, in the style of the character after it. */
private fun SpannableStringBuilder.prependStyled(added: String) {
    val before = length
    insert(0, added)
    if (before == 0) return
    for (span in getSpans(added.length, added.length + 1, Any::class.java)) {
        if (getSpanStart(span) == added.length) setSpan(span, 0, getSpanEnd(span), getSpanFlags(span))
    }
}

/**
 * What the line break drew around [line]: a hyphen before it, as Polish repeats the hyphen a line
 * breaks at, and one after it, where a word is broken, with how many of the line's last characters
 * the hyphen replaces, as Catalan's "l·l" breaks as "l-". The layout doesn't say, so this follows
 * Android's hyphenator: a word broken where the line had room for a break between words was
 * hyphenated, and a line that is all one word was hyphenated when the hyphen fits after it, or
 * else broken because the word is wider than the line.
 */
private fun Layout.breakHyphens(line: Int, visibleEnd: Int, contentEnd: Int, hyphen: String): Triple<String, String, Int> {
    val text = text
    val start = getLineStart(line)
    val end = getLineEnd(line)
    val lastChar = if (contentEnd > start) text[contentEnd - 1] else ' '
    val replaced = if (lastChar == MIDDLE_DOT) 1 else 0
    val inWord = contentEnd == end && visibleEnd == end && end < text.length && Character.isLetter(text[end]) &&
        (Character.isLetterOrDigit(lastChar) || isMark(lastChar) || lastChar == SOFT_HYPHEN || lastChar == MIDDLE_DOT)
    val trail = when {
        !inWord -> ""
        (start until end).any { isBreakBetweenWords(text[it]) } -> endHyphen(text, contentEnd - 1 - replaced, hyphen)
        else -> endHyphen(text, contentEnd - 1 - replaced, hyphen).takeIf {
            Layout.getDesiredWidth(text, start, contentEnd - replaced, paint) + paint.measureText(it) <= width + PRECISION
        }.orEmpty()
    }
    val afterHyphen = start > 0 && (text[start - 1] == '-' || text[start - 1] == '\u2010') && start < text.length && Character.isLetter(text[start])
    val lead = if (afterHyphen && languageAt(start) in REPEATS_HYPHEN) hyphen else ""
    return Triple(lead, trail, if (trail.isNotEmpty()) replaced else 0)
}

/** Where a line may break between words: a space, or a hyphen or dash in the text. */
private fun isBreakBetweenWords(c: Char) = Character.isWhitespace(c) || c == '-' || c in '\u2010'..'\u2014'

/** The language of the text at [offset], as its spans or the paint name it. */
private fun Layout.languageAt(offset: Int): String? {
    val spanned = text as? Spanned
    val span = spanned?.getSpans(offset, offset + 1, LocaleSpan::class.java)?.lastOrNull()
    return (span?.locale ?: paint.textLocale)?.language
}

/** Languages whose hyphenation repeats, at the start of the next line, a hyphen the line breaks at. */
private val REPEATS_HYPHEN = setOf("pl", "pt", "sl")

/** The hyphen a word broken after [at] takes, in its script. */
private fun endHyphen(text: CharSequence, at: Int, hyphen: String): String {
    var i = at
    while (i > 0 && !Character.isLetter(text[i])) i--
    return when (Character.UnicodeScript.of(Character.codePointAt(text, i))) {
        Character.UnicodeScript.ARMENIAN -> "\u058A"
        Character.UnicodeScript.HEBREW -> "\u05BE"
        Character.UnicodeScript.CANADIAN_ABORIGINAL -> "\u1400"
        else -> hyphen
    }
}

private fun isMark(c: Char) = Character.getType(c).let { it == Character.NON_SPACING_MARK.toInt() || it == Character.COMBINING_SPACING_MARK.toInt() }

private val NO_HYPHENS = Triple("", "", 0)
private const val SOFT_HYPHEN = '\u00AD'
private const val MIDDLE_DOT = '\u00B7'
private const val HYPHEN = "‐"
private const val NO_BREAK_SPACE = ' '

/** How near the column's edge, in pixels, a justified line must end. */
private const val PRECISION = 0.25f

/** Where the caret before [offset] is drawn, in pixels from the layout's left, on [line] (an offset at a line's end also ends the line before). */
fun Layout.drawnHorizontal(offset: Int, justified: JustifiedLines?, line: Int = getLineForOffset(offset)): Float {
    if (justified != null) return justified[line].horizontal(offset)
    return if (offset == getLineEnd(line)) naturalEnd(line, offset) else getPrimaryHorizontal(offset)
}

/** The offset on [line] whose caret is drawn nearest to [x]. */
fun Layout.drawnOffsetForHorizontal(line: Int, x: Float, justified: JustifiedLines?): Int =
    justified?.get(line)?.offsetFor(x) ?: getOffsetForHorizontal(line, x)

/** Where the drawn text of [line] starts horizontally, in pixels from the layout's left. */
fun Layout.drawnLineLeft(line: Int, justified: JustifiedLines?): Float = justified?.get(line)?.left ?: getLineLeft(line)

/** Where the drawn text of [line] ends horizontally, in pixels from the layout's left. */
fun Layout.drawnLineRight(line: Int, justified: JustifiedLines?): Float = justified?.get(line)?.right ?: getLineRight(line)

/** The outline of the characters from [start] up to [end] as they are drawn, one rectangle per line. */
fun Layout.drawnSelectionPath(start: Int, end: Int, justified: JustifiedLines?, path: Path) {
    path.reset()
    if (start >= end) return
    for (line in getLineForOffset(start)..getLineForOffset(end - 1)) {
        val lineEnd = getLineEnd(line)
        val from = max(start, getLineStart(line))
        val to = min(end, lineEnd)
        // A range that runs on past the line covers the line up to where its text ends.
        val until = if (to == lineEnd && end > lineEnd) visibleEnd(line) else to
        if (mixed(line)) {
            if (justified != null) {
                justified[line].selection(from, until, path)
            } else {
                val part = Path()
                getSelectionPath(from, to, part)
                path.addPath(part)
            }
            continue
        }
        val a = drawnHorizontal(from, justified, line)
        val b = drawnHorizontal(until, justified, line)
        path.addRect(min(a, b), getLineTop(line).toFloat(), max(a, b), getLineBottom(line).toFloat(), Path.Direction.CW)
    }
}

/**
 * Where the caret before [offset] sits on [line]. At the very end of a line Layout would measure
 * the start of the next line, so the last character, and the hyphen a broken word gets, are
 * measured instead.
 */
private fun Layout.naturalEnd(line: Int, offset: Int): Float {
    if (offset < getLineEnd(line) || offset <= getLineStart(line) || line == lineCount - 1) return getPrimaryHorizontal(offset)
    val last = getPrimaryHorizontal(offset - 1)
    val hyphen = if (Character.isLetter(text[offset - 1])) paint.measureText("-") else 0f
    val advance = Layout.getDesiredWidth(text, offset - 1, offset, paint) + hyphen
    return if (isRtl(line)) last - advance else last + advance
}

/** Where the text of [line] ends, before its trailing spaces. */
private fun Layout.visibleEnd(line: Int): Int {
    val start = getLineStart(line)
    var end = getLineEnd(line)
    while (end > start && isLineEndSpace(text[end - 1])) end--
    return end
}

private fun Layout.isRtl(line: Int) = getParagraphDirection(line) == Layout.DIR_RIGHT_TO_LEFT

/** Whether [line] holds text running against its paragraph's direction. */
private fun Layout.mixed(line: Int): Boolean {
    val rtl = isRtl(line)
    for (i in getLineStart(line) until visibleEnd(line)) {
        val direction = Character.getDirectionality(text[i])
        val against = if (rtl) direction == Character.DIRECTIONALITY_LEFT_TO_RIGHT
        else direction == Character.DIRECTIONALITY_RIGHT_TO_LEFT || direction == Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC
        if (against) return true
    }
    return false
}

/** The spaces at a line's end that never stretch, as the platform counts them. */
private fun isLineEndSpace(c: Char) =
    c == ' ' || c == '\t' || c == '\n' || c == ' ' || (c in ' '..' ' && c != ' ') || c == ' ' || c == '　'
