package app.quokka.reader.layout

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.util.SizeF
import androidx.core.graphics.createBitmap
import app.quokka.engine.epub.EpubArchive
import app.quokka.engine.epub.EpubException
import app.quokka.engine.model.RelativeSize
import app.quokka.engine.model.RelativeUnit
import com.caverock.androidsvg.RenderOptions
import com.caverock.androidsvg.SVG
import com.caverock.androidsvg.SVGParseException
import java.io.Closeable
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** A picture at the size it is shown. Its size is exact from the start; its pixels arrive later. */
class Picture internal constructor(val source: String, val width: Int, val height: Int, private val pictures: Pictures) {
    @Volatile
    var bitmap: Bitmap? = null
        internal set

    /**
     * Whether the picture is open fullscreen. Its place in the text stays empty meanwhile, so it
     * seems to have lifted off the page, and it lands there again when the viewer closes.
     */
    var open: Boolean
        get() = pictures.open == source
        set(value) = pictures.markOpen(if (value) source else null)

    /** The picture at its own full resolution, within what the phone can draw. Off the main thread; null when it can't be read. */
    fun decodeFull(): Bitmap? = pictures.decodeFull(source)

    /** Whether the picture is a drawing (SVG), which stays sharp at any zoom. */
    val vector: Boolean get() = pictures.isVector(source)

    /** The drawing itself, to draw sharp at any size; null for pixels. Off the main thread. */
    fun drawing(): android.graphics.Picture? = pictures.drawing(source)

    /** The page a drawing is drawn on, which it takes along when it opens fullscreen. */
    val paper: Int get() = pictures.paper

    /** How many pixels wide the picture itself is. */
    val pixelWidth: Int get() = pictures.intrinsicSize(source)?.get(0) ?: width
}

/** How big an em and an ex of the text around a picture are, in pixels: its size and its x-height. */
class TextUnits(val em: Float, val ex: Float)

/** This size in pixels where the text's units are [units]; a missing side follows [aspect], width over height. */
fun RelativeSize.pixels(units: TextUnits, aspect: Float): SizeF {
    val unit = if (this.unit == RelativeUnit.EM) units.em else units.ex
    val w = width?.times(unit)
    val h = height?.times(unit)
    return SizeF(w ?: (h!! * aspect), h ?: (w!! / aspect))
}

/** How far below the baseline a picture sized relative to the text sits, in pixels, as the book's vertical-align puts it. */
fun RelativeSize.descent(units: TextUnits) = -lift * if (unit == RelativeUnit.EM) units.em else units.ex

/**
 * The book's pictures, photographs and drawings (SVG) alike. Sizes come from the image headers
 * and the drawings' own dimensions, so a block's height is exact before any pixels are decoded.
 * Pixels are decoded off the main thread at the size they are shown; drawings are drawn there, in
 * [ink] wherever they take the text's color, as formulas do, on the page's [paper].
 */
