package app.quokka.reader.layout

import android.graphics.Canvas
import android.graphics.Rect
import android.os.Build
import android.text.Layout
import android.text.Spannable
import android.text.Spanned
import android.text.TextPaint
import android.text.style.MetricAffectingSpan
import kotlin.math.max
import kotlin.math.min

/**
 * Characters with a reading, [text], set small above them, as Japanese furigana. The characters stay
 * ordinary text, so they select, break and look up like any other; where the reading is the wider
 * of the two they are spaced apart by [spacing] em, so it never runs into the next one.
 */
internal class ReadingSpan(val text: String, private val spacing: Float) : MetricAffectingSpan() {
    override fun updateMeasureState(paint: TextPaint) = apply(paint)

    override fun updateDrawState(paint: TextPaint) = apply(paint)

    private fun apply(paint: TextPaint) {
        paint.letterSpacing += spacing
    }

    companion object {
        /** A reading is half as large as its characters, as Japanese books print it. */
        private const val SCALE = 0.5f

        /** How far the characters rise above the baseline: a full-width character's em box. */
        private const val CHARACTER_ASCENT = 0.88f

        /** The room a reading takes above its characters, as a share of its own size, and how much of it is under its baseline. */
        private const val ROOM = 1.1f
        private const val DESCENT = 0.18f

        /** Air between neighboring readings, as a share of their size. */
        private const val AIR = 0.15f

        /** How far above the baseline a line reaches when it carries readings over text of [textSize]. */
        fun ascent(textSize: Float) = textSize * (CHARACTER_ASCENT + SCALE * ROOM)

        /** How far above the text's baseline its readings' baseline is. */
        fun baseline(textSize: Float) = textSize * (CHARACTER_ASCENT + SCALE * DESCENT)

        fun paint(base: TextPaint) = TextPaint().apply {
            set(base)
            textSize = base.textSize * SCALE
        }

        /** Sets [reading] over the characters of [text] from [start] up to [end], whose other styles are already set. */
        fun set(text: Spannable, reading: String, start: Int, end: Int, base: TextPaint, small: TextPaint) {
            val short = small.measureText(reading) + small.textSize * AIR - Layout.getDesiredWidth(text, start, end, base)
            val characters = Character.codePointCount(text, start, end)
            val spacing = max(0f, short) / characters / base.textSize
            text.setSpan(ReadingSpan(reading, spacing), start, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }
}

/** The readings over the lines of one layout, each where its characters are drawn. */
internal class Readings private constructor(private val placed: List<Placed>, private val paint: TextPaint) {
    private class Placed(val text: String, val x: Float, val baseline: Float, val color: Int)

    /** Draws them on [canvas], translated to the layout's top left. */
    fun draw(canvas: Canvas) {
        val clip = clips.get()!!
        if (!canvas.getClipBounds(clip)) return
        for (reading in placed) {
            if (reading.baseline + paint.textSize < clip.top || reading.baseline - 2 * paint.textSize > clip.bottom) continue
            paint.color = reading.color
            canvas.drawText(reading.text, reading.x, reading.baseline, paint)
        }
    }

    companion object {
        private val clips = ThreadLocal.withInitial(::Rect)

        /** The readings in [layout], set in [base] and drawn by [justified] when its lines are; null when it has none. */
        fun of(layout: Layout, justified: JustifiedLines?, base: TextPaint): Readings? {
            val text = layout.text as? Spanned ?: return null
            val spans = text.getSpans(0, text.length, ReadingSpan::class.java)
            if (spans.isEmpty()) return null
            val paint = ReadingSpan.paint(base)
            val rise = ReadingSpan.baseline(base.textSize)
            val placed = ArrayList<Placed>(spans.size)
            for (span in spans) {
                val start = text.getSpanStart(span)
                val end = text.getSpanEnd(span)
                val color = if (text.getSpans(start, end, LinkSpan::class.java).isEmpty()) base.color else base.linkColor
                for (line in layout.getLineForOffset(start)..layout.getLineForOffset(end - 1)) {
                    val from = max(start, layout.getLineStart(line))
                    val to = min(end, layout.getLineEnd(line))
                    // Characters broken over two lines share their reading between them.
                    val part = span.text.part((from - start).toFloat() / (end - start), (to - start).toFloat() / (end - start))
                    if (part.isEmpty()) continue
                    val a = layout.drawnHorizontal(from, justified, line)
                    val b = layout.drawnHorizontal(to, justified, line)
                    val center = (a + b - trailing(text, span, from, to, base)) / 2
                    placed += Placed(part, center - paint.measureText(part) / 2, layout.getLineBaseline(line) - rise, color)
                }
            }
            return Readings(placed, paint)
        }

        /** Before Android 15 all of a character's spacing comes after it, so the drawn characters end that much earlier. */
        private fun trailing(text: Spanned, span: ReadingSpan, from: Int, to: Int, base: TextPaint): Float {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM || from >= to) return 0f
            return TextPaint().apply { letterSpacing = 0f }.also(span::updateMeasureState).letterSpacing * base.textSize
        }
    }
}

/** The characters of this text from the share [from] of its length up to the share [to], never splitting one. */
internal fun String.part(from: Float, to: Float): String {
    if (from <= 0f && to >= 1f) return this
    val count = codePointCount(0, length)
    fun at(share: Float) = offsetByCodePoints(0, Math.round(count * share).coerceIn(0, count))
    return substring(at(from), at(to)).trim()
}
