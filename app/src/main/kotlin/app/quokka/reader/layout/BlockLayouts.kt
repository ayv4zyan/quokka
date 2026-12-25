package app.quokka.reader.layout

import android.graphics.Canvas
import android.graphics.Insets
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.RenderNode
import android.graphics.text.LineBreaker
import android.text.Layout
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import androidx.core.graphics.withTranslation
import app.quokka.engine.model.Align
import app.quokka.engine.model.Block
import app.quokka.engine.model.Fallback
import app.quokka.engine.model.Formula
import app.quokka.engine.model.Heading
import app.quokka.engine.model.Image
import app.quokka.engine.model.InlineImage
import app.quokka.engine.model.Nesting
import app.quokka.engine.model.Paragraph
import app.quokka.engine.model.Preformatted
import app.quokka.engine.model.SceneBreak
import app.quokka.engine.model.StyledText
import app.quokka.engine.model.Table
import app.quokka.engine.model.TextDirection
import app.quokka.engine.position.Passage
import app.quokka.reader.selection.isSelectable
import app.quokka.reader.viewport.BlockGeometry
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Part of a block's text as laid out: [layout], drawn at ([x], [y]) in the block, shows the
 * block's plain text from [start] on. When its lines are stretched to the column, [justified]
 * draws and measures them, and [layout] says only where each line is.
 */
class TextPiece(val layout: Layout, val x: Float, val y: Int, val start: Int, val justified: JustifiedLines?) {
    val end get() = start + layout.text.length
}

/** One block of a passage, laid out and ready to draw. Positions are pixels from the block's top. */
abstract class BlockLayout : BlockGeometry {
    abstract fun draw(canvas: Canvas, top: Float)

    /** The text a reader can select, in the order of the block's plain text. Empty for pictures, ornaments and captions. */
    open val pieces: List<TextPiece> get() = emptyList()

    /** What a tap at ([x], [y]) reaches, with [slop] pixels of tolerance for small targets. */
    open fun tap(x: Float, y: Int, slop: Int): Tap? = null

    /** The character at ([x], [y]); a resize keeps it under the reader's fingers. */
    open fun offsetAt(x: Float, y: Int): Int = 0

    /** The card that ends the book, below the book's last block; null for every other block. */
    open val finish: FinishCard.Placed? get() = null

    /** What the block reads to TalkBack, in reading order. */
    open val readables: List<Readable> get() = emptyList()
}

/** Where [piece] is drawn in its block. */
internal fun TextPiece.bounds() = Rect(x.roundToInt(), y, (x + layout.width).roundToInt(), y + layout.height)

/** The book's last block with the [FinishCard] below it. */
private class FinishedBlock(private val last: BlockLayout, override val finish: FinishCard.Placed) : BlockLayout() {
    override val height get() = finish.bottom
    override val pieces get() = last.pieces
    override val lineCount get() = last.lineCount
    override fun lineTop(line: Int) = last.lineTop(line)
    override fun lineBottom(line: Int) = last.lineBottom(line)
    override fun lineStart(line: Int) = last.lineStart(line)
    override fun lineOf(offset: Int) = last.lineOf(offset)

    override fun draw(canvas: Canvas, top: Float) {
        last.draw(canvas, top)
        finish.draw(canvas, top)
    }

    override fun tap(x: Float, y: Int, slop: Int): Tap? = last.tap(x, y, slop) ?: finish.tap(x, y, slop)

    override fun offsetAt(x: Float, y: Int) = last.offsetAt(x, y)

    override val readables by lazy { last.readables + finish.readables }
}

/** A block with nothing to show: an ornament that would only repeat a chapter break, an empty figure. */
private class EmptyBlock(override val height: Int) : BlockLayout() {
    override val lineCount = 0
    override fun lineTop(line: Int) = 0
    override fun lineBottom(line: Int) = 0
    override fun lineStart(line: Int) = 0
    override fun lineOf(offset: Int) = 0
    override fun draw(canvas: Canvas, top: Float) = Unit
}

