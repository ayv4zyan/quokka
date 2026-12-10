package app.quokka.reader.layout

import android.content.Context
import android.graphics.Paint
import android.graphics.Typeface
import android.text.TextPaint
import app.quokka.R
import app.quokka.style.FaceFonts
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Quokka's reading style at one text size: our decision, never the book's.
 *
 * Paints are configured once and never changed afterwards, so the layout thread and the main
 * thread can both use them.
 */
class Typography(
    /** The size the reader chose, in pixels; [textSize] is what the face draws at. */
    chosenSize: Float,
    val density: Float,
    val locale: Locale?,
    val colors: Colors,
    val fonts: FaceFonts,
) {
    /**
     * The page and everything on it, in the light or the dark theme. The chrome around the text,
     * the status-bar fade and the window take the page color from here too.
     */
    data class Colors(
        val page: Int,
        val text: Int,
        val muted: Int,
        val rule: Int,
        /** Links, selection handles and the re-entry mark. */
        val accent: Int,
        /** Behind selected text: the accent, faint enough to read through. */
        val selection: Int,
        /** Behind highlighted text: soft and opaque, drawn under the glyphs. */
        val highlight: Int,
        /** Behind each search match on screen, softly enough not to draw the eye from the line being read. */
        val match: Int,
        /** Behind the match search went to: clearly the place, yet lighter than the text. */
        val landedMatch: Int,
        /** The finish card's button, and its label. */
        val button: Int,
        val onButton: Int,
    ) {
        companion object {
            /** The colors of the light or dark page, whichever [context]'s configuration is in. */
            fun of(context: Context): Colors {
                val resources = context.resources
                val accent = context.getColor(R.color.reading_accent)
                fun accentAt(alpha: Int) = accent and 0x00FFFFFF or (resources.getInteger(alpha) shl 24)
                return Colors(
                    page = context.getColor(R.color.reading_page),
                    text = context.getColor(R.color.reading_text),
                    muted = context.getColor(R.color.reading_muted),
                    rule = context.getColor(R.color.reading_rule),
                    accent = accent,
                    selection = accentAt(R.integer.reading_selection_alpha),
                    highlight = context.getColor(R.color.reading_highlight),
                    match = accentAt(R.integer.reading_match_alpha),
                    landedMatch = accentAt(R.integer.reading_landed_match_alpha),
                    button = context.getColor(R.color.reading_button),
                    onButton = context.getColor(R.color.reading_on_button),
                )
            }
        }
    }

    /** Body text size in pixels: the chosen size, adjusted so every face's lowercase stands as tall. */
    val textSize = chosenSize * fonts.sizeScale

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

    private val family = fonts.family
    val body = paint(textSize, family, colors.text)
    val mono = paint(textSize * 0.85f, Typeface.MONOSPACE, colors.text)
    val table = paint(textSize * 0.9f, family, colors.text)
    val tableHeader = paint(textSize * 0.9f, Typeface.create(family, Typeface.BOLD), colors.text)
    val figure = paint(textSize, Typeface.create(family, Typeface.ITALIC), colors.muted)
    val marker = paint(textSize, family, colors.muted).apply { textAlign = Paint.Align.RIGHT }
    private val headings = Array(4) { level -> paint(textSize * HEADING_SCALE[level], family, colors.text) }

    val rulePaint = Paint().apply { color = colors.rule }
    val ornamentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = colors.muted }
    val picturePaint = Paint(Paint.FILTER_BITMAP_FLAG)

    /** How wide an average character of running text is in the body face. */
    private val characterWidth = body.measureText(RUNNING_TEXT) / RUNNING_TEXT.length

    /** How prose is set in a column [width] pixels wide. */
    fun setting(width: Int): LineSetting = LineSetting.of(width / characterWidth)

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

    private companion object {
        val HEADING_SCALE = floatArrayOf(1.5f, 1.3f, 1.15f, 1f)

        /** Ordinary prose, whose average character width stands for any book's. */
        const val RUNNING_TEXT = "It was on a dreary night of November that I beheld the accomplishment of my toils."
    }
}

/** How lines of prose are set: justified and hyphenated when a line holds enough characters, ragged-right otherwise. */
enum class LineSetting {
    JUSTIFIED,
    RAGGED;

    companion object {
        /**
         * Below this many characters a line has too few spaces to stretch: justification opens
         * rivers, and hyphenation chops a word every other line.
         */
        const val MIN_JUSTIFIED_CHARACTERS = 34f

        fun of(charactersPerLine: Float) = if (charactersPerLine >= MIN_JUSTIFIED_CHARACTERS) JUSTIFIED else RAGGED
    }
}
