package app.quokka.reader.layout

import android.graphics.Canvas
import android.graphics.Path
import android.graphics.Rect
import android.graphics.text.LineBreaker
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import android.text.style.CharacterStyle
import android.text.style.LocaleSpan
import androidx.core.graphics.withTranslation
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/*
 * Justified text, broken into lines by Android and set by Quokka. Android's justification puts a
 * line's whole slack into its word spaces, squeezing them by up to a third to fit one more word and
 * stretching them without limit, so on a phone's short line the words of one line run together and
 * the next opens holes. Each line is instead set on its own, its slack shared between word spaces
 * and letters within [Stretch]'s limits via Paint's native word and letter spacing.
 *
 * Unstyled single-direction lines draw and measure directly through Canvas.drawTextRun and
 * Paint.getRunAdvance/getOffsetForAdvance without building a per-line StaticLayout or copying into
 * a SpannableStringBuilder. Styled or mixed-direction lines use a one-line StaticLayout with the
 * same word and letter spacing. Every position in justified text comes from the exact paint and
 * text that draws it. Text that isn't justified is measured by its own layout, where the caret at
 * a line's very end is measured on that line rather than at the start of the next.
 */

/** The lines of a justified block's [Layout], each set on its own; the layout still says where each line is vertically. */
class JustifiedLines internal constructor(
    private val lines: Array<SetLine>,
    private val basePaint: TextPaint,
) {
    operator fun get(line: Int) = lines[line]

    /** Draws every visible line on [canvas], translated to the layout's top left; lines outside the canvas's clip are skipped. */
    fun draw(canvas: Canvas, layout: Layout) {
        if (lines.isEmpty()) return
        val clip = scratchRect()
        if (!canvas.getClipBounds(clip)) return
        val first = layout.getLineForVertical(clip.top)
        val last = layout.getLineForVertical(clip.bottom)
        drawLines(canvas, layout, first, last, clip.top, clip.bottom)
    }

    /** Draws lines [first]..[last] on [canvas] without clip culling, for recording into a RenderNode. */
    internal fun drawRange(canvas: Canvas, layout: Layout, first: Int = 0, last: Int = lines.lastIndex) {
        if (lines.isEmpty() || first > last) return
        drawLines(canvas, layout, first, last, Int.MIN_VALUE, Int.MAX_VALUE)
    }

    private fun drawLines(canvas: Canvas, layout: Layout, first: Int, last: Int, clipTop: Int, clipBottom: Int) {
        var drawPaint: TextPaint? = null
        var curWordSpacing = 0f
        var curLetterSpacing = 0f
        for (line in first..last) {
            if (clipTop != Int.MIN_VALUE && (layout.getLineBottom(line) <= clipTop || layout.getLineTop(line) >= clipBottom)) continue
            val set = lines[line]
            val styled = set.styledLayout
            if (styled != null) {
                canvas.withTranslation(set.dx, set.dy) { styled.draw(this) }
            } else if (set.sourceStart < set.sourceVisibleEnd) {
                val paint = drawPaint ?: scratchPaint().also {
                    it.set(basePaint)
                    curWordSpacing = it.wordSpacing
                    curLetterSpacing = it.letterSpacing
                    drawPaint = it
                }
                if (curWordSpacing != set.wordSpacing) {
                    paint.wordSpacing = set.wordSpacing
                    curWordSpacing = set.wordSpacing
                }
                if (curLetterSpacing != set.letterSpacing) {
                    paint.letterSpacing = set.letterSpacing
                    curLetterSpacing = set.letterSpacing
                }
                canvas.drawTextRun(
                    set.source,
                    set.sourceStart,
                    set.sourceVisibleEnd,
                    set.sourceStart,
                    set.sourceVisibleEnd,
                    set.dx,
                    set.baseline,
                    set.rtl,
                    paint,
                )
            }
        }
    }
}

