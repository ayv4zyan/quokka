package app.quokka.engine.convert

import app.quokka.engine.model.Code
import app.quokka.engine.model.Emphasis
import app.quokka.engine.model.ExternalTarget
import app.quokka.engine.model.InlineFormula
import app.quokka.engine.model.InlineImage
import app.quokka.engine.model.Language
import app.quokka.engine.model.Link
import app.quokka.engine.model.Reading
import app.quokka.engine.model.RelativeSize
import app.quokka.engine.model.SmallCaps
import app.quokka.engine.model.Span
import app.quokka.engine.model.SpanStyle
import app.quokka.engine.model.Strikethrough
import app.quokka.engine.model.Strong
import app.quokka.engine.model.StyledText
import app.quokka.engine.model.Subscript
import app.quokka.engine.model.Superscript
import app.quokka.engine.model.Underline

/** Inline style of a run of characters while a block is being built. */
internal data class RunStyle(
    val italic: Boolean = false,
    val bold: Boolean = false,
    val smallCaps: Boolean = false,
    val underline: Boolean = false,
    val strikethrough: Boolean = false,
    val vertical: VerticalAlign = VerticalAlign.BASELINE,
    val code: Boolean = false,
    /** Link URL; internal links use the [LinkMarker] schemes until the whole book is converted. */
    val link: String? = null,
    val lang: String? = null,
) {
    /** Style for a collapsed space between two runs: only what both neighbours share. */
    fun between(next: RunStyle): RunStyle = if (this == next) this else RunStyle(
        italic = italic && next.italic,
        bold = bold && next.bold,
        smallCaps = smallCaps && next.smallCaps,
        underline = underline && next.underline,
        strikethrough = strikethrough && next.strikethrough,
        vertical = vertical.takeIf { it == next.vertical } ?: VerticalAlign.BASELINE,
        code = code && next.code,
        link = link.takeIf { it == next.link },
        lang = lang,
    )
}

/** Internal links are written with these schemes and rewritten once every chapter is known. */
internal object LinkMarker {
    const val LINK = "quokka-link:"
    const val NOTE = "quokka-note:"
}

internal data class PendingImage(val offset: Int, val source: String, val alt: String, val width: Int?, val height: Int?, val size: RelativeSize?)

/** A reading over the characters from [start] up to [end]. */
internal data class PendingReading(val start: Int, val end: Int, val text: String)

/** An inline formula, or a part of one, on [length] characters of the text. */
internal data class PendingFormula(val offset: Int, val length: Int, val formula: InlineFormula)

/**
 * Builds the text of one block, collapsing whitespace the way HTML does, and tracks a style per
 * character run so that styles can be switched off as well as on (roman text inside italics).
 */
internal class TextBuilder {
    private class Run(val start: Int, var end: Int, val style: RunStyle)

    private val text = StringBuilder()
    private val runs = mutableListOf<Run>()
    private val images = mutableListOf<PendingImage>()
    private val readings = mutableListOf<PendingReading>()
    private val formulas = mutableListOf<PendingFormula>()
    private var pendingSpace = false

    /** Whether the pending space came from a line break in the source. */
    private var pendingLineBreak = false

    val isEmpty get() = text.isEmpty()

    /** How many characters the block has so far, without a space still pending. */
    val length get() = text.length

    /** True when the block has visible characters other than spaces and inline images. */
    fun hasText(): Boolean = text.any { !isInvisible(it) }

    /** True once the block has a letter or digit; punctuation such as an opening quote doesn't count. */
    fun hasWords(): Boolean = text.any { it.isLetterOrDigit() }

    fun pendingImages(): List<PendingImage> = images.toList()

    fun append(value: String, style: RunStyle, preserveWhitespace: Boolean) {
        if (preserveWhitespace) {
            flushSpace(style)
            add(value.replace("\r\n", "\n").replace('\r', '\n'), style)
            return
        }
        var start = 0
        var i = 0
        while (i < value.length) {
            val c = value[i]
            if (isCollapsible(c)) {
                if (i > start) addWord(value, start, i, style)
                if (text.isNotEmpty() && text.last() != '\n') {
                    if (!pendingSpace) pendingLineBreak = false
                    pendingSpace = true
                    if (c == '\n' || c == '\r') pendingLineBreak = true
                }
                start = i + 1
            }
            i++
        }
        if (start < value.length) addWord(value, start, value.length, style)
    }

    fun lineBreak(style: RunStyle) {
        pendingSpace = false
        add("\n", style)
    }

