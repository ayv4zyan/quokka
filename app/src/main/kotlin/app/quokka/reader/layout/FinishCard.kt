package app.quokka.reader.layout

import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.StyleSpan
import android.util.TypedValue
import android.view.View
import androidx.core.graphics.withTranslation
import app.quokka.R
import kotlin.math.roundToInt

/**
 * What ends the reading stream: the finished-book quokka, a warm line naming the book, and a button
 * back to the library. It is drawn as part of the book's last block, so it scrolls with the text,
 * and pulling past it stretches the page like the end of any list.
 *
 * Its drawables belong to [view], and only the main thread draws them. The art is read in the
 * theme the view's resources are in, and the button is drawn in [colors] of the same theme.
 */
class FinishCard(private val view: View, title: String, colors: Typography.Colors) {
    private val resources = view.resources
    private val density = resources.displayMetrics.density

    val art: Drawable = checkNotNull(view.context.getDrawable(R.drawable.quokka_finished_book))
    val artSize = (ART_DP * density).roundToInt()

    /** "You finished *Title*.", the title in italics as titles are. */
    val message: CharSequence = resources.getString(R.string.finished_book, title).let { line ->
        val start = line.indexOf(title)
        SpannableStringBuilder(line).apply {
            if (start >= 0) setSpan(StyleSpan(Typeface.ITALIC), start, start + title.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    val label: String = resources.getString(R.string.back_to_library)
    private val labelColor = colors.onButton
    val labelPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, LABEL_SP, resources.displayMetrics)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        color = labelColor
        textAlign = Paint.Align.CENTER
    }
    val buttonHeight = (BUTTON_HEIGHT_DP * density).roundToInt()
    val buttonWidth = (labelPaint.measureText(label) + 2 * BUTTON_PADDING_DP * density).roundToInt()

    /** A Material tonal button: a pill in the secondary container color, with the platform's ripple on it. */
    val button = RippleDrawable(
        ColorStateList.valueOf(labelColor and 0x00FFFFFF or (RIPPLE_ALPHA shl 24)),
        GradientDrawable().apply {
            cornerRadius = buttonHeight / 2f
            setColor(colors.button)
        },
        null,
    ).apply {
        setBounds(0, 0, buttonWidth, buttonHeight)
        callback = view
    }

    /** Space between the card's parts. */
    val gap = (GAP_DP * density).roundToInt()

    /** Plays the button's ripple from ([x], [y]) inside it, as a tap on it does. */
    fun press(x: Float, y: Float) {
        button.setHotspot(x, y)
        button.state = intArrayOf(android.R.attr.state_pressed, android.R.attr.state_enabled)
        view.post { button.state = intArrayOf(android.R.attr.state_enabled) }
    }

    /** Lays the card out for [typography] in a column [measure] pixels wide starting at [left], below a block that ends at [above]. */
    fun layout(typography: Typography, left: Int, measure: Int, above: Int, bottomPadding: Int): Placed {
        val paint = typography.heading(2)
        val text = StaticLayout.Builder.obtain(message, 0, message.length, paint, measure)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setIncludePad(false)
            .build()
        val artTop = above + typography.chapterGap
        val messageTop = artTop + artSize + gap
        val buttonTop = messageTop + text.height + 2 * gap
        return Placed(
            text = text,
            artLeft = left + (measure - artSize) / 2,
            artTop = artTop,
            textLeft = left,
            messageTop = messageTop,
            buttonLeft = left + (measure - buttonWidth) / 2,
            buttonTop = buttonTop,
            bottom = buttonTop + buttonHeight + bottomPadding,
        )
    }

    /** The card laid out under the book's last block. Positions are pixels from that block's top. */
    inner class Placed(
        private val text: StaticLayout,
        private val artLeft: Int,
        private val artTop: Int,
        private val textLeft: Int,
        private val messageTop: Int,
        private val buttonLeft: Int,
        private val buttonTop: Int,
        /** Where the card, and so the book, ends. */
        val bottom: Int,
    ) {
        /** Once the screen shows the block down to here, the reader has seen the card's message: they reached the end. */
        val seenAt get() = messageTop + text.height

        /** The button back to the library, in pixels from the block's top. */
        val buttonBounds get() = Rect(buttonLeft, buttonTop, buttonLeft + buttonWidth, buttonTop + buttonHeight)

        /** The message, then the button; the quokka is decoration. */
        val readables: List<Readable>
            get() {
                val piece = TextPiece(text, textLeft.toFloat(), messageTop, 0, justified = false)
                return listOf(
                    Readable.Text(piece.bounds(), piece, selectable = false),
                    Readable.Button(buttonBounds, label, Tap.Library(buttonWidth / 2f, buttonHeight / 2f)),
                )
            }

        fun draw(canvas: Canvas, top: Float) {
            art.setBounds(0, 0, artSize, artSize)
            canvas.withTranslation(artLeft.toFloat(), top + artTop) { art.draw(this) }
            canvas.withTranslation(textLeft.toFloat(), top + messageTop) { text.draw(this) }
            canvas.withTranslation(buttonLeft.toFloat(), top + buttonTop) {
                button.draw(this)
                val baseline = (buttonHeight - labelPaint.ascent() - labelPaint.descent()) / 2
                drawText(label, buttonWidth / 2f, baseline, labelPaint)
            }
        }

        /** The button, with [slop] pixels of tolerance around it, or null. */
        fun tap(x: Float, y: Int, slop: Int): Tap? {
            val inX = x - buttonLeft
            val inY = (y - buttonTop).toFloat()
            val inside = inX >= -slop && inX <= buttonWidth + slop && inY >= -slop && inY <= buttonHeight + slop
            return if (inside) Tap.Library(inX.coerceIn(0f, buttonWidth.toFloat()), inY.coerceIn(0f, buttonHeight.toFloat())) else null
        }
    }

    private companion object {
        const val ART_DP = 176
        const val GAP_DP = 12
        const val LABEL_SP = 14f
        const val BUTTON_HEIGHT_DP = 40
        const val BUTTON_PADDING_DP = 24

        /** Material's pressed state layer: the label color at about a tenth. */
        const val RIPPLE_ALPHA = 0x1F
    }
}