/**
 * One line, set on its own: either drawn directly from [source][[sourceStart]..[sourceEnd]) with
 * [wordSpacing] and [letterSpacing], or through [styledLayout] when the line carries inline styles,
 * tabs or mixed directions. It represents [length] characters of the block's text from [start], of
 * which the first [visible] aren't trailing spaces, after [lead] characters a line break may put
 * before them, and ends with the hyphen the break put after them, if any.
 */
class SetLine internal constructor(
    internal val styledLayout: StaticLayout?,
    internal val basePaint: TextPaint,
    internal val source: String,
    internal val sourceStart: Int,
    internal val sourceEnd: Int,
    internal val sourceVisibleEnd: Int,
    val dx: Float,
    val dy: Float,
    internal val baseline: Float,
    val wordSpacing: Float,
    val letterSpacing: Float,
    private val drawnWidth: Float,
    internal val rtl: Boolean,
    private val start: Int,
    private val length: Int,
    private val visible: Int,
    private val lead: Int,
    /** Whether the line ends its paragraph, so a caret may sit after its trailing spaces. */
    private val last: Boolean,
    /** Whether the line holds text running against its paragraph's direction, so its ends aren't its edges. */
    internal val mixed: Boolean,
) {
    /** The exact characters this line sets, including any break hyphens. */
    val text: CharSequence get() = styledLayout?.text ?: source.substring(sourceStart, sourceEnd)

    /** Where the caret before the block layout's [offset] is drawn, from the block layout's left; the line's end is after its hyphen. */
    fun horizontal(offset: Int): Float {
        val local = offset - start
        val styled = styledLayout
        if (styled != null) {
            return dx + styled.getPrimaryHorizontal(if (local >= length) styled.text.length else lead + max(0, local))
        }
        val target = if (local >= length) sourceEnd else sourceStart + lead + max(0, local)
        if (!rtl) {
            if (target <= sourceStart || sourceStart >= sourceEnd) return dx
            val paint = preparedPaint()
            return dx + paint.getRunAdvance(source, sourceStart, sourceEnd, sourceStart, sourceEnd, false, min(target, sourceEnd))
        }
        val rightEdge = dx + drawnWidth
        if (target <= sourceStart || sourceStart >= sourceEnd) return rightEdge
        val runEnd = if (target > sourceVisibleEnd) sourceEnd else sourceVisibleEnd
        if (sourceStart >= runEnd) return rightEdge
        val paint = preparedPaint()
        return rightEdge - paint.getRunAdvance(source, sourceStart, runEnd, sourceStart, runEnd, true, min(target, runEnd))
    }

    /** The block layout's offset whose caret is drawn nearest to [x]. */
    fun offsetFor(x: Float): Int {
        val styled = styledLayout
        if (styled != null) {
            return start + (styled.getOffsetForHorizontal(0, x - dx) - lead).coerceIn(0, if (last) length else visible)
        }
        val runEnd = if (last) sourceEnd else sourceVisibleEnd
        if (sourceStart >= runEnd) return start
        val paint = preparedPaint()
        val advance = if (rtl) (dx + drawnWidth) - x else x - dx
        val pos = paint.getOffsetForAdvance(source, sourceStart, runEnd, sourceStart, runEnd, rtl, advance) - sourceStart
        return start + (pos - lead).coerceIn(0, if (last) length else visible)
    }

    /** Where the line's drawn text starts and ends, its trailing spaces left out. */
    val left: Float
        get() = when {
            styledLayout == null -> dx
            mixed -> dx + styledLayout.getLineLeft(0)
            else -> min(horizontal(start), horizontal(start + visible))
        }

    val right: Float
        get() = when {
            styledLayout == null -> dx + drawnWidth
            mixed -> dx + styledLayout.getLineRight(0)
            else -> max(horizontal(start), horizontal(start + visible))
        }

    /** Adds the outline of the block layout's characters from [from] up to [to] on this line to [path], when the line mixes directions. */
    fun selection(from: Int, to: Int, path: Path) {
        val styled = styledLayout ?: return
        val part = scratchPath().apply { reset() }
        styled.getSelectionPath(lead + (from - start).coerceIn(0, length), lead + (to - start).coerceIn(0, length), part)
        part.offset(dx, dy)
        path.addPath(part)
    }

    private fun preparedPaint(): TextPaint = scratchPaint().apply {
        set(basePaint)
        wordSpacing = this@SetLine.wordSpacing
        letterSpacing = this@SetLine.letterSpacing
    }
}

