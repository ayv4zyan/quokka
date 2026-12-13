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
import app.quokka.R
import java.io.File
import java.io.IOException
import kotlin.math.roundToInt

/** Full-bleed adaptive covers, with cream type or an open book when there is no picture. */
internal class ShortcutIcons(private val context: Context) {
    private val size = context.getSystemService(ShortcutManager::class.java).let {
        minOf(it.iconMaxWidth, it.iconMaxHeight).coerceIn(108, 192)
    }
    private val literata by lazy { context.resources.getFont(R.font.literata_regular) }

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
            val scale = minOf(1f, size.toFloat() / minOf(width, height))
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetSize((width * scale).roundToInt().coerceAtLeast(1), (height * scale).roundToInt().coerceAtLeast(1))
        }
    } catch (_: IOException) {
        null
    }

    private fun drawCover(canvas: Canvas, cover: Bitmap) {
        val scale = size.toFloat() / minOf(cover.width, cover.height)
        val width = cover.width * scale
        val height = cover.height * scale
        val left = (size - width) * 0.5f
        // Leave more room for a portrait cover's title near the top of the launcher mask.
        val top = (size - height) * 0.3f
        canvas.drawBitmap(cover, null, RectF(left, top, left + width, top + height), Paint(Paint.FILTER_BITMAP_FLAG))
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
