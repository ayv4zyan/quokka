package app.quokka.style

import android.content.res.Resources
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.fonts.Font
import android.graphics.fonts.FontFamily
import android.graphics.fonts.FontStyle
import androidx.annotation.FontRes
import androidx.annotation.StringRes
import androidx.compose.ui.text.font.FontFamily as ComposeFontFamily
import app.quokka.R
import java.util.concurrent.ConcurrentHashMap

/**
 * The typefaces a reader can choose from: a warm book serif, a clean sans and a highly legible
 * face, each with a real italic, bold, bold italic and small capitals, in Latin and Cyrillic.
 * They are bundled, built by fonts/build.py, so they work offline.
 */
enum class Face(
    @StringRes val label: Int,
    @FontRes val regular: Int,
    @FontRes val italic: Int,
    @FontRes val bold: Int,
    @FontRes val boldItalic: Int,
    /** The system family that draws what the face has no glyphs for, such as Chinese or Arabic. */
    val fallback: String,
) {
    LITERATA(R.string.face_literata, R.font.literata_regular, R.font.literata_italic, R.font.literata_bold, R.font.literata_bold_italic, SERIF),
    FIRA_SANS(R.string.face_fira_sans, R.font.firasans_regular, R.font.firasans_italic, R.font.firasans_bold, R.font.firasans_bold_italic, SANS),

    /** Its Greek comes from the system's sans-serif. */
    ANDIKA(R.string.face_andika, R.font.andika_regular, R.font.andika_italic, R.font.andika_bold, R.font.andika_bold_italic, SANS),
    ;

    companion object {
        /** The face a reader starts with. */
        val DEFAULT = LITERATA
    }
}

private const val SERIF = "serif"
private const val SANS = "sans-serif"

/**
 * [face] ready to draw with: its four styles as one family, so the text system picks the real
 * italic and bold for emphasis, and the size that makes its lowercase as tall as the default face's.
 */
class FaceFonts(val face: Face, val family: Typeface, val sizeScale: Float) {
    /** Compose [FontFamily] wrapper created once per face so every list row and sheet shares it. */
    val composeFamily: ComposeFontFamily by lazy { ComposeFontFamily(family) }
}

/** Loads each face once, from any thread. */
class Fonts(private val resources: Resources) {
    private val loaded = ConcurrentHashMap<Face, FaceFonts>()

    fun of(face: Face): FaceFonts = loaded.getOrPut(face) {
        val family = family(face)
        val reference = if (face == Face.DEFAULT) family else of(Face.DEFAULT).family
        FaceFonts(face, family, xHeight(reference) / xHeight(family))
    }

    private fun family(face: Face): Typeface {
        val fonts = FontFamily.Builder(font(face.regular, FontStyle.FONT_WEIGHT_NORMAL, italic = false))
            .addFont(font(face.italic, FontStyle.FONT_WEIGHT_NORMAL, italic = true))
            .addFont(font(face.bold, FontStyle.FONT_WEIGHT_BOLD, italic = false))
            .addFont(font(face.boldItalic, FontStyle.FONT_WEIGHT_BOLD, italic = true))
            .build()
        return Typeface.CustomFallbackBuilder(fonts)
            .setSystemFallback(face.fallback)
            .setStyle(FontStyle(FontStyle.FONT_WEIGHT_NORMAL, FontStyle.FONT_SLANT_UPRIGHT))
            .build()
    }

    private fun font(@FontRes id: Int, weight: Int, italic: Boolean) = Font.Builder(resources, id)
        .setWeight(weight)
        .setSlant(if (italic) FontStyle.FONT_SLANT_ITALIC else FontStyle.FONT_SLANT_UPRIGHT)
        .build()

    /** How tall the face's lowercase is, as a share of its size. */
    private fun xHeight(typeface: Typeface): Float {
        val paint = Paint().apply {
            this.typeface = typeface
            textSize = MEASURE_SIZE
        }
        val bounds = Rect()
        paint.getTextBounds("x", 0, 1, bounds)
        return bounds.height() / MEASURE_SIZE
    }

    private companion object {
        const val MEASURE_SIZE = 1000f
    }
}