/**
 * Sets each line of [layout], broken as justified text, on its own, in [paint], the block's: every
 * line but a paragraph's last meets the layout's width.
 */
fun justify(
    layout: StaticLayout,
    paint: TextPaint,
    spaceWidth: Float = paint.measureText(" "),
    hyphen: String = defaultHyphen(paint),
): JustifiedLines {
    val text = layout.text
    val plain = text.toString()
    val spanned = text as? Spanned
    var paragraphPaint = paint
    var paragraphSpace = spaceWidth
    val isFullLocale: (CharacterStyle) -> Boolean = {
        spanned != null && it is LocaleSpan && spanned.getSpanStart(it) == 0 && spanned.getSpanEnd(it) == text.length
    }
    val styles = spanned?.getSpans(0, text.length, CharacterStyle::class.java)
    val fullLocale = (styles?.lastOrNull(isFullLocale) as? LocaleSpan)?.locale
    if (fullLocale != null) {
        // A full-paragraph language span folds into the paint, keeping unstyled lines on the plain path.
        paragraphPaint = paint.copy().apply { textLocale = fullLocale }
        paragraphSpace = paragraphPaint.measureText(" ")
    }
    val otherSpans = styles?.filterNot(isFullLocale).orEmpty()
    val workPaint = scratchPaint()
    val lines = Array(layout.lineCount) { line ->
        setLine(layout, line, text, plain, spanned, otherSpans, paragraphPaint, workPaint, paragraphSpace, hyphen)
    }
    return JustifiedLines(lines, paragraphPaint)
}

/** The hyphen glyph [paint] draws for broken words. */
internal fun defaultHyphen(paint: TextPaint): String = if (paint.hasGlyph(HYPHEN)) HYPHEN else "-"

/** Computes word and letter spacing for one line, re-measuring when letter spacing changes. */
private inline fun computeSpacing(
    width: Float,
    natural: Float,
    spaceCount: Int,
    charCount: Int,
    space: Float,
    textSize: Float,
    measureWithLetterSpacing: (Float) -> Float,
    onResult: (wordSpacing: Float, letterSpacing: Float, unspaced: Float) -> Unit,
) {
    val stretch = Stretch.of(width - natural, spaceCount, charCount, space, textSize)
    var letterSpacing = stretch.letterSpacing
    var wordSpacing = stretch.perSpace
    var unspaced = natural
    if (letterSpacing != 0f) {
        unspaced = measureWithLetterSpacing(letterSpacing)
        if (spaceCount > 0) {
            val maxWord = max(0f, Stretch.mostStretch(space, textSize) - max(0f, letterSpacing) * textSize)
            wordSpacing = ((width - unspaced) / spaceCount).coerceAtMost(maxWord)
        } else if (unspaced != natural) {
            // A line of one word takes its letter spacing as measured, so it ends at the edge rather than near it.
            val wanted = letterSpacing * (width - natural) / (unspaced - natural)
            letterSpacing = if (wanted > 0f) min(wanted, Stretch.MAX_LETTER_SPACING) else max(wanted, -Stretch.MAX_TIGHTENING)
            unspaced = measureWithLetterSpacing(letterSpacing)
            wordSpacing = 0f
        }
    }
    onResult(wordSpacing, letterSpacing, unspaced)
}