/** Paragraphs, headings, preformatted text and figure descriptions. */
private class TextBlock(
    private val layout: StaticLayout,
    private val left: Float,
    private val textTop: Int,
    override val height: Int,
    /** Quote rules: x of each, and where each starts (0 continues the quote above). */
    private val ruleX: FloatArray,
    private val ruleTop: IntArray,
    private val marker: String?,
    private val markerX: Float,
    private val markerPaint: Paint,
    private val typography: Typography,
    private val selectable: Boolean,
    private val justified: JustifiedLines?,
    private val heading: Boolean,
    /** Inline pictures decode asynchronously and hide while open fullscreen, so they draw live rather than from a cached display list. */
    private val hasInlinePictures: Boolean,
    private val readings: Readings?,
) : BlockLayout() {
    private val piece = TextPiece(layout, left, textTop, 0, justified)
    override val pieces = if (selectable) listOf(piece) else emptyList()
    override val readables by lazy { listOf(Readable.Text(piece.bounds(), piece, heading, marker, selectable)) }
    override val lineCount get() = layout.lineCount
    override fun lineTop(line: Int) = textTop + layout.getLineTop(line)
    override fun lineBottom(line: Int) = textTop + layout.getLineBottom(line)
    override fun lineStart(line: Int) = layout.getLineStart(line)
    override fun lineOf(offset: Int) = layout.getLineForOffset(offset.coerceIn(0, layout.text.length))

    /** Cached HWUI display list(s) for hardware-accelerated drawing: one node for ordinary blocks, chunked for very tall justified blocks. */
    private var displayList: RenderNode? = null
    private var chunks: Array<RenderNode?>? = null

    override fun draw(canvas: Canvas, top: Float) {
        val bottom = top + textTop + layout.height
        for (i in ruleX.indices) canvas.drawRect(ruleX[i], top + ruleTop[i], ruleX[i] + typography.ruleWidth, bottom, typography.rulePaint)
        if (marker != null) canvas.drawText(marker, markerX, top + textTop + layout.getLineBaseline(0), markerPaint)
        canvas.withTranslation(left, top + textTop) {
            if (!isHardwareAccelerated || hasInlinePictures || layout.lineCount == 0) {
                justified?.draw(this, layout) ?: layout.draw(this)
            } else if (layout.lineCount <= RENDER_CHUNK_LINES) {
                val node = displayList ?: RenderNode("text-block").apply {
                    setClipToBounds(false)
                    setPosition(0, 0, layout.width, layout.height)
                    displayList = this
                }
                if (!node.hasDisplayList()) {
                    val recording = node.beginRecording()
                    try {
                        justified?.drawRange(recording, layout) ?: layout.draw(recording)
                    } finally {
                        node.endRecording()
                    }
                }
                drawRenderNode(node)
            } else if (justified != null) {
                drawChunked(this, justified)
            } else {
                layout.draw(this)
            }
            readings?.draw(this)
        }
    }

    private fun drawChunked(canvas: Canvas, justified: JustifiedLines) {
        val clip = scratchClip.get() ?: Rect().also { scratchClip.set(it) }
        if (!canvas.getClipBounds(clip)) return
        val firstLine = layout.getLineForVertical(clip.top)
        val lastLine = layout.getLineForVertical(clip.bottom)
        val chunkCount = (layout.lineCount + RENDER_CHUNK_LINES - 1) / RENDER_CHUNK_LINES
        val nodes = chunks ?: arrayOfNulls<RenderNode>(chunkCount).also { chunks = it }
        val firstChunk = firstLine / RENDER_CHUNK_LINES
        val lastChunk = lastLine / RENDER_CHUNK_LINES
        for (chunk in firstChunk..lastChunk) {
            val node = nodes[chunk] ?: RenderNode("text-chunk").apply {
                setClipToBounds(false)
                setPosition(0, 0, layout.width, layout.height)
                nodes[chunk] = this
            }
            if (!node.hasDisplayList()) {
                val startLine = chunk * RENDER_CHUNK_LINES
                val endLine = min(layout.lineCount - 1, startLine + RENDER_CHUNK_LINES - 1)
                val recording = node.beginRecording()
                try {
                    justified.drawRange(recording, layout, startLine, endLine)
                } finally {
                    node.endRecording()
                }
            }
            canvas.drawRenderNode(node)
        }
    }

    private companion object {
        const val RENDER_CHUNK_LINES = 24
        val scratchClip = ThreadLocal<Rect>()
    }

    override fun tap(x: Float, y: Int, slop: Int): Tap? =
        linkAt(layout, justified, x - left, y - textTop, slop) ?: pictureAt(layout, justified, x - left, y - textTop, slop)?.offsetBy(left, textTop) ?: formulaAt(layout, justified, x - left, y - textTop, slop)?.offsetBy(left, textTop)

    override fun offsetAt(x: Float, y: Int): Int {
        val line = layout.getLineForVertical((y - textTop).coerceIn(0, layout.height - 1))
        return layout.drawnOffsetForHorizontal(line, x - left, justified)
    }
}

/** A picture on its own, which [alt] describes. Its height is exact before its pixels arrive. */
private class PictureBlock(
    private val picture: Picture,
    private val alt: String,
    left: Float,
    private val pictureTop: Int,
    override val height: Int,
    private val paint: Paint,
) : BlockLayout() {
    private val bounds = RectF(left, 0f, left + picture.width, 0f)
    override val lineCount = 1
    override fun lineTop(line: Int) = pictureTop
    override fun lineBottom(line: Int) = pictureTop + picture.height
    override fun lineStart(line: Int) = 0
    override fun lineOf(offset: Int) = 0

    override fun draw(canvas: Canvas, top: Float) {
        if (picture.open) return
        bounds.top = top + pictureTop
        bounds.bottom = bounds.top + picture.height
        picture.draw(canvas, bounds, paint)
    }

    override fun tap(x: Float, y: Int, slop: Int): Tap? {
        val inside = x >= bounds.left - slop && x <= bounds.right + slop && y >= pictureTop - slop && y <= pictureTop + picture.height + slop
        return if (inside) open() else null
    }

    private fun open() = Tap.Picture(picture, alt, RectF(bounds.left, pictureTop.toFloat(), bounds.right, (pictureTop + picture.height).toFloat()))

    /** A picture nothing describes is decoration to TalkBack. */
    override val readables by lazy {
        if (alt.isBlank()) emptyList() else listOf(Readable.Picture(Rect().also { open().bounds.roundOut(it) }, alt, open()))
    }
}

