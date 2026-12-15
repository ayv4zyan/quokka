package app.quokka.library

import android.content.Context
import android.content.pm.ShortcutManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import androidx.compose.ui.graphics.toArgb
import androidx.core.graphics.createBitmap
import androidx.core.graphics.drawable.IconCompat
import androidx.core.graphics.withClip
import app.quokka.QuokkaApp
import app.quokka.style.Face
import java.io.File
import java.io.IOException
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Adaptive icons for book shortcuts: the whole cover standing on paper, or for a book without one
 * its library color with a cream initial, or an open book when the title has no letter to show.
 */
internal class ShortcutIcons(private val context: Context) {
    /** As sharp as the system keeps a shortcut icon (96dp): it scales anything larger down to this. */
    private val size = context.getSystemService(ShortcutManager::class.java).let { minOf(it.iconMaxWidth, it.iconMaxHeight) }
    /** The library's cover type, with the system serif for scripts Literata doesn't draw. */
    private val literata by lazy { QuokkaApp.of(context).fonts.of(Face.LITERATA).family }

    fun of(id: String, book: BookMeta): IconCompat {
        val bitmap = createBitmap(size, size)
        val canvas = Canvas(bitmap)
        val cover = book.coverPath?.let(::decode)
        if (cover == null) {
            canvas.drawColor(coverColor(id).toArgb())
            val initial = monogram(book.title)
            if (initial == null) drawBook(canvas) else drawInitial(canvas, initial)
        } else {
            canvas.drawColor(PAPER.toArgb())
            try {
                drawCover(canvas, cover)
            } finally {
                cover.recycle()
            }
        }
        return IconCompat.createWithAdaptiveBitmap(bitmap)
    }

    private fun decode(path: String): Bitmap? = try {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(File(path))) { decoder, info, _ ->
            val width = info.size.width
            val height = info.size.height
            val scale = minOf(1f, size * SAFE_ZONE / maxOf(width, height))
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetSize((width * scale).roundToInt().coerceAtLeast(1), (height * scale).roundToInt().coerceAtLeast(1))
        }
    } catch (_: IOException) {
        null
    }

    /**
     * The whole cover, as the library shows it: its own shape within reason, rounded a little, lifted
     * off the paper and edged with a hairline so a pale cover keeps its shape. Its corners meet the
     * safe zone's circle, so no launcher's mask cuts off the title or the author.
     */
    private fun drawCover(canvas: Canvas, cover: Bitmap) {
        val aspect = (cover.width.toFloat() / cover.height).coerceIn(NARROWEST_COVER, WIDEST_COVER)
        val height = size * SAFE_ZONE / hypot(aspect, 1f)
        val width = height * aspect
        val frame = RectF((size - width) / 2, (size - height) / 2, (size + width) / 2, (size + height) / 2)
        val unit = size / 108f
        val corner = 2f * unit
        canvas.drawRoundRect(frame, corner, corner, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = PAPER.toArgb()
            setShadowLayer(2f * unit, 0f, unit, SHADOW)
        })
        // An odd banner or sliver is cropped toward a book's shape from its middle, like the library's covers.
        val sourceWidth = minOf(cover.width.toFloat(), cover.height * aspect)
        val sourceHeight = sourceWidth / aspect
        val left = ((cover.width - sourceWidth) / 2).roundToInt()
        val top = ((cover.height - sourceHeight) / 2).roundToInt()
        val source = Rect(left, top, left + sourceWidth.roundToInt(), top + sourceHeight.roundToInt())
        val clip = Path().apply { addRoundRect(frame, corner, corner, Path.Direction.CW) }
        canvas.withClip(clip) {
            drawBitmap(cover, source, frame, Paint(Paint.FILTER_BITMAP_FLAG))
        }
        canvas.drawRoundRect(frame, corner, corner, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = RIM
            style = Paint.Style.STROKE
            strokeWidth = 0.6f * unit
        })
    }

    private fun drawInitial(canvas: Canvas, initial: String) {
        val maxExtent = size * 44f / 108f
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = PAPER.toArgb()
            typeface = literata
            textSize = size * 56f / 108f
        }
        val bounds = Rect()
        paint.getTextBounds(initial, 0, initial.length, bounds)
        val fit = maxExtent / maxOf(1, bounds.width(), bounds.height())
        if (fit < 1f) {
            paint.textSize *= fit
            paint.getTextBounds(initial, 0, initial.length, bounds)
        }
        canvas.drawText(initial, size / 2f - bounds.exactCenterX(), size / 2f - bounds.exactCenterY(), paint)
    }

    private fun drawBook(canvas: Canvas) {
        val unit = size / 108f
        canvas.scale(unit, unit)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = PAPER.toArgb()
            style = Paint.Style.STROKE
            strokeWidth = 3f
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
        }
        canvas.drawPath(Path().apply {
            moveTo(54f, 41f)
            quadTo(45f, 33f, 33f, 38f)
            lineTo(33f, 68f)
            quadTo(45f, 63f, 54f, 71f)
            quadTo(63f, 63f, 75f, 68f)
            lineTo(75f, 38f)
            quadTo(63f, 33f, 54f, 41f)
            close()
            moveTo(54f, 41f)
            lineTo(54f, 71f)
        }, paint)
    }
}

/** The share of an adaptive icon that every launcher's mask shows: its middle 66 of 108 units. */
private const val SAFE_ZONE = 66f / 108f

/** The library's lift and hairline, for a cover on the icon's paper. */
private const val SHADOW = 0x40000000
private const val RIM = 0x1F000000
