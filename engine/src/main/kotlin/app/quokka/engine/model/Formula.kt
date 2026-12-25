package app.quokka.engine.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** A formula on its own line. */
@Serializable
@SerialName("formula")
data class Formula(
    val content: MathNode,
    /** The formula written on one line ("x² + 1"), which is what is searched and copied. */
    val text: String,
    /** How the book says the formula in words, when it does. */
    val spoken: String? = null,
    override val nesting: Nesting = Nesting.NONE,
) : Block {
    override fun plainText() = text
}

/**
 * A formula, or a part of a long one that a line may end after, inside a line of text. It covers
 * the formula written on one line, which is what is searched and copied; [content] is what is drawn.
 */
@Serializable
@SerialName("inline-formula")
data class InlineFormula(val content: MathNode, val spoken: String? = null) : SpanStyle

/**
 * What a formula is made of, with everything that decides how it is read already worked out: which
 * operators grow, how much room each takes. Lengths are in em of the text the part is set in.
 */
@Serializable
sealed interface MathNode

/** Letters, digits or words. [text] never has spaces at its ends, except in the book's own prose ("if "). */
@Serializable
@SerialName("math-text")
data class MathText(val text: String, val italic: Boolean = false, val bold: Boolean = false) : MathNode

@Serializable
@SerialName("math-operator")
data class MathOperator(
    val text: String,
    /** Grows with what it stands beside, over or under: fences, arrows, braces, wide hats. */
    val stretchy: Boolean = false,
    /** Drawn large in a formula on its own line: sums, products and integrals. */
    val large: Boolean = false,
    /** In running text, its limits are set beside it like scripts. */
    val movableLimits: Boolean = false,
    val minSize: Float? = null,
    val maxSize: Float? = null,
) : MathNode

/** Empty room; [soft] when it is the room around an operator, which small scripts set tighter. */
@Serializable
@SerialName("math-space")
data class MathSpace(val width: Float, val soft: Boolean = false) : MathNode

@Serializable
@SerialName("math-row")
data class MathRow(val children: List<MathNode>) : MathNode

@Serializable
@SerialName("math-fraction")
data class MathFraction(
    val numerator: MathNode,
    val denominator: MathNode,
    /** Width of the bar compared to an ordinary one; 0 for none, as in a binomial. */
    val bar: Float = 1f,
) : MathNode

@Serializable
@SerialName("math-root")
data class MathRoot(val radicand: MathNode, val index: MathNode? = null) : MathNode

@Serializable
@SerialName("math-scripts")
data class MathScripts(val base: MathNode, val sub: MathNode? = null, val sup: MathNode? = null) : MathNode

/** Something right under or over [base]: limits, accents, braces, labels on arrows. */
@Serializable
@SerialName("math-limits")
data class MathLimits(
    val base: MathNode,
    val under: MathNode? = null,
    val over: MathNode? = null,
    val accentUnder: Boolean = false,
    val accentOver: Boolean = false,
) : MathNode

@Serializable
@SerialName("math-table")
data class MathTable(
    val rows: List<List<MathCell>>,
    /** Whether a line is drawn after each column and after each row. */
    val columnLines: List<Boolean> = emptyList(),
    val rowLines: List<Boolean> = emptyList(),
    val frame: Boolean = false,
    /** Room after each column, the last value repeating. */
    val columnGaps: List<Float> = listOf(0.8f),
) : MathNode

@Serializable
data class MathCell(val content: MathNode, val align: Align = Align.CENTER, val columnSpan: Int = 1, val rowSpan: Int = 1)

@Serializable
@SerialName("math-enclosed")
data class MathEnclosed(val content: MathNode, val marks: List<Enclosure>) : MathNode

@Serializable
enum class Enclosure { LEFT, RIGHT, TOP, BOTTOM, CIRCLE, ROUNDED, UP_STRIKE, DOWN_STRIKE, HORIZONTAL_STRIKE, VERTICAL_STRIKE, LONG_DIVISION }

/** Takes the room of [content] without showing it. */
@Serializable
@SerialName("math-phantom")
data class MathPhantom(val content: MathNode) : MathNode

/** [content] in a box of another size, moved [shift] right and [raise] up in it. */
@Serializable
@SerialName("math-padded")
data class MathPadded(
    val content: MathNode,
    val width: MathLength? = null,
    val height: MathLength? = null,
    val depth: MathLength? = null,
    val shift: MathLength? = null,
    val raise: MathLength? = null,
) : MathNode

/** A length made of em and shares of the content's own measures. */
@Serializable
data class MathLength(val em: Float = 0f, val ofWidth: Float = 0f, val ofHeight: Float = 0f, val ofDepth: Float = 0f)

/** [content] set as on its own line or as in running text ([display]), or in smaller letters ([level] steps, added when [relative]). */
@Serializable
@SerialName("math-styled")
data class MathStyled(val content: MathNode, val display: Boolean? = null, val level: Int? = null, val relative: Boolean = false) : MathNode

/** The operator at the heart of this part, which its scripts and limits belong to: the sum in "sum from 1 to n". */
val MathNode.core: MathOperator?
    get() = when (this) {
        is MathOperator -> this
        is MathScripts -> base.core
        is MathLimits -> base.core
        is MathStyled -> content.core
        is MathRow -> children.singleOrNull { it !is MathSpace }?.core
        else -> null
    }