private fun setLine(
    layout: StaticLayout,
    line: Int,
    text: CharSequence,
    plain: String,
    spanned: Spanned?,
    otherSpans: List<CharacterStyle>,
    paint: TextPaint,
    workPaint: TextPaint,
    space: Float,
    hyphen: String,
): SetLine {
    val start = layout.getLineStart(line)
    val end = layout.getLineEnd(line)
    val last = line == layout.lineCount - 1 || (end > start && plain[end - 1] == '\n')
    val contentEnd = if (end > start && plain[end - 1] == '\n') end - 1 else end
    val visibleEnd = min(layout.visibleEnd(line), contentEnd)
    val (leadText, trailText, dropped) = layout.breakHyphens(line, visibleEnd, contentEnd, hyphen)
    val lead = leadText.length
    val rtl = layout.getParagraphDirection(line) == Layout.DIR_RIGHT_TO_LEFT
    val mixed = layout.mixed(line, start, visibleEnd, rtl)
    val lineEnd = contentEnd - dropped
    val lineHasSpans = spanned != null && otherSpans.any { spanned.getSpanStart(it) < lineEnd && spanned.getSpanEnd(it) > start }
    val useStyledLayout = lineHasSpans || mixed || layout.getLineContainsTab(line)

    val width = layout.width.toFloat()
    val length = contentEnd - dropped - start
    val visible = (visibleEnd - start).coerceAtMost(length)

    if (!useStyledLayout) {
        val source: String
        val sourceStart: Int
        val sourceEnd: Int
        val sourceVisibleEnd: Int
        if (leadText.isEmpty() && trailText.isEmpty()) {
            source = plain
            sourceStart = start
            sourceEnd = contentEnd
            sourceVisibleEnd = visibleEnd
        } else {
            source = buildString(lead + length + trailText.length) {
                append(leadText)
                append(plain, start, contentEnd - dropped)
                append(trailText)
            }
            sourceStart = 0
            sourceEnd = source.length
            sourceVisibleEnd = if (trailText.isNotEmpty()) source.length else lead + (visibleEnd - start - dropped).coerceAtLeast(0)
        }

        val natural = if (sourceStart < sourceVisibleEnd) {
            paint.getRunAdvance(source, sourceStart, sourceVisibleEnd, sourceStart, sourceVisibleEnd, rtl, sourceVisibleEnd)
        } else {
            0f
        }

        var wordSpacing = 0f
        var letterSpacing = 0f
        var drawnWidth = natural

        // A paragraph's last line keeps its natural spacing, unless the breaker squeezed it to fit.
        if (!last || natural > width) {
            val spaceCount = countSpaces(source, sourceStart + lead, sourceVisibleEnd)
            workPaint.set(paint)
            workPaint.wordSpacing = 0f
            computeSpacing(
                width = width,
                natural = natural,
                spaceCount = spaceCount,
                charCount = sourceVisibleEnd - (sourceStart + lead),
                space = space,
                textSize = paint.textSize,
                measureWithLetterSpacing = { ls ->
                    workPaint.letterSpacing = ls
                    workPaint.getRunAdvance(source, sourceStart, sourceVisibleEnd, sourceStart, sourceVisibleEnd, rtl, sourceVisibleEnd)
                },
            ) { ws, ls, unspaced ->
                wordSpacing = ws
                letterSpacing = ls
                drawnWidth = unspaced + ws * spaceCount
            }
        }

        return SetLine(
            styledLayout = null,
            basePaint = paint,
            source = source,
            sourceStart = sourceStart,
            sourceEnd = sourceEnd,
            sourceVisibleEnd = sourceVisibleEnd,
            dx = if (rtl) width - drawnWidth else 0f,
            dy = 0f,
            baseline = layout.getLineBaseline(line).toFloat(),
            wordSpacing = wordSpacing,
            letterSpacing = letterSpacing,
            drawnWidth = drawnWidth,
            rtl = rtl,
            start = start,
            length = length,
            visible = visible,
            lead = lead,
            last = last,
            mixed = false,
        )
    }

    val setText = SpannableStringBuilder(text, start, contentEnd - dropped)
    // The line is broken already, and word spacing widens only ordinary spaces.
    for (i in setText.indices) if (setText[i] == NO_BREAK_SPACE) setText.replace(i, i + 1, " ")
    if (trailText.isNotEmpty()) setText.appendStyled(trailText)
    if (leadText.isNotEmpty()) setText.prependStyled(leadText)
    // The line's text up to where its trailing spaces start, with its hyphen.
    val visibleSetEnd = if (trailText.isNotEmpty()) setText.length else lead + (visibleEnd - start - dropped).coerceAtLeast(0)

    var linePaint = paint
    var wordSpacing = 0f
    var letterSpacing = 0f
    val natural = Layout.getDesiredWidth(setText, 0, visibleSetEnd, paint)
    // A paragraph's last line keeps its natural spacing, unless the breaker squeezed it to fit.
    if (!last || natural > width) {
        val spaceCount = countSpaces(setText, lead, visibleSetEnd)
        var spacedPaint: TextPaint? = null
        computeSpacing(
            width = width,
            natural = natural,
            spaceCount = spaceCount,
            charCount = (lead until visibleSetEnd).count { setText[it] != WORD_JOINER },
            space = space,
            textSize = paint.textSize,
            measureWithLetterSpacing = { ls ->
                val p = spacedPaint ?: paint.copy().also {
                    spacedPaint = it
                    linePaint = it
                }
                p.letterSpacing = ls
                Layout.getDesiredWidth(setText, 0, visibleSetEnd, p)
            },
        ) { ws, ls, _ ->
            wordSpacing = ws
            letterSpacing = ls
        }
        if (spaceCount > 0 && wordSpacing != 0f) {
            val adjusted = if (linePaint === paint) paint.copy().also { linePaint = it } else linePaint
            adjusted.wordSpacing = wordSpacing
        }
    }

    // Room past the column, so a line that rounds a hair wider than it never wraps.
    val trailing = max(1, contentEnd - visibleEnd)
    val room = layout.width + ceil(paint.textSize).toInt() * trailing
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
        styledLayout = setLayout,
        basePaint = linePaint,
        source = "",
        sourceStart = 0,
        sourceEnd = 0,
        sourceVisibleEnd = 0,
        // A right-to-left line is set against the right edge of its room, which is the column's.
        dx = if (rtl) (layout.width - room).toFloat() else 0f,
        dy = (layout.getLineBaseline(line) - setLayout.getLineBaseline(0)).toFloat(),
        baseline = layout.getLineBaseline(line).toFloat(),
        wordSpacing = wordSpacing,
        letterSpacing = letterSpacing,
        drawnWidth = 0f,
        rtl = rtl,
        start = start,
        length = length,
        visible = visible,
        lead = lead,
        last = last,
        mixed = mixed,
    )
}

