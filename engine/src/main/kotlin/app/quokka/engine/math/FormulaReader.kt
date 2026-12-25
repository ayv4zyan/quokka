package app.quokka.engine.math

import app.quokka.engine.model.InlineFormula
import app.quokka.engine.model.MathNode
import app.quokka.engine.model.MathOperator
import app.quokka.engine.model.MathRow
import app.quokka.engine.model.MathSpace
import app.quokka.engine.model.MathStyled
import app.quokka.engine.model.Span
import app.quokka.engine.model.StyledText
import app.quokka.engine.model.core
import org.jsoup.nodes.Element

/** A formula from the book: what is drawn, how it reads on one line, and how the book says it in words. */
internal class ReadFormula(val content: MathNode, val text: String, val spoken: String?) {
    /** The formula as text with [InlineFormula] spans, in parts a line may break between when [breakable]. */
    fun inline(breakable: Boolean): StyledText {
        // The book's own words for the formula are for all of it, so it stays whole.
        val parts = if (breakable && spoken == null) FormulaReader.parts(content) else listOf(content)
        val out = StringBuilder()
        val spans = mutableListOf<Span>()
        for (part in parts) {
            val line = LinearMath.of(part)
            if (line.isEmpty()) continue
            if (out.isNotEmpty()) out.append(' ')
            spans += Span(out.length, out.length + line.length, InlineFormula(FormulaReader.trimmed(part), spoken))
            out.append(line)
        }
        return StyledText(out.toString(), spans)
    }
}

internal object FormulaReader {
    /** Reads a math element; null when it holds nothing to show. */
    fun read(math: Element): ReadFormula? {
        val content = MathParser.parse(math)
        val text = LinearMath.of(content)
        if (text.isEmpty()) return null
        val spoken = math.attr("alttext").trim().takeIf { alt -> alt.isNotEmpty() && alt.none { it in TEX } && ' ' in alt && alt != text && !NO_WORDS.containsMatchIn(alt) }
        return ReadFormula(content, text, spoken)
    }

    /**
     * [content] cut where running text may end a line: after a relation, an operator between two
     * terms or a comma, and never inside a fence that grows with what it holds.
     */
    fun parts(content: MathNode): List<MathNode> {
        if (content is MathStyled) return parts(content.content).map { content.copy(content = it) }
        if (content !is MathRow) return listOf(content)
        val children = content.children
        val parts = mutableListOf<MathNode>()
        var part = mutableListOf<MathNode>()
        var depth = 0
        for ((i, child) in children.withIndex()) {
            part += child
            val fence = child.core?.takeIf { it.stretchy }?.text.orEmpty()
            if (fence.isNotEmpty()) {
                if (fence in Operators.BARS) return listOf(content)
                if (fence in Operators.OPENING) depth++
                if (fence in Operators.CLOSING) depth--
                if (depth < 0) return listOf(content)
            }
            // The room before an operator between two terms becomes a space too, so a justified line opens both alike.
            val next = children.getOrNull(i + 1)
            if (child is MathSpace && child.soft && depth == 0 && part.size > 1 && next is MathOperator && next.joins && (children.getOrNull(i + 2) as? MathSpace)?.soft == true && i + 3 < children.size) {
                part.removeAt(part.size - 1)
                parts += part.singleOrNull() ?: MathRow(part)
                part = mutableListOf()
            }
            // The room after an operator between two terms becomes the space the line may break at.
            val operator = children.getOrNull(i - 1)
            val between = part.size > 1 && child is MathSpace && child.soft && operator is MathOperator && operator.joins &&
                (operator.text in SEPARATORS || (children.getOrNull(i - 2) as? MathSpace)?.soft == true)
            if (between && depth == 0 && i < children.size - 1) {
                part.removeAt(part.size - 1)
                parts += part.singleOrNull() ?: MathRow(part)
                part = mutableListOf()
            }
        }
        if (depth != 0) return listOf(content)
        parts += if (part.size == 1) part.single() else MathRow(part)
        return parts
    }

    private val MathOperator.joins get() = !large && !movableLimits && text != Operators.APPLY

    /** [part] without the room operators at its ends take, which the text around it makes. */
    fun trimmed(part: MathNode): MathNode = when (part) {
        is MathStyled -> part.copy(content = trimmed(part.content))
        is MathRow -> part.children.dropWhile { it is MathSpace && it.soft }.dropLastWhile { it is MathSpace && it.soft }.let { it.singleOrNull() ?: MathRow(it) }
        else -> part
    }

    /** What gives an alternative text away as TeX, which nobody reads aloud. */
    private const val TEX = "\\^_{}$"

    /** What tools write when nobody described the formula: "Alternative text not available". */
    private val NO_WORDS = Regex("\\b(alt|alternate|alternative) text\\b|\\bnot available\\b|\\bno description\\b", RegexOption.IGNORE_CASE)
    private const val SEPARATORS = ",;"
}
