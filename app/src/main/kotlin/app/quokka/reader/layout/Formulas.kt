package app.quokka.reader.layout

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Picture
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Spannable
import android.text.Spanned
import android.text.TextPaint
import android.text.style.MetricAffectingSpan
import android.text.style.ReplacementSpan
import androidx.core.graphics.withTranslation
import app.quokka.engine.model.InlineFormula
import app.quokka.engine.model.MathNode
import app.quokka.engine.model.MathOperator
import app.quokka.engine.model.Span
import app.quokka.engine.model.StyledText
import java.text.Normalizer
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** The reader's typeface as formulas use it: upright, italic and bold, whatever the text around them is. */
private class TypefaceMath(typeface: Typeface?) : MathFont {
    private val upright = Typeface.create(typeface, Typeface.NORMAL)
    private val faces = arrayOf(upright, Typeface.create(upright, Typeface.BOLD), Typeface.create(upright, Typeface.ITALIC), Typeface.create(upright, Typeface.BOLD_ITALIC))
    private val bounds = Rect()
    private val measuring = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)

    fun apply(paint: Paint, face: MathFace, size: Float) {
        paint.typeface = faces[(if (face.italic) 2 else 0) + if (face.bold) 1 else 0]
        paint.textSize = size
    }

    /** Letters of an alphabet the phone doesn't have, such as script capitals, are shown plain. */
    override fun shown(text: String): String {
        if (text.all { it < '\u0250' }) return text
        measuring.typeface = upright
        val out = StringBuilder()
        text.codePoints().forEach { c ->
            val character = String(Character.toChars(c))
            out.append(if (measuring.hasGlyph(character)) character else Normalizer.normalize(character, Normalizer.Form.NFKD))
        }
        return out.toString()
    }

    override fun advance(text: String, face: MathFace, size: Float): Float {
        apply(measuring, face, size)
        return measuring.measureText(text)
    }

    override fun ink(text: String, face: MathFace, size: Float): Ink {
        // Whole pixels are too coarse for a small script, so the glyphs are measured large.
        apply(measuring, face, INK_SIZE)
        measuring.getTextBounds(text, 0, text.length, bounds)
        val scale = size / INK_SIZE
        return Ink(bounds.left * scale, bounds.top * scale, bounds.right * scale, bounds.bottom * scale)
    }

    private companion object {
        const val INK_SIZE = 200f
    }
}

/**
 * A formula laid out in the text's typeface and size, drawn smaller when it is wider than
 * [maxWidth]. Measures are in pixels as it is drawn.
 */
class FormulaDrawing(content: MathNode, private val textSize: Float, typeface: Typeface?, display: Boolean, maxWidth: Float) {
    private val font = TypefaceMath(typeface)
    private val box = MathLayout(font, textSize, bold = typeface?.isBold == true).layout(content, display)
    private val natural = max(1f, box.width + box.overhang)
    private val scale = min(1f, maxWidth / natural)
    val width = natural * scale
    val ascent = box.ascent * scale
    val descent = box.descent * scale

    /** Whether it had to shrink to fit, so it opens fullscreen at reading size. */
    val shrunk get() = scale < 0.98f

    fun draw(canvas: Canvas, x: Float, baseline: Float, color: Int) = draw(canvas, x, baseline, color, scale)

    private fun draw(canvas: Canvas, x: Float, baseline: Float, color: Int, scale: Float) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            this.color = color
            strokeJoin = Paint.Join.ROUND
        }
        canvas.withTranslation(x, baseline) {
            scale(scale, scale)
            draw(this, box, 0f, 0f, paint, Path())
        }
    }

    private fun draw(canvas: Canvas, box: MathBox, x: Float, y: Float, paint: Paint, path: Path) {
        for (mark in box.marks) when (mark) {
            is Mark.Glyphs -> {
                font.apply(paint, mark.face, mark.size)
                paint.style = Paint.Style.FILL
                if (mark.scaleX == 1f && mark.scaleY == 1f) {
                    canvas.drawText(mark.text, x + mark.x, y + mark.y, paint)
                } else {
                    canvas.withTranslation(x + mark.x, y + mark.y) {
                        scale(mark.scaleX, mark.scaleY)
                        drawText(mark.text, 0f, 0f, paint)
                    }
                }
            }
            is Mark.Shape -> {
                paint.style = if (mark.width > 0) Paint.Style.STROKE else Paint.Style.FILL
                paint.strokeWidth = mark.width
                mark.outline.trace(path, x, y)
                canvas.drawPath(path, paint)
            }
        }
        for (part in box.parts) draw(canvas, part.box, x + part.x, y + part.y, paint, path)
    }

    private fun Outline.trace(path: Path, dx: Float, dy: Float) {
        path.rewind()
        var i = 0
        fun x(at: Int) = points[i + at] + dx
        fun y(at: Int) = points[i + at] + dy
        for (step in steps) when (step) {
            'M' -> path.moveTo(x(0), y(1)).also { i += 2 }
            'L' -> path.lineTo(x(0), y(1)).also { i += 2 }
            'C' -> path.cubicTo(x(0), y(1), x(2), y(3), x(4), y(5)).also { i += 6 }
            else -> path.close()
        }
    }

    /** The formula at reading size on the page's color, as the viewer shows it. */
    fun atReadingSize(colors: Typography.Colors): Picture {
        val margin = textSize
        val picture = Picture()
        val width = ceil(natural + 2 * margin).toInt()
        val height = ceil(box.height + 2 * margin).toInt()
        val canvas = picture.beginRecording(width, height)
        // A rectangle, not drawColor, which would fill whatever canvas plays the drawing back.
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), Paint().apply { color = colors.page })
        draw(canvas, margin, margin + box.ascent, colors.text, scale = 1f)
        picture.endRecording()
        return picture
    }
}