/** The Paint constructor drops TextPaint fields such as the link color. */
private fun TextPaint.copy() = TextPaint().also { it.set(this) }

/** Counts word spaces that Paint.wordSpacing widens in [text][[from]..[to]). */
private fun countSpaces(text: CharSequence, from: Int, to: Int): Int {
    var count = 0
    for (i in from until to) {
        val c = text[i]
        if (c == ' ' || c == NO_BREAK_SPACE) count++
    }
    return count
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
        (Character.isLetterOrDigit(lastChar) || isMark(lastChar) || lastChar == SOFT_HYPHEN || lastChar == MIDDLE_DOT) &&
        !breaksWithoutHyphen(text, end)
    val trail = when {
        !inWord -> ""
        hasBreakBetweenWords(text, start, end) -> endHyphen(text, contentEnd - 1 - replaced, hyphen)
        else -> endHyphen(text, contentEnd - 1 - replaced, hyphen).takeIf {
            Layout.getDesiredWidth(text, start, contentEnd - replaced, paint) + paint.measureText(it) <= width + PRECISION
        }.orEmpty()
    }
    val afterHyphen = start > 0 && (text[start - 1] == '-' || text[start - 1] == '\u2010') && start < text.length && Character.isLetter(text[start])
    val lead = if (afterHyphen && languageAt(start) in REPEATS_HYPHEN) hyphen else ""
    if (lead.isEmpty() && trail.isEmpty()) return NO_HYPHENS
    return Triple(lead, trail, if (trail.isNotEmpty()) replaced else 0)
}

