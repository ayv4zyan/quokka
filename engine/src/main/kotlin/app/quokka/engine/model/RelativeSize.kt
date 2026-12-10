package app.quokka.engine.model

import kotlinx.serialization.Serializable

/**
 * A picture's size where the book sets it relative to the text around it, in CSS em or ex, as
 * books that draw formulas as pictures do. A missing side follows the picture's own proportions.
 * [lift] is CSS vertical-align: how far the picture's bottom sits above the baseline; negative is below.
 */
@Serializable
data class RelativeSize(val width: Float?, val height: Float?, val lift: Float = 0f, val unit: RelativeUnit)

@Serializable
enum class RelativeUnit { EM, EX }
