package app.quokka.engine.math

import app.quokka.engine.model.MathEnclosed
import app.quokka.engine.model.MathFraction
import app.quokka.engine.model.MathLimits
import app.quokka.engine.model.MathNode
import app.quokka.engine.model.MathOperator
import app.quokka.engine.model.MathPadded
import app.quokka.engine.model.MathPhantom
import app.quokka.engine.model.MathRoot
import app.quokka.engine.model.MathRow
import app.quokka.engine.model.MathScripts
import app.quokka.engine.model.MathSpace
import app.quokka.engine.model.MathStyled
import app.quokka.engine.model.MathTable
import app.quokka.engine.model.MathText

/** Writes a formula on one line, as a person would type it: "x² + 1", "(a + b)/2", "∑_(i = 1)^n i". */
internal object LinearMath {
    fun of(node: MathNode): String = write(node).replace(SPACES, " ").trim()

    private fun write(node: MathNode): String = when (node) {
        is MathText -> node.text
        is MathOperator -> node.text
        is MathSpace -> if (node.width >= WORD_SPACE) " " else ""
        is MathRow -> row(node.children)
        is MathFraction -> if (node.bar == 0f) "${of(node.numerator)} over ${of(node.denominator)}" else "${group(node.numerator)}/${group(node.denominator)}"
        is MathRoot -> root(node)
        is MathScripts -> write(node.base) + script(node.sub, SUBSCRIPTS, "_") + script(node.sup, SUPERSCRIPTS, "^")
        is MathLimits -> limits(node)
        is MathTable -> table(node, matrix = false)
        is MathEnclosed -> write(node.content)
        is MathPhantom -> " "
        is MathPadded -> write(node.content)
        is MathStyled -> write(node.content)
    }

    /** Rows of a matrix, whose entries stand apart, or of formulas lined up at their relations, which read on. */
    private fun table(node: MathTable, matrix: Boolean): String = node.rows.map { row ->
        val cells = row.map { of(it.content) }
        if (matrix) cells.joinToString(", ") else cells.filter { it.isNotEmpty() }.joinToString(" ")
    }.filter { it.isNotEmpty() }.joinToString("; ")

    /** The table that is all there is in this part, whatever is around it. */
    private val MathNode.table: MathTable?
        get() = when (this) {
            is MathTable -> this
            is MathStyled -> content.table
            is MathRow -> children.singleOrNull { it !is MathSpace }?.table
            else -> null
        }

    private fun row(children: List<MathNode>): String {
        val out = StringBuilder()
        var applied = false
        var previous: MathNode? = null
        for (child in children) {
            val fence = (previous as? MathOperator)?.text.orEmpty()
            val part = child.table?.takeIf { fence.isNotEmpty() && (fence in Operators.OPENING || fence in Operators.BARS) }?.let { table(it, matrix = true) } ?: write(child)
            if (part == Operators.APPLY) {
                applied = true
                continue
            }
            if (part.isEmpty()) continue
            // "sin x", but "sin(x)".
            if (applied && part[0] !in Operators.OPENING && part[0] != ' ') out.append(' ')
            // "2 3/4" and "1/2 x", which would say something else without the space.
            else if (out.isNotEmpty() && (child is MathFraction || previous is MathFraction) && out.last().isLetterOrDigit() && part[0].isLetterOrDigit()) out.append(' ')
            applied = false
            if (child !is MathSpace) previous = child
            out.append(part)
        }
        return out.toString()
    }

    private fun root(node: MathRoot): String {
        val radicand = group(node.radicand)
        return when (val index = node.index?.let(::of)) {
            null, "", "2" -> "\u221A$radicand"
            "3" -> "\u221B$radicand"
            "4" -> "\u221C$radicand"
            else -> (raised(index, SUPERSCRIPTS) ?: "($index)") + "\u221A" + radicand
        }
    }

    private fun limits(node: MathLimits): String {
        val base = write(node.base)
        val out = StringBuilder(base)
        val letter = base.isNotEmpty() && base.codePointCount(0, base.length) == 1

        /** A bar runs over every letter it covers; a hat or an arrow stands on the whole, in parentheses. */
        fun cover(mark: Char) {
            val whole = out.toString().trim()
            out.clear()
            if (mark in LINES) {
                whole.codePoints().forEach { c ->
                    out.appendCodePoint(c)
                    if (!Character.isWhitespace(c) && Character.getType(c) != Character.NON_SPACING_MARK.toInt()) out.append(if (mark == '\u0304') '\u0305' else mark)
                }
            } else {
                out.append(if (whole.startsWith('(') && whole == wrap(whole)) whole else "($whole)").append(mark)
            }
        }
        fun mark(part: MathNode?, marked: Boolean, sign: String, combining: Map<String, Char>) {
            if (part == null) return
            val text = of(part)
            // Books call a bar no accent to set it higher, and it says the same.
            val accent = marked || part is MathOperator && combining[text]?.let { it in LINES } == true
            when {
                text.isEmpty() -> Unit
                accent && letter -> combining[text]?.let(out::append)
                accent && base.isNotBlank() && text in combining -> cover(combining.getValue(text))
                // A brace over a whole expression shows what belongs together, which a line of text can't.
                accent || part is MathOperator && Operators.of(part.text, Form.POSTFIX).accent && !Operators.isArrow(part.text.codePointAt(0)) -> Unit
                else -> out.append(sign).append(wrap(text))
            }
        }
        mark(node.under, node.accentUnder, "_", UNDER)
        mark(node.over, node.accentOver, "^", OVER)
        return out.toString()
    }