/** A scene break: a quiet, centered row of three dots. */
private class OrnamentBlock(
    private val centerX: Float,
    private val dotsY: Int,
    override val height: Int,
    private val typography: Typography,
) : BlockLayout() {
    private val radius = typography.textSize * 0.09f
    private val spacing = typography.textSize * 1.1f
    override val lineCount = 0
    override fun lineTop(line: Int) = 0
    override fun lineBottom(line: Int) = 0
    override fun lineStart(line: Int) = 0
    override fun lineOf(offset: Int) = 0

    override fun draw(canvas: Canvas, top: Float) {
        val y = top + dotsY
        for (i in -1..1) canvas.drawCircle(centerX + i * spacing, y, radius, typography.ornamentPaint)
    }
}

/**
 * A table as a grid that fits the width: columns share the width by how much text they hold.
 * [squeezed] is the table when its columns are narrower than their longest words, which then
 * break; a tap opens it at its natural width.
 */
private class TableBlock(
    val squeezed: Table?,
    private val cells: Array<StaticLayout>,
    private val readings: Array<Readings?>,
    /** Left and top of each cell's text. */
    private val cellX: FloatArray,
    private val cellY: IntArray,
    /** Top of each row, plus the table's bottom. */
    private val rowY: IntArray,
    /** Where each row starts in the table's plain text. */
    private val rowStart: IntArray,
    /** Where each cell starts in the table's plain text. */
    cellStart: IntArray,
    /** Where each cell sits in the grid. */
    private val places: Array<Readable.Cell>,
    private val columns: Int,
    private val left: Float,
    val right: Float,
    override val height: Int,
    private val typography: Typography,
) : BlockLayout() {
    override val pieces = List(cells.size) { TextPiece(cells[it], cellX[it], cellY[it], cellStart[it], justified = null) }
    override val lineCount get() = rowStart.size
    override fun lineTop(line: Int) = rowY[line]
    override fun lineBottom(line: Int) = rowY[line + 1]
    override fun lineStart(line: Int) = rowStart[line]
    override fun lineOf(offset: Int): Int {
        var row = 0
        while (row + 1 < rowStart.size && rowStart[row + 1] <= offset) row++
        return row
    }

    override fun offsetAt(x: Float, y: Int): Int {
        val piece = pieces.minWithOrNull(
            compareBy<TextPiece> { if (y < it.y) it.y - y else max(0, y - it.y - it.layout.height) }
                .thenBy { if (x < it.x) it.x - x else max(0f, x - it.x - it.layout.width) },
        ) ?: return 0
        val line = piece.layout.getLineForVertical((y - piece.y).coerceIn(0, max(0, piece.layout.height - 1)))
        return piece.start + piece.layout.getOffsetForHorizontal(line, x - piece.x)
    }

    override val readables by lazy {
        val open = squeezed?.let { Tap.Table(it, RectF(left, rowY.first().toFloat(), right, rowY.last().toFloat())) }
        val table = Readable.Table(Rect(left.roundToInt(), rowY.first(), right.roundToInt(), rowY.last()), rowY.size - 1, columns, open)
        listOf(table) + pieces.mapIndexed { i, piece -> Readable.Text(piece.bounds(), piece, cell = places[i]) }
    }

    override fun draw(canvas: Canvas, top: Float) {
        for (y in rowY) canvas.drawRect(left, top + y, right, top + y + typography.ruleWidth, typography.rulePaint)
        for (i in cells.indices) canvas.withTranslation(cellX[i], top + cellY[i]) {
            cells[i].draw(this)
            readings[i]?.draw(this)
        }
    }

    override fun tap(x: Float, y: Int, slop: Int): Tap? {
        for (i in cells.indices) {
            val cell = cells[i]
            if (x < cellX[i] - slop || x > cellX[i] + cell.width + slop || y < cellY[i] - slop || y > cellY[i] + cell.height + slop) continue
            linkAt(cell, justified = null, x - cellX[i], y - cellY[i], slop)?.let { return it }
            pictureAt(cell, justified = null, x - cellX[i], y - cellY[i], slop)?.let { return it.offsetBy(cellX[i], cellY[i]) }
            formulaAt(cell, justified = null, x - cellX[i], y - cellY[i], slop)?.let { return it.offsetBy(cellX[i], cellY[i]) }
        }
        val table = squeezed ?: return null
        if (x < left || x > right || y < rowY.first() || y > rowY.last()) return null
        return Tap.Table(table, RectF(left, rowY.first().toFloat(), right, rowY.last().toFloat()))
    }
}

/**
 * A table too narrow for its words, drawn like a picture of it: [natural], laid out as wide as its
 * words want, scaled down by [scale] to the column from [left], [gap] below the block's top. Its
 * words aren't broken, its text is too small to select, and a tap opens it at reading size.
 */
