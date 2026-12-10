package app.quokka.reader.layout

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Spannable
import android.text.SpannableString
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
import app.quokka.engine.model.InlineImage
import app.quokka.engine.model.InternalTarget
import app.quokka.engine.model.Language
import app.quokka.engine.model.Link
import app.quokka.engine.model.NoteRef
import app.quokka.engine.model.SmallCaps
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
    /**
     * [lineHeight] is enforced on every line, so a superscript or an inline picture never makes
     * one line taller than the others. [lang] is the block's language when it differs from the book's.
     * The text belongs to block [block] of its passage, where its links lead from.
     */
    fun spannable(styled: StyledText, paint: TextPaint, lineHeight: Int, lang: String?, block: Int): Spannable {
        val text = SpannableString(styled.text)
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
                is InlineImage -> InlinePictureSpan(pictures.inline(style.source, paint.textSize), style.alt, paint.textSize)
            }
            text.setSpan(android, span.start, span.end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        if (lang != null) text.setSpan(LocaleSpan(Locale.forLanguageTag(lang)), 0, text.length, Spannable.SPAN_INCLUSIVE_INCLUSIVE)
        text.setSpan(LineHeightSpan.Standard(lineHeight), 0, text.length, Spannable.SPAN_INCLUSIVE_INCLUSIVE)
        return text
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

/** A picture inside a line of text, as tall as the text around it. [alt] says what it shows, and TalkBack reads it in its place. */
internal class InlinePictureSpan(val picture: Picture?, val alt: String, private val textSize: Float) : ReplacementSpan() {
    private val bounds = RectF()

    init {
        if (alt.isNotBlank()) contentDescription = alt
    }

    override fun getSize(paint: Paint, text: CharSequence?, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int = picture?.width ?: 0

    override fun draw(canvas: Canvas, text: CharSequence?, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: Paint) {
        val picture = picture ?: return
        if (picture.open) return
        val bitmap = picture.bitmap ?: return
        place(x, y, bounds)
        canvas.drawBitmap(bitmap, null, bounds, paint)
    }

    /** Where the picture is drawn when its line's baseline is at [baseline] and it starts at [x]. */
    fun place(x: Float, baseline: Int, bounds: RectF) {
        val picture = picture ?: return bounds.setEmpty()
        val bottomEdge = baseline + textSize * 0.2f
        bounds.set(x, bottomEdge - picture.height, x + picture.width, bottomEdge)
    }
}