    fun image(source: String, alt: String, width: Int?, height: Int?, size: RelativeSize?, style: RunStyle) {
        flushSpace(style)
        images += PendingImage(text.length, source, alt, width, height, size)
        add(StyledText.OBJECT_REPLACEMENT.toString(), style)
    }

    /** Adds a formula as its [text], whose spans are all [InlineFormula]s. */
    fun formula(text: StyledText, style: RunStyle) {
        flushSpace(style)
        for (span in text.spans) formulas += PendingFormula(this.text.length + span.start, span.end - span.start, span.style as InlineFormula)
        add(text.text, style)
    }

    /**
     * Sets [reading] beside the characters from [start] up to [end]. Where they already have
     * readings, as when a phrase read character by character also has a gloss, the readings join
     * into one over all of them. Returns false when there are no characters to set it beside.
     */
    fun read(start: Int, end: Int, reading: String): Boolean {
        var from = start
        var to = minOf(end, text.length)
        while (from < to && isInvisibleSpace(text[from])) from++
        while (to > from && isInvisibleSpace(text[to - 1])) to--
        if (from >= to) return false
        val covered = readings.filter { it.start < to && it.end > from }
        readings -= covered.toSet()
        val joined = covered.joinToString("") { it.text }
        readings += PendingReading(
            minOf(from, covered.minOfOrNull { it.start } ?: from),
            maxOf(to, covered.maxOfOrNull { it.end } ?: to),
            if (joined.isEmpty()) reading else "$joined $reading",
        )
        return true
    }

    private fun isInvisibleSpace(c: Char) = c != StyledText.OBJECT_REPLACEMENT && isInvisible(c)

    /**
     * Cuts a heading's text into its words and the illustration it holds. A paragraph of the
     * heading (text between blank lines) that holds a picture is the illustration, cut further into
     * each picture and the caption around it; those pieces are marked true. Null when the heading
     * holds no illustration or has no words besides it, so it stays whole.
     */
    fun splitIllustration(): List<Pair<TextBuilder, Boolean>>? {
        val paragraphs = mutableListOf<Pair<Int, Int>>()
        var start = 0
        var i = 0
        while (i < text.length) {
            if (text[i] == '\n' && text.getOrNull(i + 1) == '\n') {
                paragraphs += start to i
                while (i < text.length && text[i] == '\n') i++
                start = i
            } else {
                i++
            }
        }
        paragraphs += start to text.length

        val pieces = mutableListOf<Pair<TextBuilder, Boolean>>()
        var words: Pair<Int, Int>? = null
        for ((from, to) in paragraphs) {
            val pictures = images.filter { it.offset in from until to }
            if (pictures.isEmpty()) {
                words = (words?.first ?: from) to to
                continue
            }
            words?.let { pieces += slice(it.first, it.second) to false }
            words = null
            var cut = from
            for (picture in pictures) {
                pieces += slice(cut, picture.offset) to true
                pieces += slice(picture.offset, picture.offset + 1) to true
                cut = picture.offset + 1
            }
            pieces += slice(cut, to) to true
        }
        words?.let { pieces += slice(it.first, it.second) to false }
        val kept = pieces.filter { (piece, _) -> piece.hasText() || piece.images.isNotEmpty() }
        if (kept.none { it.second } || kept.none { !it.second }) return null
        return kept
    }

    private fun slice(from: Int, to: Int): TextBuilder {
        val piece = TextBuilder()
        piece.text.append(text, from, to)
        for (run in runs) {
            val s = maxOf(run.start, from)
            val e = minOf(run.end, to)
            if (s < e) piece.runs += Run(s - from, e - from, run.style)
        }
        for (image in images) if (image.offset in from until to) piece.images += image.copy(offset = image.offset - from)
        for (reading in readings) {
            val s = maxOf(reading.start, from)
            val e = minOf(reading.end, to)
            if (s < e) piece.readings += reading.copy(start = s - from, end = e - from)
        }
        for (formula in formulas) if (formula.offset in from until to) piece.formulas += formula.copy(offset = formula.offset - from)
        return piece
    }

    private fun addWord(value: String, start: Int, end: Int, style: RunStyle) {
        flushSpace(style, value.codePointAt(start))
        add(value, start, end, style)
    }

    /**
     * Turns the pending whitespace into one space. As in CSS Text, a line break between two
     * full-width characters (Chinese, Japanese) disappears instead: those scripts don't use
     * spaces, and hard-wrapped source text would otherwise get spaces mid-sentence.
     */
    private fun flushSpace(next: RunStyle, nextCodePoint: Int? = null) {
        if (!pendingSpace) return
        pendingSpace = false
        val previous = runs.lastOrNull()?.style ?: return
        if (text.isEmpty() || text.last() == '\n') return
        if (pendingLineBreak && nextCodePoint != null && isFullWidth(text.codePointBefore(text.length)) && isFullWidth(nextCodePoint)) return
        add(" ", 0, 1, previous.between(next))
    }

