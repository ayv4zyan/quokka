package app.quokka.reader.layout

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import app.quokka.engine.epub.EpubArchive
import app.quokka.engine.epub.EpubException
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

    /** How many pixels wide the picture itself is. */
    val pixelWidth: Int get() = pictures.intrinsicSize(source)?.get(0) ?: width
}

/**
 * The book's pictures. Sizes come from the image headers, so a block's height is exact before any
 * pixels are decoded. Pixels are decoded off the main thread at the size they are shown.
 */
class Pictures(private val archive: EpubArchive, private val density: Float, private val onDecoded: Runnable) : Closeable {
    private val sizes = ConcurrentHashMap<String, IntArray>()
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

    /** A picture shown as its own block: never wider than [maxWidth] or taller than [maxHeight]. */
    fun block(source: String, maxWidth: Int, maxHeight: Int): Picture? {
        val size = intrinsicSize(source) ?: return null
        // One pixel of the book's picture is one density-independent pixel on screen.
        var width = min(maxWidth.toFloat(), size[0] * density)
        var height = width * size[1] / size[0]
        if (height > maxHeight) {
            height = maxHeight.toFloat()
            width = height * size[0] / size[1]
        }
        return picture(source, width.roundToInt(), height.roundToInt())
    }

    /** A picture inside a line of text, as tall as the text. */
    fun inline(source: String, textSize: Float): Picture? {
        val size = intrinsicSize(source) ?: return null
        val height = textSize.roundToInt()
        val width = min(height * size[0] / size[1], (textSize * 8).roundToInt())
        return picture(source, width, height)
    }

    /** Whether [source] is a picture Quokka can show. */
    fun readable(source: String) = intrinsicSize(source) != null

    internal fun intrinsicSize(source: String): IntArray? {
        val size = sizes.getOrPut(source) {
            val bytes = read(source)
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            if (bytes != null) BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
            intArrayOf(options.outWidth, options.outHeight)
        }
        return size.takeIf { it[0] > 0 && it[1] > 0 }
    }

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
        val bitmap = read(picture.source)?.let { bytes ->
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

    /** The picture's bytes, or null when they can't be read, also once the book was closed under a late layout. */
    private fun read(source: String): ByteArray? = try {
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
    }
}
