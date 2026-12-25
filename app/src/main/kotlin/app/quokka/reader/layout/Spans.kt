package app.quokka.reader.layout

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Spannable
import android.text.SpannableString
import android.text.Spanned
import android.text.TextPaint
import android.text.style.ClickableSpan
import android.text.style.LineHeightSpan
import android.text.style.LocaleSpan
import android.text.style.MetricAffectingSpan
import android.text.style.RelativeSizeSpan
import android.text.style.ReplacementSpan
import android.text.style.StrikethroughSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.text.style.UnderlineSpan
import android.view.View
import app.quokka.engine.model.BlockRange
import app.quokka.engine.model.Code
import app.quokka.engine.model.Emphasis
import app.quokka.engine.model.ExternalTarget
import app.quokka.engine.model.InlineFormula
import app.quokka.engine.model.InlineImage
import app.quokka.engine.model.InternalTarget
import app.quokka.engine.model.Language
import app.quokka.engine.model.Link
import app.quokka.engine.model.NoteRef
import app.quokka.engine.model.Reading
import app.quokka.engine.model.SmallCaps
import app.quokka.engine.model.Span
import app.quokka.engine.model.Strikethrough
import app.quokka.engine.model.Strong
import app.quokka.engine.model.StyledText
import app.quokka.engine.model.Subscript
import app.quokka.engine.model.Superscript
import app.quokka.engine.model.Underline
import java.util.Locale
import kotlin.math.roundToInt