    private fun add(value: String, style: RunStyle) = add(value, 0, value.length, style)

    private fun add(value: String, from: Int, to: Int, style: RunStyle) {
        if (from >= to) return
        val start = text.length
        text.append(value, from, to)
        val last = runs.lastOrNull()
        if (last != null && last.style == style && last.end == start) {
            last.end = text.length
        } else {
            runs += Run(start, text.length, style)
        }
    }

    /**
     * Finishes the block. [base] is style the block itself implies (headings are bold), which is
     * not repeated as spans. [blockLang] is the block's language; only runs in other languages get
     * a [Language] span.
     */
    fun build(base: RunStyle = RunStyle(), blockLang: String? = null): StyledText {
        var from = 0
        var to = text.length
        while (from < to && text[from].let { it == '\n' || it == ' ' }) from++
        while (to > from && text[to - 1].let { it == '\n' || it == ' ' }) to--
        val content = text.substring(from, to)
        val spans = mutableListOf<Span>()

        fun collect(style: (RunStyle) -> SpanStyle?) {
            var openStart = -1
            var openStyle: SpanStyle? = null
            for (run in runs) {
                val s = (run.start - from).coerceIn(0, content.length)
                val e = (run.end - from).coerceIn(0, content.length)
                if (s == e) continue
                val current = style(run.style)
                if (current != openStyle) {
                    if (openStyle != null && openStart < s) spans += Span(openStart, s, openStyle)
                    openStart = s
                    openStyle = current
                }
            }
            if (openStyle != null && openStart < content.length) spans += Span(openStart, content.length, openStyle)
        }

        collect { if (it.italic && !base.italic) Emphasis else null }
        collect { if (it.bold && !base.bold) Strong else null }
        collect { if (it.smallCaps && !base.smallCaps) SmallCaps else null }
        collect { if (it.underline && it.link == null) Underline else null }
        collect { if (it.strikethrough) Strikethrough else null }
        collect {
            when (it.vertical) {
                VerticalAlign.SUPER -> Superscript
                VerticalAlign.SUB -> Subscript
                VerticalAlign.BASELINE -> null
            }
        }
        collect { if (it.code) Code else null }
        collect { run -> run.link?.let { Link(ExternalTarget(it)) } }
        collect { run -> run.lang?.takeIf { !sameLanguage(it, blockLang) }?.let { Language(it) } }
        for (image in images) {
            val offset = image.offset - from
            if (offset in content.indices) spans += Span(offset, offset + 1, InlineImage(image.source, image.alt, image.size))
        }
        for (reading in readings) {
            val s = (reading.start - from).coerceIn(0, content.length)
            val e = (reading.end - from).coerceIn(0, content.length)
            if (s < e) spans += Span(s, e, Reading(reading.text))
        }
        for (formula in formulas) {
            val offset = formula.offset - from
            if (offset >= 0 && offset + formula.length <= content.length) spans += Span(offset, offset + formula.length, formula.formula)
        }
        spans.sortWith(compareBy({ it.start }, { -it.end }))
        return StyledText(content, spans)
    }

    companion object {
        /** East Asian wide or full-width characters, except Hangul, which is written with spaces. */
        fun isFullWidth(codePoint: Int): Boolean {
            val script = Character.UnicodeScript.of(codePoint)
            if (script == Character.UnicodeScript.HANGUL) return false
            if (script == Character.UnicodeScript.HAN || script == Character.UnicodeScript.HIRAGANA || script == Character.UnicodeScript.KATAKANA ||
                script == Character.UnicodeScript.BOPOMOFO
            ) {
                return true
            }
            return codePoint in 0x3000..0x303F || codePoint in 0xFF00..0xFF60 || codePoint in 0xFFE0..0xFFE6
        }

        fun isCollapsible(c: Char) = c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\u000C'

        /** Characters that don't make a block worth showing on their own. */
        fun isInvisible(c: Char) = c.isWhitespace() || c == '\u00A0' || c == '\u200B' || c == '\uFEFF' || c == StyledText.OBJECT_REPLACEMENT

        fun sameLanguage(a: String?, b: String?): Boolean {
            if (a == null || b == null) return a == b
            return a.equals(b, ignoreCase = true) || a.substringBefore('-').equals(b.substringBefore('-'), ignoreCase = true) && (a.length == 2 || b.length == 2)
        }
    }
}
