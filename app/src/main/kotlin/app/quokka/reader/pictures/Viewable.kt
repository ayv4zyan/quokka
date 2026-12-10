package app.quokka.reader.pictures

import android.graphics.RectF
import app.quokka.reader.layout.Picture

/** What opens fullscreen. */
sealed interface Viewable {
    /** Width over height. */
    val aspect: Float

    /**
     * A picture from the book. The text's copy shows at once and its own pixels as soon as they
     * are decoded; its place in the text stays empty while it is open.
     */
    class Pixels(val picture: Picture) : Viewable {
        override val aspect get() = picture.width.toFloat() / picture.height
    }

    /**
     * A drawing at reading size, such as a table too wide for the text. It stays sharp at any zoom
     * and opens as wide as the screen, from its top.
     */
    class Drawing(val drawing: android.graphics.Picture) : Viewable {
        override val aspect get() = drawing.width.toFloat() / drawing.height
    }
}

/** Something the reader opened: [content], which the text shows at [from] in the window and [alt] describes. */
class OpenPicture(val content: Viewable, val alt: String, val from: RectF)
