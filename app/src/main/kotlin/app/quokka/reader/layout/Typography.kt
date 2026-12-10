package app.quokka.reader.layout

import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.text.TextPaint
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Quokka's reading style at one text size: our decision, never the book's.
 *
 * Paints are configured once and never changed afterwards, so the layout thread and the main
 * thread can both use them.
 */
class Typography(
    /** Body text size in pixels. */
    val textSize: Float,
    val density: Float,
    val locale: Locale?,
    val colors: Colors,
) {
    /** The page and everything on it; the chrome around the text takes the page color from here too. */
    class Colors(
        val page: Int,
        val text: Int,
        val muted: Int,
        val rule: Int,
        val accent: Int,
        /** Behind selected text: the accent, faint enough to read through. */
        val selection: Int,
        /** Behind highlighted text: soft and opaque, drawn under the glyphs. */
        val highlight: Int,
    )

    /** Height of one line of body text. */
    val lineHeight = (textSize * 1.5f).roundToInt()

    /** Space between paragraphs, instead of a first-line indent. */
    val paragraphGap = (lineHeight * 0.6f).roundToInt()

    /** Space around pictures, tables and ornaments. */
    val figureGap = lineHeight

    /** Space where one chapter ends and the next begins: generous, never a page break. */
    val chapterGap = (textSize * 7).roundToInt()

    /** Margin at each side of the text. */
    val margin = (24 * density).roundToInt()

    /** The longest comfortable line; wider screens center the text column. */
    val maxMeasure = (textSize * 32).roundToInt()

    val quoteIndent = (textSize * 1.25f).roundToInt()
    val listIndent = (textSize * 1.6f).roundToInt()
    val ruleWidth = maxOf(1f, density)

    val body = paint(textSize, Typeface.SERIF, colors.text)
    val mono = paint(textSize * 0.85f, Typeface.MONOSPACE, colors.text)
    val table = paint(textSize * 0.9f, Typeface.SERIF, colors.text)
    val tableHeader = paint(textSize * 0.9f, Typeface.create(Typeface.SERIF, Typeface.BOLD), colors.text)
    val figure = paint(textSize, Typeface.create(Typeface.SERIF, Typeface.ITALIC), colors.muted)
    val marker = paint(textSize, Typeface.SERIF, colors.muted).apply { textAlign = Paint.Align.RIGHT }
    private val headings = Array(4) { level -> paint(textSize * HEADING_SCALE[level], Typeface.SERIF, colors.text) }

    val rulePaint = Paint().apply { color = colors.rule }
    val ornamentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = colors.muted }
    val picturePaint = Paint(Paint.FILTER_BITMAP_FLAG)

    /** Paint for headings of [level] 1 to 6; levels 4 to 6 look alike. */
    fun heading(level: Int): TextPaint = headings[(level - 1).coerceIn(0, headings.size - 1)]

    fun headingLineHeight(level: Int) = (heading(level).textSize * 1.3f).roundToInt()

    /** Space above a heading that doesn't start a chapter. */
    fun headingGap(level: Int) = (textSize * if (level <= 2) 2.5f else 1.8f).roundToInt()

    /** Space between a heading and the text it introduces. */
    val headingBelowGap = (lineHeight * 0.4f).roundToInt()

    private fun paint(size: Float, typeface: Typeface, color: Int) = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        textSize = size
        this.typeface = typeface
        this.color = color
        linkColor = colors.accent
        if (this@Typography.locale != null) textLocale = this@Typography.locale
    }

    companion object {
        private val HEADING_SCALE = floatArrayOf(1.5f, 1.3f, 1.15f, 1f)

        /** Reading colors for a light page. Links and the selection take the system's own accent color. */
        fun lightColors(accent: Int) = Colors(
            page = Color.WHITE,
            text = Color.rgb(0x1F, 0x1D, 0x1A),
            muted = Color.rgb(0x8C, 0x87, 0x80),
            rule = Color.rgb(0xDD, 0xD8, 0xD0),
            accent = accent,
            selection = accent and 0x00FFFFFF or (0x55 shl 24),
            highlight = Color.rgb(0xFA, 0xE8, 0xA6),
        )
    }
}