private class FittedTable(
    private val natural: TableBlock,
    private val table: Table,
    private val scale: Float,
    private val left: Float,
    private val gap: Int,
    end: Int,
) : BlockLayout() {
    private val drawnHeight = (natural.height * scale).roundToInt()
    private val bounds = RectF(left, gap.toFloat(), left + natural.right * scale, (gap + drawnHeight).toFloat())
    override val height = gap + drawnHeight + end
    override val lineCount = 1
    override fun lineTop(line: Int) = gap
    override fun lineBottom(line: Int) = gap + drawnHeight
    override fun lineStart(line: Int) = 0
    override fun lineOf(offset: Int) = 0

    override fun draw(canvas: Canvas, top: Float) {
        canvas.withTranslation(left, top + gap) {
            scale(scale, scale)
            natural.draw(this, 0f)
        }
    }

    override fun tap(x: Float, y: Int, slop: Int): Tap? {
        val inside = x >= bounds.left - slop && x <= bounds.right + slop && y >= bounds.top - slop && y <= bounds.bottom + slop
        return if (inside) Tap.Table(table, RectF(bounds)) else null
    }

    /** TalkBack reads it cell by cell as it does any table, where the cells are drawn. */
    override val readables by lazy {
        natural.readables.map { readable ->
            val drawn = Rect(
                (left + readable.bounds.left * scale).roundToInt(),
                gap + (readable.bounds.top * scale).roundToInt(),
                (left + readable.bounds.right * scale).roundToInt(),
                gap + (readable.bounds.bottom * scale).roundToInt(),
            )
            when (readable) {
                is Readable.Table -> Readable.Table(drawn, readable.rows, readable.columns, Tap.Table(table, RectF(bounds)))
                is Readable.Text -> Readable.Text(drawn, readable.piece, selectable = false, cell = readable.cell)
                else -> readable
            }
        }
    }
}

/** The link nearest to ([x], [y]) in [layout], within [slop] pixels. */
private fun linkAt(layout: Layout, justified: JustifiedLines?, x: Float, y: Int, slop: Int): Tap? {
    if (y < -slop || y > layout.height + slop) return null
    val text = layout.text as? Spanned ?: return null
    val line = layout.getLineForVertical(y.coerceIn(0, layout.height - 1))
    val from = layout.drawnOffsetForHorizontal(line, x - slop, justified)
    val to = layout.drawnOffsetForHorizontal(line, x + slop, justified)
    var best: Tap? = null
    var bestDistance = Float.MAX_VALUE
    for (link in text.getSpans(min(from, to), max(from, to), LinkSpan::class.java)) {
        val lineStart = layout.getLineStart(line)
        val lineEnd = layout.getLineEnd(line)
        val start = text.getSpanStart(link).coerceIn(lineStart, lineEnd)
        val end = text.getSpanEnd(link).coerceIn(lineStart, lineEnd)
        if (start >= end) continue
        val a = layout.drawnHorizontal(start, justified, line)
        val b = layout.drawnHorizontal(end, justified, line)
        val distance = if (x in min(a, b)..max(a, b)) 0f else min(abs(x - a), abs(x - b))
        if (distance <= slop && distance < bestDistance) {
            best = link.tap
            bestDistance = distance
        }
    }
    return best
}

/** The inline picture at ([x], [y]) in [layout], within [slop] pixels, with its bounds in the layout. */
private fun pictureAt(layout: Layout, justified: JustifiedLines?, x: Float, y: Int, slop: Int): Tap.Picture? {
    if (y < -slop || y > layout.height + slop) return null
    val text = layout.text as? Spanned ?: return null
    val line = layout.getLineForVertical(y.coerceIn(0, layout.height - 1))
    val bounds = RectF()
    for (span in text.getSpans(layout.getLineStart(line), layout.getLineEnd(line), InlinePictureSpan::class.java)) {
        val picture = span.picture ?: continue
        val start = text.getSpanStart(span)
        if (start < layout.getLineStart(line) || start >= layout.getLineEnd(line)) continue
        span.place(layout.drawnHorizontal(start, justified, line), layout.getLineBaseline(line), bounds)
        val inside = x >= bounds.left - slop && x <= bounds.right + slop && y >= bounds.top - slop && y <= bounds.bottom + slop
        if (inside) return Tap.Picture(picture, span.alt, RectF(bounds))
    }
    return null
}

/** The formula at ([x], [y]) in [layout] that was drawn smaller to fit its line, within [slop] pixels. */
private fun formulaAt(layout: Layout, justified: JustifiedLines?, x: Float, y: Int, slop: Int): Tap.Formula? {
    if (y < -slop || y > layout.height + slop) return null
    val text = layout.text as? Spanned ?: return null
    val line = layout.getLineForVertical(y.coerceIn(0, layout.height - 1))
    val bounds = RectF()
    for (span in text.getSpans(layout.getLineStart(line), layout.getLineEnd(line), FormulaSpan::class.java)) {
        val drawing = span.drawing?.takeIf { it.shrunk } ?: continue
        val start = text.getSpanStart(span)
        if (start < layout.getLineStart(line) || start >= layout.getLineEnd(line)) continue
        span.place(layout.drawnHorizontal(start, justified, line), layout.getLineBaseline(line), bounds)
        val inside = x >= bounds.left - slop && x <= bounds.right + slop && y >= bounds.top - slop && y <= bounds.bottom + slop
        if (inside) return Tap.Formula(drawing, span.spoken ?: span.text, RectF(bounds))
    }
    return null
}

