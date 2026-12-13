package app.quokka.reader.layout

import kotlin.math.max
import kotlin.math.min

/**
 * How a justified line meets the column's edge, as a typesetter sets it: [perSpace] pixels more
 * (or, when negative, less) in each word space and [letterSpacing] ems between letters.
 *
 * A line that falls short stretches its word spaces first, until a space is [EASY_SPACE] wide, an
 * ordinary word space, or a quarter wider than it is, whichever is wider; then spaces its letters a
 * little, up to [MAX_LETTER_SPACING]; then stretches its word spaces on, until a space is [MAX_SPACE]
 * wide. What all that can't fill stays at the line's end, since a line a
 * little short reads better than one full of holes. On a phone's line of about forty characters that
 * is about one line in a hundred, and nearly always short by a few pixels.
 *
 * A line the breaker fitted by squeezing it shrinks its word spaces first, by up to [EASY_SHRINK] of
 * their width; then draws its letters together a little, up to [MAX_TIGHTENING]; then shrinks its
 * word spaces on, as far as the line needs, which is never more than the line breaker allows: a third.
 */
data class Stretch(val perSpace: Float, val letterSpacing: Float) {
    companion object {
        val NONE = Stretch(0f, 0f)

        /** Word spaces stretch alone until they are this wide, in ems: an ordinary word space, the stretch a reader doesn't see. */
        const val EASY_SPACE = 0.33f

        /** However wide a face's spaces already are, they stretch alone by this share of their width. */
        const val EASY_STRETCH = 0.25f

        /** The widest a word space grows, in ems, whatever the face: wide enough for nearly every line, too narrow to open a hole. */
        const val MAX_SPACE = 0.55f

        /** The most letters are spaced, in ems: enough to take up a line's slack, too little to change how a word looks. */
        const val MAX_LETTER_SPACING = 0.02f

        /** Word spaces shrink alone by up to this share of their own width. */
        const val EASY_SHRINK = 0.15f

        /** The most letters are drawn together, in ems: less than they are spaced, since tight letters hurt more than loose ones. */
        const val MAX_TIGHTENING = 0.01f

        /** The most pixels a word space [space] pixels wide stretches, at [textSize]. */
        fun mostStretch(space: Float, textSize: Float) = max(0f, MAX_SPACE * textSize - space)

        /**
         * The stretch for a line that falls [extra] pixels short of the column (negative: runs past
         * it), with [spaces] word spaces, each [space] pixels wide, and [characters] characters that
         * letter spacing moves, set at [textSize] pixels.
         */
        fun of(extra: Float, spaces: Int, characters: Int, space: Float, textSize: Float): Stretch = when {
            extra > 0f -> {
                val most = mostStretch(space, textSize)
                val easy = min(max(EASY_SPACE * textSize - space, space * EASY_STRETCH), most)
                share(extra, spaces, characters, easy, MAX_LETTER_SPACING * textSize, most, textSize)
            }
            extra < 0f -> share(-extra, spaces, characters, space * EASY_SHRINK, MAX_TIGHTENING * textSize, Float.MAX_VALUE, textSize).let {
                Stretch(0f - it.perSpace, 0f - it.letterSpacing)
            }
            else -> NONE
        }

        /**
         * Shares [amount] pixels between word spaces, up to [easy] each, then between characters, up to
         * [perCharacter] each, then between word spaces again, up to [most] each.
         */
        private fun share(amount: Float, spaces: Int, characters: Int, easy: Float, perCharacter: Float, most: Float, textSize: Float): Stretch {
            val first = if (spaces > 0) min(amount / spaces, easy) else 0f
            var left = amount - first * spaces
            val letters = if (left > 0f && characters > 0) min(left / characters, perCharacter) else 0f
            left -= letters * characters
            val then = if (left > 0f && spaces > 0) min(left / spaces, max(0f, most - first)) else 0f
            return Stretch(first + then, letters / textSize)
        }
    }
}
