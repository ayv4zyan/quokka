package app.quokka

import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.text.LineBreaker
import android.text.Layout
import android.text.SpannableString
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import android.text.style.LocaleSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.text.style.UnderlineSpan
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.quokka.reader.layout.JustifiedLines
import app.quokka.reader.layout.LinkSpan
import app.quokka.reader.layout.Stretch
import app.quokka.reader.layout.Tap
import app.quokka.reader.layout.Typography
import app.quokka.reader.layout.drawnHorizontal
import app.quokka.reader.layout.drawnLineLeft
import app.quokka.reader.layout.drawnLineRight
import app.quokka.reader.layout.drawnOffsetForHorizontal
import app.quokka.reader.layout.drawnSelectionPath
import app.quokka.reader.layout.justify
import app.quokka.style.Face
import app.quokka.style.Fonts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale
import kotlin.math.abs

/**
 * Justified text as Quokka sets it: Android breaks the lines, and each line is set on its own,
 * meeting the column's edge with its slack shared between word spaces and letters.
 */
@RunWith(AndroidJUnit4::class)
class JustifiedTest {
    private val resources = InstrumentationRegistry.getInstrumentation().targetContext.resources

    private fun paint(face: Face = Face.LITERATA) = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        val fonts = Fonts(resources).of(face)
        typeface = fonts.family
        textSize = PHONE_TEXT_SIZE * fonts.sizeScale
        textLocale = Locale.UK
    }

    /** [text] broken by Android as justified text at a phone's column, about forty characters wide. */
    private fun layout(text: CharSequence, paint: TextPaint, width: Int = (paint.measureText(MEASURE)).toInt()): StaticLayout =
        StaticLayout.Builder.obtain(text, 0, text.length, paint, width)
            .setTextDirection(TextDirectionHeuristics.FIRSTSTRONG_LTR)
            .setBreakStrategy(LineBreaker.BREAK_STRATEGY_HIGH_QUALITY)
            .setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_FULL_FAST)
            .setJustificationMode(LineBreaker.JUSTIFICATION_MODE_INTER_WORD)
            .setIncludePad(false)
            .build()

    private fun lastOfParagraph(layout: Layout, line: Int) = line == layout.lineCount - 1

    @Test
    fun everyLineButTheLastMeetsTheColumnsEdgeAndNoneRunsPastIt() {
        for (face in Face.entries) {
            val paint = paint(face)
            val layout = layout(PROSE, paint)
            val lines = justify(layout, paint)
            var flush = 0
            for (line in 0 until layout.lineCount) {
                val right = layout.drawnLineRight(line, lines)
                assertTrue("$face line $line ends at $right, past the column's ${layout.width}", right <= layout.width + 0.5f)
                assertEquals("$face line $line starts at the column's edge", 0f, layout.drawnLineLeft(line, lines), 0.5f)
                // Measured advance at the visible end must agree with the cached line right edge.
                var visibleEnd = layout.getLineEnd(line)
                val start = layout.getLineStart(line)
                while (visibleEnd > start && layout.text[visibleEnd - 1] == ' ') visibleEnd--
                assertEquals("$face line $line measured end agrees with right", right, layout.drawnHorizontal(visibleEnd, lines, line), 0.5f)
                if (!lastOfParagraph(layout, line) && abs(right - layout.width) <= 0.5f) flush++
            }
            // A line too loose to fill without holes stays a little short; that is rare.
            assertTrue("$face: only $flush of ${layout.lineCount - 1} lines are flush", flush >= (layout.lineCount - 1) * 0.9)
        }
    }

    @Test
    fun scriptsWrittenWithoutSpacesTakeNoHyphens() {
        val paint = paint().apply { textLocale = Locale.JAPAN }
        for (text in listOf("智に働けば角が立つ。情に棹させば流される。意地を通せば窮屈だ。とかくに人の世は住みにくい。".repeat(3), "ภาษาไทยเขียนติดกันโดยไม่เว้นวรรคระหว่างคำในประโยค".repeat(4))) {
            val layout = layout(text, paint)
            val lines = justify(layout, paint)
            assertTrue("Only one line", layout.lineCount > 2)
            for (line in 0 until layout.lineCount) {
                assertEquals(text.substring(layout.getLineStart(line), layout.getLineEnd(line)), lines[line].text.toString())
            }
        }
    }

    @Test
    fun theLastLineKeepsItsNaturalSpacing() {
        val paint = paint()
        val layout = layout(PROSE, paint)
        val lines = justify(layout, paint)
        val last = layout.lineCount - 1
        val natural = Layout.getDesiredWidth(layout.text, layout.getLineStart(last), layout.getLineEnd(last), paint)
        assertEquals(natural, layout.drawnLineRight(last, lines), 0.5f)
        assertEquals(0f, lines[last].letterSpacing)
    }

    @Test
    fun lettersAreSpacedOnlyWithinTheirLimits() {
        val paint = paint()
        val layout = layout(PROSE, paint)
        val lines = justify(layout, paint)
        var spaced = 0
        for (line in 0 until layout.lineCount) {
            val letterSpacing = lines[line].letterSpacing
            assertTrue("line $line letter spacing $letterSpacing", letterSpacing in -Stretch.MAX_TIGHTENING..Stretch.MAX_LETTER_SPACING + 0.0001f)
            if (letterSpacing != 0f) spaced++
        }
        // Most lines take their slack in their word spaces alone.
        assertTrue("$spaced of ${layout.lineCount} lines are letter-spaced", spaced < layout.lineCount / 2)
    }

    @Test
    fun noWordSpaceGrowsIntoAHole() {
        val paint = paint()
        val layout = layout(PROSE, paint)
        val lines = justify(layout, paint)
        val most = Stretch.MAX_SPACE * paint.textSize + 1f
        for (line in 0 until layout.lineCount) {
            val text = layout.text
            for (i in layout.getLineStart(line) until layout.getLineEnd(line) - 1) {
                if (text[i] != ' ' || text[i + 1] == ' ' || i + 1 >= layout.getLineEnd(line)) continue
                val gap = layout.drawnHorizontal(i + 1, lines, line) - layout.drawnHorizontal(i, lines, line)
                assertTrue("line $line space at $i is $gap px", gap <= most)
                // Android's breaker squeezes a space by up to a third, and a hyphen's width can ask a little more.
                assertTrue("line $line space at $i is squeezed to $gap px", gap >= paint.measureText(" ") / 2)
            }
        }
    }

    @Test
    fun aBrokenWordEndsItsLineWithAHyphen() {
        val paint = paint()
        val layout = layout(PROSE, paint)
        val lines = justify(layout, paint)
        val text = layout.text
        var broken = 0
        for (line in 0 until layout.lineCount - 1) {
            val end = layout.getLineEnd(line)
            if (!text[end - 1].isLetter() || !text[end].isLetter()) continue
            broken++
            val set = lines[line].text
            assertTrue("line $line ends \"${set.takeLast(4)}\"", set.last() == '‐' || set.last() == '-')
        }
        assertTrue("the prose breaks a word somewhere", broken > 0)
    }

    @Test
    fun eachLineDrawsExactlyItsOwnText() {
        val paint = paint()
        val layout = layout(PROSE, paint)
        val lines = justify(layout, paint)
        val drawn = StringBuilder()
        for (line in 0 until layout.lineCount) {
            val set = lines[line].text.toString()
            drawn.append(set.removeSuffix("‐").removeSuffix("-").takeIf { set.length == layout.getLineEnd(line) - layout.getLineStart(line) + 1 } ?: set)
        }
        assertEquals(PROSE, drawn.toString())
    }

    @Test
    fun aPositionFoundOnScreenIsThePositionDrawnThere() {
        val paint = paint()
        val layout = layout(PROSE, paint)
        val lines = justify(layout, paint)
        for (line in 0 until layout.lineCount) {
            val start = layout.getLineStart(line)
            var end = layout.getLineEnd(line)
            while (end > start && layout.text[end - 1] == ' ') end--
            var previous = Float.NEGATIVE_INFINITY
            for (offset in start until end) {
                val x = layout.drawnHorizontal(offset, lines, line)
                assertTrue("line $line: carets run left to right at $offset", x >= previous)
                previous = x
                assertEquals("line $line offset $offset", offset, layout.drawnOffsetForHorizontal(line, x + 0.5f, lines))
            }
        }
    }

    @Test
    fun aRightToLeftParagraphMeetsBothEdges() {
        val paint = paint()
        val layout = layout(HEBREW, paint)
        val lines: JustifiedLines = justify(layout, paint)
        assertTrue(layout.lineCount > 2)
        for (line in 0 until layout.lineCount - 1) {
            assertEquals("line $line ends at the right edge", layout.width.toFloat(), layout.drawnLineRight(line, lines), 0.5f)
            assertTrue("line $line starts near the left edge", layout.drawnLineLeft(line, lines) < paint.textSize * 2)
        }
        // The last line keeps to the right, where a right-to-left line starts.
        assertEquals(layout.width.toFloat(), layout.drawnLineRight(layout.lineCount - 1, lines), 0.5f)
    }

    @Test
    fun aStyledLineKeepsItsStylesAcrossItsWidenedSpaces() {
        val paint = paint()
        val text = SpannableString(PROSE)
        text.setSpan(UnderlineSpan(), 0, 200, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        val layout = layout(text, paint)
        val lines = justify(layout, paint)
        val set = lines[0].text as Spanned
        val underlines = set.getSpans(0, set.length, UnderlineSpan::class.java)
        assertEquals(1, underlines.size)
        assertEquals(0, set.getSpanStart(underlines[0]))
    }

    @Test
    fun aSelectedLinkStaysReadableInJustifiedDarkProse() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val night = Configuration(context.resources.configuration).apply { uiMode = Configuration.UI_MODE_NIGHT_YES }
        val colors = Typography.Colors.of(context.createConfigurationContext(night))
        val paint = paint().apply {
            color = colors.text
            linkColor = colors.accent
        }
        val word = "Chapter"
        val text = SpannableString("$word explores in detail what we mean by processing and analytics. $PROSE")
        text.setSpan(LinkSpan(Tap.Web("https://example.org/"), 0), 0, word.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        val layout = layout(text, paint)
        val lines = justify(layout, paint)
        assertTrue("The linked line needs adjusted spacing", lines[0].wordSpacing != 0f || lines[0].letterSpacing != 0f)

        val selection = Path()
        layout.drawnSelectionPath(0, word.length, lines, selection)
        val bounds = RectF()
        selection.computeBounds(bounds, true)
        val bitmap = Bitmap.createBitmap(layout.width, layout.height, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(colors.page)
            val canvas = Canvas(bitmap)
            canvas.drawPath(selection, Paint().apply { color = colors.selection })
            lines.draw(canvas, layout)

            val linkIsVisible = (bounds.top.toInt() until bounds.bottom.toInt()).any { y ->
                (bounds.left.toInt() until bounds.right.toInt()).any { x -> bitmap.getPixel(x, y) == colors.accent }
            }
            assertTrue("The selected word should draw in the reader's link color", linkIsVisible)
        } finally {
            bitmap.recycle()
        }
    }

    @Test
    fun aStyledParagraphWithMixedSizesMeetsTheColumnsEdge() {
        val paint = paint()
        val text = SpannableString(PROSE)
        text.setSpan(StyleSpan(Typeface.ITALIC), 20, 90, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        text.setSpan(RelativeSizeSpan(0.75f), 110, 170, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        text.setSpan(UnderlineSpan(), 180, 260, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        val layout = layout(text, paint)
        val lines = justify(layout, paint)
        var flush = 0
        for (line in 0 until layout.lineCount) {
            val right = layout.drawnLineRight(line, lines)
            assertTrue("styled line $line ends at $right, past ${layout.width}", right <= layout.width + 0.5f)
            assertEquals("styled line $line starts at 0", 0f, layout.drawnLineLeft(line, lines), 0.5f)
            if (!lastOfParagraph(layout, line) && abs(right - layout.width) <= 0.5f) flush++
        }
        assertTrue("only $flush of ${layout.lineCount - 1} styled lines are flush", flush >= (layout.lineCount - 1) * 0.9)
    }

    @Test
    fun aFullParagraphLocaleSpanMeetsTheColumnsEdge() {
        val paint = paint()
        val text = SpannableString(PROSE)
        text.setSpan(LocaleSpan(Locale.US), 0, text.length, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
        val layout = layout(text, paint)
        val lines = justify(layout, paint)
        for (line in 0 until layout.lineCount - 1) {
            val right = layout.drawnLineRight(line, lines)
            assertTrue("locale line $line ends at $right, past ${layout.width}", right <= layout.width + 0.5f)
        }
    }

    @Test
    fun aMixedDirectionParagraphDrawsAndSelectsCleanly() {
        val paint = paint()
        val mixed = "בראשית ברא אלהים את השמים (Genesis 1:1) ואת הארץ. והארץ היתה תהו ובהו וחשך על פני תהום."
        val layout = layout(mixed, paint)
        val lines = justify(layout, paint)
        val bitmap = Bitmap.createBitmap(layout.width + 16, layout.height + 16, Bitmap.Config.ARGB_8888)
        try {
            lines.draw(Canvas(bitmap), layout)
            val path = Path()
            layout.drawnSelectionPath(0, mixed.length, lines, path)
            assertTrue("selection path covers mixed text", !path.isEmpty)
        } finally {
            bitmap.recycle()
        }
    }

    @Test
    fun aLineWithATabDrawsAndMeasuresWithoutBreaking() {
        val paint = paint()
        val tabbed = "First\tsecond word in a paragraph that wraps across more than one line of ordinary prose."
        val layout = layout(tabbed, paint)
        val lines = justify(layout, paint)
        val bitmap = Bitmap.createBitmap(layout.width + 16, layout.height + 16, Bitmap.Config.ARGB_8888)
        try {
            lines.draw(Canvas(bitmap), layout)
            assertTrue(layout.drawnLineRight(0, lines) <= layout.width + 0.5f)
        } finally {
            bitmap.recycle()
        }
    }

    private companion object {
        /** A phone's default text size in pixels: 18 sp at 420 dpi. */
        const val PHONE_TEXT_SIZE = 47.25f

        /** Characters a phone's line holds at the default size. */
        const val MEASURE = "It was on a dreary night of November that I beheld."

        const val PROSE = "It is a truth universally acknowledged, that a single man in possession of a good fortune, " +
            "must be in want of a wife. However little known the feelings or views of such a man may be on his first " +
            "entering a neighbourhood, this truth is so well fixed in the minds of the surrounding families, that he is " +
            "considered as the rightful property of some one or other of their daughters. In a few days Mr. Bingley " +
            "returned Mr. Bennet's visit, and sat about ten minutes with him in his library. He had entertained hopes of " +
            "being admitted to a sight of the young ladies, of whose beauty he had heard much; but he saw only the father. " +
            "An invitation to dinner was soon afterwards despatched; and already had Mrs. Bennet planned the courses that " +
            "were to do credit to her housekeeping, when an answer arrived which deferred it all."

        const val HEBREW = "בראשית ברא אלהים את השמים ואת הארץ. והארץ היתה תהו ובהו וחשך על פני תהום ורוח אלהים מרחפת " +
            "על פני המים. ויאמר אלהים יהי אור ויהי אור. וירא אלהים את האור כי טוב ויבדל אלהים בין האור ובין החשך."
    }
}