/** Turns the engine's styled text into Android styled text. */
internal class Spans(private val typography: Typography, private val pictures: Pictures) {
    private val bodyLineHeight = LineHeightSpan.Standard(typography.lineHeight)
    /**
     * [lineHeight] is enforced on every line, so a superscript or an inline picture never makes
     * one line taller than the others. [lang] is the block's language when it differs from the book's.
     * The text belongs to block [block] of its passage, where its links lead from, and its lines are
     * [width] pixels wide, which no picture in them is wider than.
     */
    fun spannable(styled: StyledText, paint: TextPaint, lineHeight: Int, lang: String?, block: Int, width: Int): Spannable {
        val formulas = styled.spans.filter { it.style is InlineFormula && it.start >= 0 && it.start < it.end && it.end <= styled.text.length }
        val text = SpannableString(withFormulas(styled.text, formulas))
        var units: TextUnits? = null
        var holdsPictures = formulas.isNotEmpty()
        val readings = ArrayList<Span>(0)
        for (span in styled.spans) {
            if (span.start >= span.end || span.start < 0 || span.end > styled.text.length) continue
            val android: Any = when (val style = span.style) {
                Emphasis -> StyleSpan(Typeface.ITALIC)
                Strong -> StyleSpan(Typeface.BOLD)
                SmallCaps -> SmallCapsSpan()
                Underline -> UnderlineSpan()
                Strikethrough -> StrikethroughSpan()
                Superscript -> ScriptSpan(up = true)
                Subscript -> ScriptSpan(up = false)
                Code -> {
                    text.setSpan(RelativeSizeSpan(0.88f), span.start, span.end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                    TypefaceSpan(Typeface.MONOSPACE)
                }
                is Link -> LinkSpan(
                    when (val target = style.target) {
                        is InternalTarget -> Tap.Jump(target.range)
                        is ExternalTarget -> Tap.Web(target.url)
                    },
                    block,
                )
                is NoteRef -> {
                    // A note reference reads as one, raised and smaller, even where the book sets it on the line.
                    val raised = styled.spans.any { it.style == Superscript && it.start <= span.start && it.end >= span.end }
                    if (!raised) text.setSpan(ScriptSpan(up = true), span.start, span.end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                    LinkSpan(Tap.Note(style.target), block)
                }
                is Language -> LocaleSpan(Locale.forLanguageTag(style.tag))
                is Reading -> {
                    readings += span
                    continue
                }
                is InlineFormula -> {
                    text.setFormula(style, span.start, span.end, styled.text.substring(span.start, span.end), width)
                    continue
                }
                is InlineImage -> {
                    holdsPictures = true
                    val measured = units ?: TextUnits(paint.textSize, xHeight(paint)).also { units = it }
                    InlinePictureSpan(
                        pictures.inline(style.source, measured, width, style.size),
                        style.alt,
                        descent = style.size?.descent(measured) ?: (paint.textSize * 0.2f),
                    )
                }
            }
            text.setSpan(android, span.start, span.end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        if (lang != null) text.setSpan(LocaleSpan(Locale.forLanguageTag(lang)), 0, text.length, Spannable.SPAN_INCLUSIVE_INCLUSIVE)
        if (readings.isNotEmpty()) {
            // Last, because a reading is fitted to its characters as every other style leaves them.
            val small = ReadingSpan.paint(paint)
            for (span in readings) ReadingSpan.set(text, (span.style as Reading).text, span.start, span.end, paint, small)
        }
        val height = when {
            holdsPictures || readings.isNotEmpty() -> LineHeight(
                lineHeight,
                roomAround = paint.textSize * 0.15f,
                ascent = if (readings.isEmpty()) 0f else ReadingSpan.ascent(paint.textSize),
            )
            lineHeight == typography.lineHeight -> bodyLineHeight
            else -> LineHeightSpan.Standard(lineHeight)
        }
        text.setSpan(height, 0, text.length, Spannable.SPAN_INCLUSIVE_INCLUSIVE)
        return text
    }
}

/** How tall the font's lowercase x is, which a picture sized in ex follows. */
internal fun xHeight(paint: TextPaint): Float {
    val bounds = Rect()
    paint.getTextBounds("x", 0, 1, bounds)
    return bounds.height().toFloat().takeIf { it > 0 } ?: (paint.textSize / 2)
}

/**
 * Every line of text that holds pictures is [height] pixels tall, as every other line is, so a
 * superscript never makes one line taller than the others; only a picture taller than the line, as
 * a formula with a fraction, makes its line taller, with [roomAround] pixels of air above and below it.
 * A block with readings over its characters asks for [ascent] pixels above every baseline, so its
 * lines stay evenly spaced whether or not each of them holds one.
 */
internal class LineHeight(private val height: Int, private val roomAround: Float, private val ascent: Float = 0f) : LineHeightSpan {
    private val standard = LineHeightSpan.Standard(height)

    override fun chooseHeight(text: CharSequence, start: Int, end: Int, spanstartv: Int, lineHeight: Int, fm: Paint.FontMetricsInt) {
        standard.chooseHeight(text, start, end, spanstartv, lineHeight, fm)
        fm.ascent = minOf(fm.ascent, -ascent.roundToInt())
        val spanned = text as? Spanned ?: return
        for (span in spanned.getSpans(start, end, InlinePictureSpan::class.java)) {
            val picture = span.picture ?: continue
            if (spanned.getSpanStart(span) !in start until end) continue
            fm.ascent = minOf(fm.ascent, -(picture.height - span.descent + roomAround).roundToInt())
            fm.descent = maxOf(fm.descent, (span.descent + roomAround).roundToInt())
        }
        for (span in spanned.getSpans(start, end, FormulaSpan::class.java)) {
            val formula = span.drawing ?: continue
            if (spanned.getSpanStart(span) !in start until end) continue
            fm.ascent = minOf(fm.ascent, -(formula.ascent - span.shift + roomAround).roundToInt())
            fm.descent = maxOf(fm.descent, (formula.descent + span.shift + roomAround).roundToInt())
        }
    }
}

/** What a tap on the text can reach. */
sealed interface Tap {
    /** A link to another place in the book. */
    data class Jump(val range: BlockRange) : Tap

    /** A link that leaves the book. */
    data class Web(val url: String) : Tap

    /** A footnote or endnote reference. */
    data class Note(val range: BlockRange) : Tap

    /** A table squeezed narrower than its words, drawn at [bounds] in its block; it opens at its natural width. */
    class Table(val table: app.quokka.engine.model.Table, val bounds: RectF) : Tap

    /** A picture, as drawn at [bounds] in its block, and what it shows in words. */
    class Picture(val picture: app.quokka.reader.layout.Picture, val alt: String, val bounds: RectF) : Tap

    /** A formula drawn smaller than the text to fit its line, at [bounds] in its block, and how it reads in words. */
    class Formula(val formula: FormulaDrawing, val alt: String, val bounds: RectF) : Tap

    /** The [FinishCard]'s button back to the library, at ([x], [y]) inside it. */
    data class Library(val x: Float, val y: Float) : Tap
}

/** A view that follows the links in the text it draws, when TalkBack activates one. */
interface LinkFollower {
    fun follow(link: LinkSpan)
}

/**
 * A link from block [block] of its passage: the accent color and no underline, like links in the
 * system's own apps. Taps find links by where they land; TalkBack lists them from the text it reads
 * and clicks them here.
 */
class LinkSpan(val tap: Tap, val block: Int) : ClickableSpan() {
    override fun onClick(widget: View) {
        (widget as? LinkFollower)?.follow(this)
    }

    override fun updateDrawState(paint: TextPaint) {
        paint.color = paint.linkColor
        paint.isUnderlineText = false
    }
}

/** Small capitals from the font itself, never faked by shrinking capitals. */
internal class SmallCapsSpan : MetricAffectingSpan() {
    override fun updateMeasureState(paint: TextPaint) = apply(paint)

    override fun updateDrawState(paint: TextPaint) = apply(paint)

    private fun apply(paint: TextPaint) {
        paint.fontFeatureSettings = SMALL_CAPS
    }

    private companion object {
        const val SMALL_CAPS = "'smcp'"
    }
}

/** Superscript and subscript: smaller, and shifted off the baseline. */
internal class ScriptSpan(private val up: Boolean) : MetricAffectingSpan() {
    override fun updateMeasureState(paint: TextPaint) = apply(paint)

    override fun updateDrawState(paint: TextPaint) = apply(paint)

    private fun apply(paint: TextPaint) {
        val ascent = paint.ascent()
        paint.baselineShift += if (up) (ascent * 0.4f).roundToInt() else -(ascent * 0.2f).roundToInt()
        paint.textSize *= 0.7f
    }
}

/**
 * A picture inside a line of text, its bottom [descent] pixels below the baseline. [alt] says what
 * it shows, and TalkBack reads it in its place.
 */
internal class InlinePictureSpan(val picture: Picture?, val alt: String, val descent: Float) : ReplacementSpan() {
    private val bounds = RectF()

    init {
        if (alt.isNotBlank()) contentDescription = alt
    }

    override fun getSize(paint: Paint, text: CharSequence?, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int = picture?.width ?: 0

    override fun draw(canvas: Canvas, text: CharSequence?, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: Paint) {
        val picture = picture ?: return
        if (picture.open) return
        place(x, y, bounds)
        picture.draw(canvas, bounds, paint)
    }

    /** Where the picture is drawn when its line's baseline is at [baseline] and it starts at [x]. */
    fun place(x: Float, baseline: Int, bounds: RectF) {
        val picture = picture ?: return bounds.setEmpty()
        val bottomEdge = baseline + descent
        bounds.set(x, bottomEdge - picture.height, x + picture.width, bottomEdge)
    }
}