class Pictures(
    private val archive: EpubArchive,
    private val density: Float,
    @Volatile private var ink: Int,
    paper: Int,
    private val onDecoded: Runnable,
) : Closeable {
    @Volatile
    internal var paper = paper
        private set

    private val sizes = ConcurrentHashMap<String, IntArray>()

    /** Sources that are drawings. */
    private val vectors: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Drawings parsed lately, by source; a book of formulas has thousands. */
    private val drawings = LruCache<String, SVG>(DRAWINGS_KEPT)

    /** Drawings set in the text as markup, by the source [drawn] gave them. */
    private val markup = ConcurrentHashMap<String, ByteArray>()
    private val decoded = object : LruCache<String, Bitmap>(CACHE_BYTES) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }
    private val pending = ConcurrentHashMap<String, Picture>()
    private val decoder: ExecutorService = Executors.newSingleThreadExecutor { Thread(it, "quokka-pictures") }
    private val main = Handler(Looper.getMainLooper())

    /** The picture open fullscreen, by its source. */
    @Volatile
    internal var open: String? = null
        private set

    internal fun markOpen(source: String?) {
        open = source
        main.post(onDecoded)
    }

    internal fun decodeFull(source: String): Bitmap? {
        val size = intrinsicSize(source) ?: return null
        val bytes = read(source) ?: return null
        // As large as the picture is, but no larger than a texture the phone can draw at once.
        val shrink = minOf(1f, MAX_SIDE.toFloat() / maxOf(size[0], size[1]), sqrt(MAX_PIXELS.toFloat() / (size[0].toFloat() * size[1])))
        return try {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, _, _ ->
                decoder.setTargetSize(max(1, (size[0] * shrink).roundToInt()), max(1, (size[1] * shrink).roundToInt()))
            }
        } catch (_: IOException) {
            null
        }
    }

    /**
     * A picture shown as its own block: never wider than [maxWidth] or taller than [maxHeight]. One
     * pixel of the book's picture is one density-independent pixel on screen, unless the book sizes
     * it by its text, [relative] to text whose units are [units], as a formula set on its own line.
     */
    fun block(source: String, maxWidth: Int, maxHeight: Int, relative: RelativeSize? = null, units: TextUnits? = null): Picture? {
        val size = intrinsicSize(source) ?: return null
        val wanted = units?.let { relative?.pixels(it, size[0].toFloat() / size[1]) } ?: SizeF(size[0] * density, size[1] * density)
        return picture(source, fit(wanted, maxWidth.toFloat(), maxHeight.toFloat()))
    }

    /**
     * A picture inside a line of text whose units are [units]: as tall as the text, or as the book
     * sizes it [relative] to the text. Never wider than [maxWidth], the line.
     */
    fun inline(source: String, units: TextUnits, maxWidth: Int, relative: RelativeSize? = null): Picture? {
        val size = intrinsicSize(source) ?: return null
        val aspect = size[0].toFloat() / size[1]
        val wanted = relative?.pixels(units, aspect) ?: SizeF(min(units.em * aspect, units.em * 8), units.em)
        return picture(source, fit(wanted, maxWidth.toFloat(), Float.MAX_VALUE))
    }

    /** [size], shrunk to fit [maxWidth] by [maxHeight] if it must, keeping its shape. */
    private fun fit(size: SizeF, maxWidth: Float, maxHeight: Float): SizeF {
        val shrink = minOf(1f, maxWidth / size.width, maxHeight / size.height)
        return SizeF(size.width * shrink, size.height * shrink)
    }

    /** The page's colors changed: drawings are drawn again in the new [ink], on the new [paper]. Before laying out again. */
    fun recolor(ink: Int, paper: Int) {
        if (ink == this.ink && paper == this.paper) return
        this.ink = ink
        this.paper = paper
        // Drawings were parsed and drawn in the old ink.
        drawings.evictAll()
        for (key in decoded.snapshot().keys) if (key.substringBeforeLast('@') in vectors) decoded.remove(key)
    }

    /** A source for a drawing set in the text as [svg] markup. */
    fun drawn(svg: String): String {
        val source = "$DRAWN${svg.hashCode().toUInt().toString(16)}-${svg.length}"
        markup.putIfAbsent(source, svg.toByteArray())
        return source
    }

    internal fun isVector(source: String) = source in vectors

    internal fun drawing(source: String): android.graphics.Picture? {
        val size = intrinsicSize(source) ?: return null
        // Its own parse: the decoder thread may be drawing the shared one.
        val svg = read(source)?.let(::parse)?.svg ?: return null
        return svg.renderToPicture(size[0], size[1])
    }

    /** Whether [source] is a picture Quokka can show. */
    fun readable(source: String) = intrinsicSize(source) != null

    internal fun intrinsicSize(source: String): IntArray? {
        val size = sizes.getOrPut(source) {
            val bytes = read(source) ?: return@getOrPut intArrayOf(0, 0)
            if (isSvg(source, bytes)) {
                val drawing = parse(bytes) ?: return@getOrPut intArrayOf(0, 0)
                vectors += source
                drawings.put(source, drawing.svg)
                return@getOrPut drawing.size
            }
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
            intArrayOf(options.outWidth, options.outHeight)
        }
        return size.takeIf { it[0] > 0 && it[1] > 0 }
    }

    /** A drawing's size: as it declares it, else its view box, else the web's default for a drawing without either. */
    private fun svgSize(svg: SVG): IntArray {
        val box = svg.documentViewBox?.takeIf { it.width() > 0 && it.height() > 0 }
        val width = svg.documentWidth
        val height = svg.documentHeight
        val size = when {
            width > 0 && height > 0 -> intArrayOf(width.roundToInt(), height.roundToInt())
            box != null && width > 0 -> intArrayOf(width.roundToInt(), (width * box.height() / box.width()).roundToInt())
            box != null && height > 0 -> intArrayOf((height * box.width() / box.height()).roundToInt(), height.roundToInt())
            box != null -> intArrayOf(box.width().roundToInt(), box.height().roundToInt())
            else -> intArrayOf(DEFAULT_WIDTH, DEFAULT_HEIGHT)
        }
        return size
    }

    private class Parsed(val svg: SVG, val size: IntArray)

    /**
     * [bytes] as a drawing and its own size, made to fill whatever it is drawn into: its view box,
     * its own size when it has none, scales to the whole of it. A drawing in black alone is drawn
     * in the [ink], as the text is.
     */
    private fun parse(bytes: ByteArray): Parsed? = try {
        val svg = SVG.getFromString(inked(String(bytes, Charsets.UTF_8)))
        val size = svgSize(svg)
        if (svg.documentViewBox == null) svg.setDocumentViewBox(0f, 0f, size[0].toFloat(), size[1].toFloat())
        svg.setDocumentWidth("100%")
        svg.setDocumentHeight("100%")
        Parsed(svg, size)
    } catch (_: SVGParseException) {
        null
    }

    /**
     * [markup] drawn in the [ink] when it is in black alone, as formulas and line drawings are: on a
     * dark page black would vanish, and the text's color is what black meant on paper. A drawing with
     * colors of its own, or a photograph inside, keeps them.
     */
    private fun inked(markup: String): String {
        val colors = COLOR.findAll(markup).map { it.groupValues[1].lowercase() }
        if (colors.any { it !in BLACK && it !in NO_COLOR } || EMBEDDED_IMAGE.containsMatchIn(markup)) return markup
        val ink = "#%06X".format(ink and 0xFFFFFF)
        val inked = COLOR.replace(markup) { match ->
            val color = match.groups[1]!!
            if (color.value.lowercase() !in BLACK) return@replace match.value
            match.value.substring(0, color.range.first - match.range.first) + ink + match.value.substring(color.range.last + 1 - match.range.first)
        }
        // Shapes that set no color are black by default; the drawing's root makes that the ink too.
        val root = ROOT.find(inked) ?: return inked
        if (ROOT_FILL.containsMatchIn(root.value)) return inked
        return inked.replaceRange(root.range, root.value.replaceFirst("<svg", "<svg fill=\"$ink\"", ignoreCase = true))
    }

    private fun isSvg(source: String, bytes: ByteArray): Boolean {
        if (source.startsWith(DRAWN) || source.endsWith(".svg", ignoreCase = true)) return true
        val head = String(bytes, 0, min(bytes.size, SNIFF_BYTES), Charsets.UTF_8)
        return head.trimStart('\uFEFF', ' ', '\n', '\r', '\t').startsWith("<") && head.contains("<svg")
    }

    private fun picture(source: String, size: SizeF) = picture(source, size.width.roundToInt(), size.height.roundToInt())

    private fun picture(source: String, width: Int, height: Int): Picture? {
        if (width <= 0 || height <= 0) return null
        val picture = Picture(source, width, height, this)
        val key = "$source@${width}x$height"
        val cached = decoded.get(key)
        if (cached != null) {
            picture.bitmap = cached
            return picture
        }
        // The same picture laid out twice at once (layout thread and main thread) decodes once.
        val first = pending.putIfAbsent(key, picture)
        if (first != null) return first
        try {
            decoder.execute { decode(key, picture) }
        } catch (_: RejectedExecutionException) {
            pending.remove(key)
        }
        return picture
    }

    private fun decode(key: String, picture: Picture) {
        val bitmap = if (picture.source in vectors) render(picture) else read(picture.source)?.let { bytes ->
            try {
                ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, _, _ ->
                    decoder.setTargetSize(picture.width, picture.height)
                }
            } catch (_: IOException) {
                null
            }
        }
        pending.remove(key)
        if (bitmap != null) {
            decoded.put(key, bitmap)
            picture.bitmap = bitmap
            main.post(onDecoded)
        }
    }

    /** A drawing drawn into pixels at the size it is shown. */
    private fun render(picture: Picture): Bitmap? {
        val svg = drawings.get(picture.source) ?: read(picture.source)?.let(::parse)?.svg?.also { drawings.put(picture.source, it) } ?: return null
        val bitmap = createBitmap(picture.width, picture.height)
        svg.renderToCanvas(Canvas(bitmap), RenderOptions().viewPort(0f, 0f, picture.width.toFloat(), picture.height.toFloat()))
        return bitmap
    }

    /** The picture's bytes, or null when they can't be read, also once the book was closed under a late layout. */
    private fun read(source: String): ByteArray? = markup[source] ?: try {
        archive.read(source)
    } catch (_: EpubException) {
        null
    } catch (_: IllegalStateException) {
        null
    }

    override fun close() {
        decoder.shutdownNow()
        main.removeCallbacks(onDecoded)
        decoded.evictAll()
    }

    private companion object {
        val CACHE_BYTES = (Runtime.getRuntime().maxMemory() / 8).coerceAtMost(96L * 1024 * 1024).toInt()

        /** The longest side and the most pixels a picture is decoded at for the fullscreen viewer: 64 MB at most. */
        const val MAX_SIDE = 4096
        const val MAX_PIXELS = 16 * 1024 * 1024

        const val DRAWINGS_KEPT = 64

        /** Where a drawing set in the text as markup is found, which no file in a book is. */
        const val DRAWN = "quokka-drawn:"

        /** The size a drawing that declares neither size nor view box is drawn at, as on the web. */
        const val DEFAULT_WIDTH = 300
        const val DEFAULT_HEIGHT = 150

        /** How much of a file is read to tell a drawing from a photograph. */
        const val SNIFF_BYTES = 512

        /** A color a drawing sets, in an attribute or a style: its value is the first group. */
        val COLOR = Regex("""(?:fill|stroke|color|stop-color|flood-color|lighting-color)\s*[=:]\s*["']?\s*([#\w(),. ]+?)\s*(?=["';>}]|/>)""", RegexOption.IGNORE_CASE)

        /** Black as a drawing writes it; the color around it is black too, as AndroidSVG draws it. */
        val BLACK = setOf("black", "#000", "#000000", "rgb(0,0,0)", "rgb(0, 0, 0)", "currentcolor")
        val NO_COLOR = setOf("none", "transparent", "inherit")

        val EMBEDDED_IMAGE = Regex("<(?:\\w+:)?image\\b", RegexOption.IGNORE_CASE)
        val ROOT = Regex("<svg\\b[^>]*>", RegexOption.IGNORE_CASE)
        val ROOT_FILL = Regex("""\bfill\s*[=:]""", RegexOption.IGNORE_CASE)
    }
}