/**
 * Whether the letters on either side of [offset] are of a script whose lines break between any two
 * characters or between words it writes without spaces, such as Japanese or Thai, and so take no hyphen.
 */
private fun breaksWithoutHyphen(text: CharSequence, offset: Int): Boolean =
    Character.UnicodeScript.of(Character.codePointBefore(text, offset)) in UNHYPHENATED ||
        Character.UnicodeScript.of(Character.codePointAt(text, offset)) in UNHYPHENATED

private val UNHYPHENATED = setOf(
    Character.UnicodeScript.HAN,
    Character.UnicodeScript.HIRAGANA,
    Character.UnicodeScript.KATAKANA,
    Character.UnicodeScript.BOPOMOFO,
    Character.UnicodeScript.HANGUL,
    Character.UnicodeScript.THAI,
    Character.UnicodeScript.LAO,
    Character.UnicodeScript.KHMER,
    Character.UnicodeScript.MYANMAR,
)

private fun hasBreakBetweenWords(text: CharSequence, start: Int, end: Int): Boolean {
    for (i in start until end) if (isBreakBetweenWords(text[i])) return true
    return false
}

/** Where a line may break between words: a space, or a hyphen or dash in the text. */
private fun isBreakBetweenWords(c: Char) = Character.isWhitespace(c) || c == '-' || c in '\u2010'..'\u2014'

/** The language of the text at [offset], as its spans or the paint name it. */
private fun Layout.languageAt(offset: Int): String? {
    val spanned = text as? Spanned
    val span = spanned?.getSpans(offset, offset + 1, LocaleSpan::class.java)?.lastOrNull()
    return (span?.locale ?: paint.textLocale).language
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

private val scratchPaintPool = ThreadLocal.withInitial(::TextPaint)
private val scratchRectPool = ThreadLocal.withInitial(::Rect)
private val scratchPathPool = ThreadLocal.withInitial(::Path)

private fun scratchPaint(): TextPaint = checkNotNull(scratchPaintPool.get())
private fun scratchRect(): Rect = checkNotNull(scratchRectPool.get())
private fun scratchPath(): Path = checkNotNull(scratchPathPool.get())

private val NO_HYPHENS = Triple("", "", 0)
private const val SOFT_HYPHEN = '\u00AD'
private const val MIDDLE_DOT = '\u00B7'
private const val HYPHEN = "‐"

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
        val isMixed = if (justified != null) justified[line].mixed else mixed(line)
        if (isMixed) {
            if (justified != null) {
                justified[line].selection(from, until, path)
            } else {
                val part = scratchPath().apply { reset() }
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
    val hyphen = if (Character.isLetter(text[offset - 1]) && !breaksWithoutHyphen(text, offset)) paint.measureText("-") else 0f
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
private fun Layout.mixed(line: Int, start: Int = getLineStart(line), end: Int = visibleEnd(line), rtl: Boolean = isRtl(line)): Boolean {
    if (!rtl) {
        // Right-to-left scripts start at U+0590 (Hebrew); Latin, Greek, Cyrillic and ASCII never run against LTR.
        for (i in start until end) {
            val c = text[i]
            if (c >= '\u0590') {
                val direction = Character.getDirectionality(c)
                if (direction == Character.DIRECTIONALITY_RIGHT_TO_LEFT || direction == Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC) return true
            }
        }
        return false
    }
    for (i in start until end) {
        if (Character.getDirectionality(text[i]) == Character.DIRECTIONALITY_LEFT_TO_RIGHT) return true
    }
    return false
}

/** The spaces at a line's end that never stretch, as the platform counts them. */
private fun isLineEndSpace(c: Char) =
    c == ' ' || c == '\t' || c == '\n' || c == ' ' || (c in ' '..' ' && c != ' ') || c == ' ' || c == '　'
