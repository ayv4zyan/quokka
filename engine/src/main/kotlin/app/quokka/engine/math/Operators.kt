package app.quokka.engine.math

/** Where an operator stands among its neighbours: the minus of "−x" is a prefix, of "a − b" infix. */
internal enum class Form { PREFIX, INFIX, POSTFIX }

/** How an operator is set, unless the book says otherwise: the room around it, in em, and whether it grows. */
internal data class OperatorStyle(
    val left: Float = 0f,
    val right: Float = 0f,
    val stretchy: Boolean = false,
    val large: Boolean = false,
    val movableLimits: Boolean = false,
    val accent: Boolean = false,
)

/** The operators of mathematics by the class TeX and MathML give them, which decides the room they take. */
internal object Operators {
    const val THIN = 0.167f
    const val MEDIUM = 0.222f
    const val THICK = 0.278f

    const val APPLY = "\u2061"
    private val invisible = setOf(APPLY, "\u2062", "\u2063", "\u2064", "\u200B", "")

    const val OPENING = "([{\u27E8\u2329\u3008\u230A\u2308\u27E6\u27EA"
    const val CLOSING = ")]}\u27E9\u232A\u3009\u230B\u2309\u27E7\u27EB"
    const val BARS = "|\u2016\u2223\u2225\u2758"

    private const val BINARY = "+-\u2212\u00B1\u2213\u00D7\u00F7\u22C5\u00B7\u2217*\u2218\u2022\u2229\u222A\u2227\u2228\u2293\u2294\u2295\u2296\u2297\u2298\u2299" +
        "\u2216\u228E\u2020\u2021\u22C6\u22C4\u2240\u2A2F\u2A3F\u22CA\u22C9\u25B3\u25BD"
    private const val RELATIONS = "=<>:\u221D\u2237\u22A5\u2020\u22EE\u22C8"
    /** Operators between two terms that are signs before one: "a − b", "−b". Any other operator keeps its room wherever it stands. */
    const val SIGNS = "+-*\u2212\u00B1\u2213\u2217"
    private const val SEPARATORS = ",;"

    /** Marks set over or under a letter or a whole expression. */
    private const val ACCENTS = "^\u02C6\u0302~\u02DC\u0303\u00AF\u203E\u0304\u0305\u02C9_\u0332\u02D9\u0307\u00A8\u0308\u20DB\u20DC\u02C7\u030C\u02D8\u0306\u00B4\u02CA\u0301`\u02CB\u0300" +
        "\u02DA\u030A\u20D7\u20D6\u23DE\u23DF\uFE37\uFE38\u23DC\u23DD\u23B4\u23B5\u2190\u2192\u2194\u21C0\u21BC\u0333."

    /** Functions whose limits go under them in a formula of its own. */
    private val limitFunctions = setOf("lim", "max", "min", "sup", "inf", "det", "gcd", "Pr", "lim sup", "lim inf", "limsup", "liminf", "arg max", "arg min", "argmax", "argmin")

    /** Whether a term must follow [operator], so a sign after it is that term's own. */
    fun awaits(operator: String) = operator.isNotEmpty() && operator in OPENING || of(operator, Form.INFIX).right > 0

    fun isInvisible(text: String) = text in invisible

    fun isAccent(text: String) = text.length == 1 && text[0] in ACCENTS

    fun of(text: String, form: Form): OperatorStyle {
        if (isInvisible(text)) return OperatorStyle()
        if (text in limitFunctions) return OperatorStyle(right = THIN, movableLimits = true)
        val c = text.codePointAt(0)
        if (Character.charCount(c) < text.length) return when {
            text.all { it.isLetter() || it == ' ' } -> if (form == Form.INFIX) OperatorStyle(MEDIUM, MEDIUM) else OperatorStyle(right = THIN)
            form == Form.INFIX && text.none { it.isLetterOrDigit() || it == '.' || it in PRIMES } -> OperatorStyle(THICK, THICK)
            else -> OperatorStyle()
        }
        val char = c.toChar().takeIf { c <= 0xFFFF } ?: return OperatorStyle()
        return when {
            char in OPENING || char in CLOSING || char in BARS -> when {
                char in "\u2223\u2225" && form == Form.INFIX -> OperatorStyle(THICK, THICK)
                else -> OperatorStyle(stretchy = true)
            }
            isIntegral(c) -> OperatorStyle(right = THIN, large = true)
            isLargeOperator(c) -> OperatorStyle(right = THIN, large = true, movableLimits = true)
            char in SEPARATORS -> OperatorStyle(right = THIN)
            isArrow(c) -> OperatorStyle(THICK, THICK, stretchy = true, accent = isAccent(text))
            char in SIGNS && form != Form.INFIX -> OperatorStyle()
            char in BINARY -> OperatorStyle(MEDIUM, MEDIUM)
            isRelation(c) -> OperatorStyle(THICK, THICK)
            isAccent(text) -> OperatorStyle(stretchy = char != '.', accent = true)
            else -> OperatorStyle()
        }
    }

    fun isIntegral(c: Int) = c in 0x222B..0x2233 || c in 0x2A0B..0x2A1C

    private fun isLargeOperator(c: Int) = c in 0x220F..0x2211 || c in 0x22C0..0x22C3 || c in 0x2A00..0x2A0A

    fun isArrow(c: Int) = c in 0x2190..0x21FF || c in 0x27F0..0x27FF || c in 0x2900..0x297F

    private fun isRelation(c: Int) = c.toChar() in RELATIONS || c in 0x2208..0x220D || c in 0x2234..0x2237 || c in 0x2239..0x228B ||
        c in 0x228F..0x2292 || c in 0x22A2..0x22B8 || c in 0x22CD..0x22CD || c in 0x22D0..0x22ED || c in 0x2A66..0x2AFF

    private const val PRIMES = "'\u2032\u2033\u2034\u2057"
}