    /** A script in Unicode's small digits and letters when it has them all, else after [sign]. */
    private fun script(node: MathNode?, small: Map<Char, Char>, sign: String): String {
        val text = node?.let(::of).orEmpty()
        if (text.isEmpty()) return ""
        if (text.all { it in PRIMES }) return text.replace('\'', '\u2032')
        return raised(text, small) ?: (sign + wrap(text))
    }

    private fun raised(text: String, small: Map<Char, Char>): String? {
        val tight = text.replace(" ", "")
        return if (tight.all { it in small }) tight.map { small.getValue(it) }.joinToString("") else null
    }

    private fun group(node: MathNode) = wrap(of(node))

    /** [text] in parentheses, unless it reads as one thing without them. */
    private fun wrap(text: String): String {
        if (text.dropWhile { it in ROOTS }.all { it.isLetterOrDigit() || it == '.' || it == ',' || it in PRIMES || it in SMALL || Character.getType(it) == Character.NON_SPACING_MARK.toInt() || it.isSurrogate() }) return text
        if (text.first() == '(' && text.last() == ')') {
            var depth = 0
            val closes = text.indexOfFirst { c ->
                if (c == '(') depth++ else if (c == ')') depth--
                depth == 0
            }
            if (closes == text.length - 1) return text
        }
        return if (text.codePointCount(0, text.length) == 1) text else "($text)"
    }

    private const val WORD_SPACE = 0.16f
    private const val ROOTS = "\u221A\u221B\u221C"
    private const val PRIMES = "'\u2032\u2033\u2034\u2057"
    private val SPACES = Regex("[ \\u00A0]+")

    private fun pairs(from: String, to: String) = from.toList().zip(to.toList()).toMap()

    private val SUPERSCRIPTS = pairs("0123456789+\u2212=()nit*", "\u2070\u00B9\u00B2\u00B3\u2074\u2075\u2076\u2077\u2078\u2079\u207A\u207B\u207C\u207D\u207E\u207F\u2071\u1D57*")
    private val SUBSCRIPTS = pairs("0123456789+\u2212=()aeoxhklmnpstijruv", "\u2080\u2081\u2082\u2083\u2084\u2085\u2086\u2087\u2088\u2089\u208A\u208B\u208C\u208D\u208E\u2090\u2091\u2092\u2093\u2095\u2096\u2097\u2098\u2099\u209A\u209B\u209C\u1D62\u2C7C\u1D63\u1D64\u1D65")
    private val SMALL = (SUPERSCRIPTS.values + SUBSCRIPTS.values).toSet() - setOf('*')

    /** Marks that join into one line when each letter carries one. */
    private const val LINES = "\u0304\u0332"

    private val OVER = mapOf(
        "^" to '\u0302', "\u02C6" to '\u0302', "\u0302" to '\u0302', "~" to '\u0303', "\u02DC" to '\u0303', "\u0303" to '\u0303', "\u00AF" to '\u0304', "\u203E" to '\u0304',
        "\u02C9" to '\u0304', "_" to '\u0304', "\u0304" to '\u0304', "\u0305" to '\u0304', "\u2192" to '\u20D7', "\u20D7" to '\u20D7', "\u21C0" to '\u20D7', "\u02D9" to '\u0307', "." to '\u0307', "\u0307" to '\u0307',
        "\u00A8" to '\u0308', "\u0308" to '\u0308', "\u02C7" to '\u030C', "\u030C" to '\u030C', "\u02D8" to '\u0306', "\u0306" to '\u0306', "\u00B4" to '\u0301', "\u02CA" to '\u0301', "`" to '\u0300', "\u02CB" to '\u0300',
        "\u02DA" to '\u030A', "\u030A" to '\u030A',
    )
    private val UNDER = mapOf("_" to '\u0332', "\u00AF" to '\u0332', "\u203E" to '\u0332', "\u0332" to '\u0332', "\u02C9" to '\u0332')
}