private fun Tap.Formula.offsetBy(dx: Float, dy: Int) = Tap.Formula(formula, alt, RectF(bounds).apply { offset(dx, dy.toFloat()) })

/** This tap with its bounds moved by ([dx], [dy]), from a piece of a block to the block. */
private fun Tap.Picture.offsetBy(dx: Float, dy: Int) = Tap.Picture(picture, alt, RectF(bounds).apply { offset(dx, dy.toFloat()) })

/**
 * Lays out blocks of a passage for one screen size and text size. It holds no mutable state, so
 * the layout thread and the main thread can both use it.
 */
class BlockFactory(
    private val passage: Passage,
    val typography: Typography,
    private val pictures: Pictures,
    /** Size of the surface the passage is shown on. */
    val width: Int,
    val height: Int,
    /** System bars and cutouts. Text scrolls under them; they only pad the ends of the passage. */
    val insets: Insets,
    /** Space above the passage's first block and below its last. */
    private val topPadding: Int = insets.top + typography.lineHeight * 2,
    private val bottomPadding: Int = insets.bottom + typography.lineHeight * 3,
    /** The card that ends the book, for the reading stream; a note's passage ends with its text. */
    private val finish: FinishCard? = null,
) {
    private val spans = Spans(typography, pictures)
    private val available = max(1, width - insets.left - insets.right - 2 * typography.margin)

    /** Width of the text column. */
    val measure = min(available, typography.maxMeasure)

    /** How the column's prose is set: one decision for the whole column, so quotes and lists match the text around them. */
    val setting = typography.setting(measure)

    /** Left edge of the text column. */
    val left = insets.left + typography.margin + (available - measure) / 2
    private val bookRtl = passage.book.metadata.direction == TextDirection.RTL

    /** Tallest a picture may be: one screen between the system bars, with some air. */
    private val maxPictureHeight = max(1, height - insets.top - insets.bottom - 2 * typography.lineHeight)

    /** Lays out block [index]. The book's last block carries the [finish] card, which ends the book. */
    fun layout(index: Int): BlockLayout {
        val block = content(index)
        if (finish == null || index < passage.size - 1) return block
        // The card goes in the air that ends the book, from where the last block's own content ends.
        return FinishedBlock(block, finish.layout(typography, left, measure, above = block.height - bottomPadding, bottomPadding))
    }

    private fun content(index: Int): BlockLayout {
        val block = passage.block(index)
        if (hidden(index)) return EmptyBlock(if (index == passage.size - 1) bottomPadding else 0)
        val gap = gapBefore(index)
        val end = if (index == passage.size - 1) bottomPadding else 0
        return when (block) {
            is Paragraph -> text(index, block.text, typography.body, typography.lineHeight, gap, end, block.nesting, block.lang, block.align, Style.PROSE)
            is Heading -> {
                val paint = typography.heading(block.level)
                text(index, block.text, paint, typography.headingLineHeight(block.level), gap, end, block.nesting, block.lang, Align.START, Style.HEADING)
            }
            is Preformatted -> text(index, block.text, typography.mono, (typography.mono.textSize * 1.4f).roundToInt(), gap, end, block.nesting, null, Align.START, Style.CODE)
            is Fallback -> drawing(block)?.let { picture ->
                val (x, width) = box(block.nesting, bookRtl)
                PictureBlock(picture, block.description, x + (width - picture.width) / 2f, gap, gap + picture.height + end, typography.picturePaint)
            } ?: figureText(index, block.description, gap, end, block.nesting)
            is Formula -> {
                val (x, width) = box(block.nesting, bookRtl)
                val drawing = FormulaDrawing(block.content, typography.textSize, typography.body.typeface, display = true, width.toFloat())
                FormulaBlock(drawing, block.spoken ?: block.text, x + (width - drawing.width) / 2f, gap, gap + FormulaBlock.heightOf(drawing) + end, typography.colors.text)
            }
            is Image -> {
                val (x, width) = box(block.nesting, bookRtl)
                val picture = pictures.block(block.source, width, maxPictureHeight, block.size, bodyUnits)
                if (picture == null) {
                    figureText(index, block.alt, gap, end, block.nesting)
                } else {
                    PictureBlock(picture, block.alt, x + (width - picture.width) / 2f, gap, gap + picture.height + end, typography.picturePaint)
                }
            }
            is SceneBreak -> OrnamentBlock(left + measure / 2f, gap + typography.lineHeight / 2, gap + typography.lineHeight + end, typography)
            is Table -> fittedTable(index, block, gap, end)
        }
    }

    private enum class Style { PROSE, HEADING, CODE, FIGURE }

    /** Cached metrics for justifying body prose without re-measuring per paragraph. */
    private val bodySpaceWidth = typography.body.measureText(" ")
    private val bodyHyphen = defaultHyphen(typography.body)

    /** The text's units where a picture stands as its own block. */
    private val bodyUnits = TextUnits(typography.textSize, xHeight(typography.body))

    /** A drawing the book sets in its text as SVG markup, drawn like a picture; null when it can't be read. */
    private fun drawing(block: Fallback): Picture? {
        val width = box(block.nesting, bookRtl).second
        return pictures.block(pictures.drawn(block.markup), width, maxPictureHeight)
    }

    private fun figureText(index: Int, description: String, gap: Int, end: Int, nesting: Nesting) =
        text(index, StyledText(description), typography.figure, typography.lineHeight, gap, end, nesting, null, Align.CENTER, Style.FIGURE)

    private fun text(
        index: Int,
        styled: StyledText,
        paint: TextPaint,
        lineHeight: Int,
        gap: Int,
        end: Int,
        nesting: Nesting,
        lang: String?,
        align: Align,
        style: Style,
    ): BlockLayout {
        val width = box(nesting, rtl = false).second
        val text = spans.spannable(styled, paint, lineHeight, lang, index, width)
        val wide = setting == LineSetting.JUSTIFIED
        val justified = style == Style.PROSE && align == Align.START && wide
        val hyphenation = when {
            style != Style.PROSE -> Layout.HYPHENATION_FREQUENCY_NONE
            wide -> Layout.HYPHENATION_FREQUENCY_FULL_FAST
            // A short line keeps its words whole unless one would leave a gaping edge.
            else -> Layout.HYPHENATION_FREQUENCY_NORMAL_FAST
        }
        val layout = StaticLayout.Builder.obtain(text, 0, text.length, paint, width)
            .setAlignment(
                when (align) {
                    Align.START -> Layout.Alignment.ALIGN_NORMAL
                    Align.CENTER -> Layout.Alignment.ALIGN_CENTER
                    Align.END -> Layout.Alignment.ALIGN_OPPOSITE
                },
            )
            .setTextDirection(TextDirectionHeuristics.FIRSTSTRONG_LTR)
            .setBreakStrategy(if (style == Style.CODE) LineBreaker.BREAK_STRATEGY_SIMPLE else LineBreaker.BREAK_STRATEGY_HIGH_QUALITY)
            .setHyphenationFrequency(hyphenation)
            // Android breaks justified text into lines; Quokka sets each line, which this layout doesn't draw.
            .setJustificationMode(
                if (justified) LineBreaker.JUSTIFICATION_MODE_INTER_WORD else LineBreaker.JUSTIFICATION_MODE_NONE,
            )
            .setIncludePad(false)
            .setUseLineSpacingFromFallbacks(true)
            .build()
        val rtl = layout.lineCount > 0 && layout.getParagraphDirection(0) == Layout.DIR_RIGHT_TO_LEFT

        // Quote rules sit at the start side, one per level; a rule continues from the block above when it shares the quote.
        val depth = nesting.quoteDepth
        val ruleX: FloatArray
        val ruleTop: IntArray
        if (depth == 0) {
            ruleX = EMPTY_FLOATS
            ruleTop = EMPTY_INTS
        } else {
            val previousDepth = previousVisible(index)?.let { passage.block(it).nesting.quoteDepth } ?: 0
            ruleX = FloatArray(depth) { level ->
                if (rtl) (left + measure - level * typography.quoteIndent - typography.ruleWidth) else (left + level * typography.quoteIndent).toFloat()
            }
            ruleTop = IntArray(depth) { level -> if (level < previousDepth && !passage.startsChapter(index)) 0 else gap }
        }

        val marker = nesting.marker?.label()
        val markerGap = typography.textSize * 0.4f
        val textLeft = box(nesting, rtl).first
        val lines = if (justified && (layout.lineCount > 1 || (layout.lineCount == 1 && layout.getLineMax(0) > layout.width - paint.textSize))) {
            if (paint === typography.body) justify(layout, paint, bodySpaceWidth, bodyHyphen) else justify(layout, paint)
        } else {
            null
        }
        return TextBlock(
            layout = layout,
            left = textLeft.toFloat(),
            textTop = gap,
            height = gap + layout.height + end,
            ruleX = ruleX,
            ruleTop = ruleTop,
            marker = marker,
            markerX = if (rtl) textLeft + width + markerGap + typography.marker.measureText(marker.orEmpty()) else textLeft - markerGap,
            markerPaint = typography.marker,
            typography = typography,
            selectable = passage.block(index).isSelectable(),
            justified = lines,
            heading = style == Style.HEADING,
            hasInlinePictures = styled.spans.any { it.style is InlineImage },
            readings = Readings.of(layout, lines, paint),
        )
    }

    /**
     * [table] as wide as its columns want, up to [WIDE_MEASURES] lines of text across, on the page
     * color with a margin all round: how the viewer shows a table squeezed narrower than its words.
     */
    fun drawWide(index: Int, table: Table): android.graphics.Picture {
        val margin = typography.margin
        val block = table(index, table, margin, margin, wide = true) as TableBlock
        val drawing = android.graphics.Picture()
        val width = (block.right + margin).roundToInt()
        val canvas = drawing.beginRecording(width, block.height)
        // A rectangle, not drawColor, which would fill whatever canvas plays the drawing back.
        canvas.drawRect(0f, 0f, width.toFloat(), block.height.toFloat(), Paint().apply { color = typography.colors.page })
        block.draw(canvas, 0f)
        drawing.endRecording()
        return drawing
    }

    /** [formula] at reading size on the page color: how the viewer shows one drawn smaller to fit its line. */
    fun drawFormula(formula: FormulaDrawing): android.graphics.Picture = formula.atReadingSize(typography.colors)

    /**
     * [table], block [index], in the column; when [fit] and the column is narrower than its words,
     * laid out once at its natural width and scaled down to fit so no word breaks.
     */
    private fun fittedTable(index: Int, table: Table, gap: Int, end: Int): BlockLayout =
        table(index, table, gap, end, fit = true)

    private fun table(index: Int, table: Table, gap: Int, end: Int, wide: Boolean = false, fit: Boolean = false): BlockLayout {
        val (boxX, boxWidth) = box(table.nesting, bookRtl)
        val padX = (typography.textSize * 0.5f).roundToInt()
        val padY = (typography.textSize * 0.4f).roundToInt()
        val lineHeight = (typography.table.textSize * 1.4f).roundToInt()

        // Rows start in the plain text the way Table.plainText joins them: cells by tabs, rows by newlines.
        val rowStart = IntArray(table.rows.size)
        for (r in 1 until table.rows.size) {
            val previous = table.rows[r - 1].cells
            rowStart[r] = rowStart[r - 1] + previous.sumOf { it.text.text.length } + max(0, previous.size - 1) + 1
        }

        // Place cells on a grid, honoring column and row spans.
        class Placed(val row: Int, val column: Int, val columns: Int, val rows: Int, val text: Spanned, val paint: TextPaint, val start: Int, val header: Boolean)
        val placed = ArrayList<Placed>()
        val taken = ArrayList<BooleanArray>()
        fun takenAt(row: Int, column: Int): Boolean = row < taken.size && column < taken[row].size && taken[row][column]
        fun take(row: Int, column: Int) {
            while (taken.size <= row) taken += BooleanArray(0)
            if (taken[row].size <= column) taken[row] = taken[row].copyOf(column + 1)
            taken[row][column] = true
        }
        for ((r, row) in table.rows.withIndex()) {
            var column = 0
            var start = rowStart[r]
            for (cell in row.cells) {
                while (takenAt(r, column)) column++
                val columns = cell.colSpan.coerceIn(1, 64)
                val rows = cell.rowSpan.coerceIn(1, table.rows.size - r)
                for (dr in 0 until rows) for (dc in 0 until columns) take(r + dr, column + dc)
                val paint = if (cell.header) typography.tableHeader else typography.table
                placed += Placed(r, column, columns, rows, spans.spannable(cell.text, paint, lineHeight, null, index, boxWidth), paint, start, cell.header)
                column += columns
                start += cell.text.text.length + 1
            }
        }
        val columnCount = max(1, placed.maxOfOrNull { it.column + it.columns } ?: 1)

        // Each column wants its longest line and needs its longest word; share the width between the two.
        val minWidth = FloatArray(columnCount)
        val maxWidth = FloatArray(columnCount)
        fun spread(target: FloatArray, cell: Placed, wanted: Float) {
            var have = 0f
            for (c in cell.column until cell.column + cell.columns) have += target[c]
            if (wanted > have) for (c in cell.column until cell.column + cell.columns) target[c] += (wanted - have) / cell.columns
        }
        for (cell in placed.sortedBy { it.columns }) {
            val longest = Layout.getDesiredWidth(cell.text, cell.paint) + 2 * padX
            val word = longestWordWidth(cell.text, cell.paint) + 2 * padX
            spread(minWidth, cell, word)
            spread(maxWidth, cell, max(longest, word))
        }
        val sumMin = minWidth.sum()
        val sumMax = maxWidth.sum()
        val scaled = fit && !wide && sumMin > boxWidth + 1
        val useWide = wide || scaled
        val x = if (scaled) 0 else if (wide) typography.margin else boxX
        val width = if (useWide) min(sumMax, max(sumMin, measure * WIDE_MEASURES)) else boxWidth.toFloat()
        val columnWidth = FloatArray(columnCount) { c ->
            when {
                sumMax <= width -> maxWidth[c]
                sumMin >= width -> minWidth[c] * width / sumMin
                else -> minWidth[c] + (maxWidth[c] - minWidth[c]) * (width - sumMin) / (sumMax - sumMin)
            }
        }
        val tableWidth = columnWidth.sum()
        val rtl = bookRtl
        val tableLeft = if (rtl) x + width - tableWidth else x.toFloat()
        val columnX = FloatArray(columnCount + 1)
        for (c in 0 until columnCount) columnX[c + 1] = columnX[c] + columnWidth[c]

        val layouts = placed.map { cell ->
            val cellWidth = max(1, (columnX[cell.column + cell.columns] - columnX[cell.column] - 2 * padX).roundToInt())
            StaticLayout.Builder.obtain(cell.text, 0, cell.text.length, cell.paint, cellWidth)
                .setTextDirection(TextDirectionHeuristics.FIRSTSTRONG_LTR)
                .setBreakStrategy(LineBreaker.BREAK_STRATEGY_HIGH_QUALITY)
                .setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NORMAL_FAST)
                .setIncludePad(false)
                .setUseLineSpacingFromFallbacks(true)
                .build()
        }

        // Rows are as tall as their tallest cell; a cell spanning rows stretches the last of them.
        val rowCount = max(table.rows.size, taken.size)
        val rowHeight = IntArray(rowCount) { 2 * padY }
        for ((i, cell) in placed.withIndex()) if (cell.rows == 1) rowHeight[cell.row] = max(rowHeight[cell.row], layouts[i].height + 2 * padY)
        for ((i, cell) in placed.withIndex()) {
            if (cell.rows == 1) continue
            val spanned = (cell.row until cell.row + cell.rows).sumOf { rowHeight[it] }
            val need = layouts[i].height + 2 * padY
            if (need > spanned) rowHeight[cell.row + cell.rows - 1] += need - spanned
        }
        val rowY = IntArray(rowCount + 1)
        rowY[0] = if (scaled) 0 else gap
        for (r in 0 until rowCount) rowY[r + 1] = rowY[r] + rowHeight[r]

        val block = TableBlock(
            squeezed = table.takeIf { sumMin > width + 1 },
            cells = layouts.toTypedArray(),
            readings = Array(layouts.size) { Readings.of(layouts[it], justified = null, placed[it].paint) },
            cellX = FloatArray(placed.size) { i ->
                val cell = placed[i]
                if (rtl) tableLeft + tableWidth - columnX[cell.column + cell.columns] + padX else tableLeft + columnX[cell.column] + padX
            },
            cellY = IntArray(placed.size) { i -> rowY[placed[i].row] + padY },
            rowY = rowY,
            rowStart = if (rowStart.isEmpty()) intArrayOf(0) else rowStart,
            cellStart = IntArray(placed.size) { placed[it].start },
            places = Array(placed.size) { i -> placed[i].run { Readable.Cell(row, column, rows, columns, header) } },
            columns = columnCount,
            left = tableLeft,
            right = tableLeft + tableWidth,
            height = rowY[rowCount] + if (scaled) 0 else end,
            typography = typography,
        )
        if (!scaled) return block
        val scale = min(1f, boxWidth / block.right)
        val drawn = block.right * scale
        return FittedTable(block, table, scale, if (rtl) boxX + boxWidth - drawn else boxX.toFloat(), gap, end)
    }

    private fun longestWordWidth(text: CharSequence, paint: TextPaint): Float {
        var maxWord = 0f
        var start = 0
        val length = text.length
        while (start < length) {
            while (start < length && text[start].isWhitespace()) start++
            var end = start
            while (end < length && !text[end].isWhitespace()) end++
            if (end > start) {
                // A drawing in the text is as wide as its span says, not as the character that stands for it.
                val drawn = StyledText.OBJECT_REPLACEMENT in text.subSequence(start, end)
                maxWord = max(maxWord, if (drawn) Layout.getDesiredWidth(text, start, end, paint) else paint.measureText(text, start, end))
            }
            start = end
        }
        return maxWord
    }

    /** Left edge and width of a block, after quote and list insets, which sit on the side where lines start. */
    private fun box(nesting: Nesting, rtl: Boolean): Pair<Int, Int> {
        val inset = nestingInset(nesting)
        return (if (rtl) left else left + inset) to max(1, measure - inset)
    }

    private fun nestingInset(nesting: Nesting) = nesting.quoteDepth * typography.quoteIndent + nesting.listDepth * typography.listIndent

    /** Space above block [index], decided by what it is and what comes before it. */
    private fun gapBefore(index: Int): Int {
        val previous = previousVisible(index) ?: return topPadding
        val block = passage.block(index)
        if (passage.chapter(previous) != passage.chapter(index)) return max(typography.chapterGap, (block as? Heading)?.let { typography.headingGap(it.level) } ?: 0)
        val before = passage.block(previous)
        return when {
            block is Heading -> if (before is Heading) typography.headingBelowGap else typography.headingGap(block.level)
            before is Heading -> typography.headingBelowGap
            isFigure(block) || isFigure(before) -> typography.figureGap
            else -> typography.paragraphGap
        }
    }

    private fun isFigure(block: Block) = block is Image || block is Table || block is SceneBreak || block is Fallback || block is Formula

    private fun previousVisible(index: Int): Int? {
        var i = index - 1
        while (i >= 0 && hidden(i)) i--
        return if (i >= 0) i else null
    }

    /** Blocks that show nothing: ornaments next to a chapter break or another ornament, and empty figures. */
    private fun hidden(index: Int): Boolean = when (val block = passage.block(index)) {
        is SceneBreak -> {
            val chapter = passage.chapter(index)
            index == 0 || passage.startsChapter(index) || passage.block(index - 1) is SceneBreak ||
                index == passage.size - 1 || passage.chapter(index + 1) != chapter
        }
        is Fallback -> block.description.isBlank() && !pictures.readable(pictures.drawn(block.markup))
        is Image -> block.alt.isBlank() && !pictures.readable(block.source)
        is Table -> block.rows.isEmpty()
        is Paragraph, is Heading, is Preformatted, is Formula -> false
    }

    private companion object {
        val EMPTY_FLOATS = FloatArray(0)
        val EMPTY_INTS = IntArray(0)

        /** How wide, in columns of text, a table may open in the viewer before its cells wrap. */
        const val WIDE_MEASURES = 2.5f
    }
}