/**
 * A formula in a line of text. The text holds the formula written on one line, [text], so it is
 * searched, selected and copied as characters; in the laid-out text its first character stands
 * for the drawing and the rest are joiners of no width, which no line breaks at.
 */
internal class FormulaSpan(private val formula: InlineFormula, val text: String, private val maxWidth: Int) : ReplacementSpan() {
    val spoken get() = formula.spoken

    private class Set(val size: Float, val typeface: Typeface?, val shift: Int, val drawing: FormulaDrawing)

    @Volatile
    private var set: Set? = null

    /** The formula as [paint] sets the text around it, laid out once for each size and face. */
    private fun drawing(paint: Paint): FormulaDrawing {
        set?.let { if (it.size == paint.textSize && it.typeface == paint.typeface) return it.drawing }
        val drawing = FormulaDrawing(formula.content, paint.textSize, paint.typeface, display = false, maxWidth.toFloat())
        set = Set(paint.textSize, paint.typeface, (paint as? TextPaint)?.baselineShift ?: 0, drawing)
        return drawing
    }

    /** The formula as last measured; null before the text around it is. */
    val drawing: FormulaDrawing? get() = set?.drawing

    /** How far below its line's baseline the formula sits, as in a raised or lowered text around it. */
    val shift: Int get() = set?.shift ?: 0

    override fun getSize(paint: Paint, text: CharSequence?, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int = ceil(drawing(paint).width).toInt()

    override fun draw(canvas: Canvas, text: CharSequence?, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: Paint) {
        val linked = paint is TextPaint && (text as? Spanned)?.getSpans(start, start + 1, LinkSpan::class.java)?.isNotEmpty() == true
        drawing(paint).draw(canvas, x, (y + shift).toFloat(), if (linked) paint.linkColor else paint.color)
    }

    /** Where the formula is drawn when its line's baseline is at [baseline] and it starts at [x]. */
    fun place(x: Float, baseline: Int, bounds: RectF) {
        val drawing = drawing ?: return bounds.setEmpty()
        bounds.set(x, baseline + shift - drawing.ascent, x + drawing.width, baseline + shift + drawing.descent)
    }
}

/** The joiners after a formula's first character, which take no room and no letter spacing. */
private class JoinedSpan : MetricAffectingSpan() {
    override fun updateMeasureState(paint: TextPaint) = apply(paint)
    override fun updateDrawState(paint: TextPaint) = apply(paint)

    private fun apply(paint: TextPaint) {
        paint.textSize = 0.01f
        paint.letterSpacing = 0f
    }
}

/** Never breaks a line, takes no room and draws nothing. */
internal const val WORD_JOINER = '\u2060'
internal const val NO_BREAK_SPACE = '\u00A0'

/** [text] with what stands for a drawing in place of each formula's characters, as [FormulaSpan] needs it; its length stays. */
internal fun withFormulas(text: String, formulas: List<Span>): String {
    if (formulas.isEmpty()) return text
    val out = StringBuilder(text)
    for (formula in formulas) {
        out.setCharAt(formula.start, StyledText.OBJECT_REPLACEMENT)
        for (i in formula.start + 1 until formula.end) out.setCharAt(i, WORD_JOINER)
        // A line ends after an operator, never before it.
        if ((formula.style as? InlineFormula)?.content is MathOperator && formula.start > 1 && out[formula.start - 1] == ' ' && formulas.any { it.end == formula.start - 1 }) {
            out.setCharAt(formula.start - 1, NO_BREAK_SPACE)
        }
    }
    return out.toString()
}

internal fun Spannable.setFormula(formula: InlineFormula, start: Int, end: Int, text: String, maxWidth: Int) {
    setSpan(FormulaSpan(formula, text, maxWidth), start, start + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    if (end > start + 1) setSpan(JoinedSpan(), start + 1, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
}

/** A formula on its own line, which [words] says. */
internal class FormulaBlock(
    private val drawing: FormulaDrawing,
    private val words: String,
    private val left: Float,
    private val top: Int,
    override val height: Int,
    private val color: Int,
) : BlockLayout() {
    private val bottom = top + heightOf(drawing)
    override val lineCount = 1
    override fun lineTop(line: Int) = top
    override fun lineBottom(line: Int) = bottom
    override fun lineStart(line: Int) = 0
    override fun lineOf(offset: Int) = 0

    override fun draw(canvas: Canvas, top: Float) = drawing.draw(canvas, left, top + this.top + drawing.ascent, color)

    private fun open(): Tap? {
        if (!drawing.shrunk) return null
        return Tap.Formula(drawing, words, RectF(left, top.toFloat(), left + drawing.width, bottom.toFloat()))
    }

    override fun tap(x: Float, y: Int, slop: Int): Tap? {
        val inside = x >= left - slop && x <= left + drawing.width + slop && y >= top - slop && y <= bottom + slop
        return if (inside) open() else null
    }

    override val readables by lazy {
        listOf(Readable.Picture(Rect(left.roundToInt(), top, (left + drawing.width).roundToInt(), bottom), words, open()))
    }

    companion object {
        fun heightOf(drawing: FormulaDrawing) = max(1, ceil(drawing.ascent + drawing.descent).toInt())
    }
}
