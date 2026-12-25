package app.quokka.engine.math

import app.quokka.engine.epub.attrLocal
import app.quokka.engine.epub.localName
import app.quokka.engine.model.Align
import app.quokka.engine.model.Enclosure
import app.quokka.engine.model.MathCell
import app.quokka.engine.model.MathEnclosed
import app.quokka.engine.model.MathFraction
import app.quokka.engine.model.MathLength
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
import app.quokka.engine.model.core
import org.jsoup.nodes.Element

/**
 * Reads MathML into [MathNode]s. Like the rest of the converter it forgives: an element it doesn't
 * know reads as a row of what it holds, and a missing part of a fraction or a script as nothing.
 */
internal object MathParser {
    private val EMPTY = MathRow(emptyList())

    /** What a part inherits from the elements around it. */
    private class Scope(val variant: String?, val depth: Int)

    fun parse(math: Element): MathNode = row(math.children(), Scope(math.attrLocal("mathvariant"), 0))

    private fun parse(element: Element, scope: Scope, form: Form = Form.INFIX): MathNode {
        // Nothing a person wrote nests this deep; a damaged or hostile file must not exhaust the stack.
        if (scope.depth >= MAX_DEPTH) return MathText(element.text().trim())
        val inner = Scope(element.attrLocal("mathvariant") ?: scope.variant, scope.depth + 1)
        val children = element.children()
        fun child(index: Int, form: Form = Form.INFIX) = children.getOrNull(index)?.let { parse(it, inner, form) } ?: EMPTY
        fun present(index: Int) = children.getOrNull(index)?.takeIf { it.localName != "none" && it.localName != "mprescripts" }
            ?.let { parse(it, inner) }?.takeIf { it != EMPTY }
        return when (element.localName) {
            "mi" -> tokenText(element).let { text ->
                val letter = text.codePointCount(0, text.length) == 1 && Character.isLetter(text.codePointAt(0))
                styledText(text, inner.variant ?: if (letter) "italic" else "normal")
            }
            "mn" -> styledText(tokenText(element).replace('-', '\u2212'), inner.variant)
            "mtext" -> styledText(proseText(element), inner.variant)
            "ms" -> styledText((element.attrLocal("lquote") ?: "\"") + tokenText(element) + (element.attrLocal("rquote") ?: "\""), inner.variant)
            "mglyph" -> MathText(element.attr("alt").trim())
            "mo" -> operator(element, form)
            "mspace" -> MathSpace(length(element.attrLocal("width"))?.em ?: 0f)
            "mfrac" -> fraction(element, child(0), child(1))
            "msqrt" -> MathRoot(row(children, inner))
            "mroot" -> MathRoot(child(0), present(1))
            "msub" -> MathScripts(child(0, form), sub = present(1))
            "msup" -> MathScripts(child(0, form), sup = present(1))
            "msubsup" -> MathScripts(child(0, form), present(1), present(2))
            "mmultiscripts" -> multiscripts(children, inner, form)
            "munder" -> limits(element, child(0, form), present(1), null)
            "mover" -> limits(element, child(0, form), null, present(1))
            "munderover" -> limits(element, child(0, form), present(1), present(2))
            "mtable" -> table(element, inner)
            "mfenced" -> fenced(element, inner)
            "mstyle" -> styled(element, row(children, inner, form))
            "mpadded" -> padded(element, row(children, inner))
            "mphantom" -> MathPhantom(row(children, inner))
            "menclose" -> enclosed(element, row(children, inner))
            // The first child is what is shown; annotations say the same in another notation.
            "semantics" -> children.firstOrNull { !it.localName.startsWith("annotation") }?.let { parse(it, inner, form) }
                ?: children.firstOrNull { it.attr("encoding") in PRESENTATION }?.let { row(it.children(), inner) } ?: EMPTY
            "maction" -> child((element.attr("selection").toIntOrNull() ?: 1).coerceIn(1, maxOf(1, children.size)) - 1, form)
            "annotation", "annotation-xml", "maligngroup", "malignmark", "none", "mprescripts" -> EMPTY
            else -> if (children.isEmpty()) styledText(tokenText(element), inner.variant) else row(children, inner, form)
        }
    }

    // region Rows and operators

    /**
     * The parts of [elements] side by side, with the room each operator takes around it. [form] is
     * the row's own place in the row around it, which an operator alone in it keeps.
     */
    private fun row(elements: List<Element>, scope: Scope, form: Form = Form.INFIX): MathNode {
        val shown = elements.filter { it.localName !in SPACE_LIKE }
        val children = mutableListOf<MathNode>()
        for (element in elements) {
            val place = when {
                shown.size <= 1 -> form
                element === shown.first() -> Form.PREFIX
                element === shown.last() -> Form.POSTFIX
                else -> Form.INFIX
            }
            val node = parse(element, scope, place)
            if (node == EMPTY) continue
            val operator = if (shown.size > 1) coreElement(element) else null
            if (operator == null) {
                children += node
                continue
            }
            val previous = children.lastOrNull { it !is MathSpace }?.core?.text
            val text = tokenText(operator)
            val actual = formOf(operator) ?: when {
                // A sign after another operator or an opening fence belongs to what follows it: "a = −b".
                place == Form.INFIX && text in Operators.SIGNS && previous != null && Operators.awaits(previous) -> Form.PREFIX
                else -> place
            }
            val style = Operators.of(text, actual)
            space(operator.attrLocal("lspace"), style.left)?.let(children::add)
            children += node
            // "sin x" keeps its words apart; "sin(x)" needs nothing.
            val applied = text == Operators.APPLY && shown.getOrNull(shown.indexOf(element) + 1)?.let { it.localName != "mfenced" && coreElement(it)?.let(::tokenText).orEmpty().let { next -> next.isEmpty() || next !in Operators.OPENING } } == true
            space(operator.attrLocal("rspace"), if (applied) Operators.THIN else style.right)?.let(children::add)
        }
        return children.singleOrNull() ?: if (children.isEmpty()) EMPTY else MathRow(children)
    }

    private fun space(declared: String?, usual: Float): MathSpace? =
        (length(declared)?.em ?: usual).takeIf { it != 0f }?.let { MathSpace(it, soft = true) }

    /** The operator element that [element] is, or is scripts, limits or a style around. */
    private fun coreElement(element: Element): Element? {
        var current = element
        while (true) {
            current = when (current.localName) {
                "mo" -> return current
                "msub", "msup", "msubsup", "munder", "mover", "munderover", "mmultiscripts" -> current.children().firstOrNull() ?: return null
                "mstyle", "mrow", "semantics" -> current.children().singleOrNull { it.localName !in SPACE_LIKE && !it.localName.startsWith("annotation") } ?: return null
                else -> return null
            }
        }
    }

    private fun formOf(element: Element) = when (element.attrLocal("form")?.trim()) {
        "prefix" -> Form.PREFIX
        "infix" -> Form.INFIX
        "postfix" -> Form.POSTFIX
        else -> null
    }

    private fun operator(element: Element, form: Form): MathOperator {
        val text = tokenText(element)
        val style = Operators.of(text, formOf(element) ?: form)
        return MathOperator(
            // Hyphens and asterisks are how keyboards write the minus and the operator.
            text = if (text == "-") "\u2212" else if (Operators.isInvisible(text) && text != Operators.APPLY) "" else text,
            stretchy = flag(element, "stretchy") ?: style.stretchy,
            large = flag(element, "largeop") ?: style.large,
            movableLimits = flag(element, "movablelimits") ?: style.movableLimits,
            minSize = size(element.attrLocal("minsize")),
            maxSize = size(element.attrLocal("maxsize")),
        )
    }

    private fun flag(element: Element, name: String): Boolean? = when (element.attrLocal(name)?.trim()?.lowercase()) {
        "true" -> true
        "false" -> false
        else -> null
    }

    /** A fence's size in em; a bare number or a percentage is a multiple of its ordinary height, about 1 em. */
    private fun size(value: String?): Float? = value?.trim()?.let { it.toFloatOrNull() ?: it.removeSuffix("%").toFloatOrNull()?.div(100) ?: length(it)?.em }?.takeIf { it > 0 }

    private fun fenced(element: Element, scope: Scope): MathNode {
        val open = element.attrLocal("open")?.trim() ?: "("
        val close = element.attrLocal("close")?.trim() ?: ")"
        val separators = (element.attrLocal("separators") ?: ",").filterNot { it.isWhitespace() }
        val children = mutableListOf<MathNode>()
        if (open.isNotEmpty()) children += MathOperator(open, stretchy = true)
        element.children().forEachIndexed { i, child ->
            if (i > 0 && separators.isNotEmpty()) {
                val separator = separators[minOf(i - 1, separators.length - 1)].toString()
                children += MathOperator(separator, stretchy = separator in Operators.BARS)
                Operators.of(separator, Form.INFIX).right.takeIf { it > 0 }?.let { children += MathSpace(it, soft = true) }
            }
            children += parse(child, scope)
        }
        if (close.isNotEmpty()) children += MathOperator(close, stretchy = true)
        return MathRow(children)
    }

    // endregion

    // region Text

    private fun tokenText(element: Element) = element.wholeText().replace(WHITESPACE, " ").trim()

    /** Prose keeps one space at its ends, since "if " is written with it. */
    private fun proseText(element: Element) = element.wholeText().replace(WHITESPACE, " ").let { if (it.isBlank() && it.isNotEmpty()) " " else it }

    private fun styledText(text: String, variant: String?): MathNode {
        if (text.isEmpty()) return EMPTY
        val name = variant?.trim()?.lowercase().orEmpty()
        val letters = when {
            "double-struck" in name -> letters(text, 0x1D538, 0x1D552, 0x1D7D8, DOUBLE_STRUCK)
            "script" in name -> letters(text, 0x1D49C, 0x1D4B6, null, SCRIPT)
            "fraktur" in name -> letters(text, 0x1D504, 0x1D51E, null, FRAKTUR)
            "monospace" in name -> letters(text, 0x1D670, 0x1D68A, 0x1D7F6, emptyMap())
            else -> text
        }
        return MathText(letters, italic = "italic" in name && letters.any { it.isLetter() }, bold = "bold" in name)
    }

    /** [text] in the letters Unicode has for an alphabet, whose capitals start at [upper]; [exceptions] were in Unicode before the rest. */
    private fun letters(text: String, upper: Int, lower: Int, digits: Int?, exceptions: Map<Char, Char>) = buildString {
        for (c in text) when {
            c in exceptions -> append(exceptions.getValue(c))
            c in 'A'..'Z' -> appendCodePoint(upper + (c - 'A'))
            c in 'a'..'z' -> appendCodePoint(lower + (c - 'a'))
            c in '0'..'9' && digits != null -> appendCodePoint(digits + (c - '0'))
            else -> append(c)
        }
    }

    // endregion

    // region Structures

    private fun fraction(element: Element, numerator: MathNode, denominator: MathNode): MathNode {
        if (flag(element, "bevelled") == true) return MathRow(listOf(numerator, MathOperator("/", stretchy = true), denominator))
        val thickness = element.attrLocal("linethickness")?.trim()?.lowercase()
        val bar = when (thickness) {
            null, "", "medium" -> 1f
            "thin" -> 0.6f
            "thick" -> 2f
            else -> thickness.toFloatOrNull() ?: thickness.removeSuffix("%").toFloatOrNull()?.div(100) ?: length(thickness)?.em?.div(ORDINARY_BAR) ?: 1f
        }
        return MathFraction(numerator, denominator, bar.coerceIn(0f, 6f))
    }

    private fun limits(element: Element, base: MathNode, under: MathNode?, over: MathNode?) = MathLimits(
        base, under, over,
        accentUnder = flag(element, "accentunder") ?: isAccent(under),
        accentOver = flag(element, "accent") ?: isAccent(over),
    )

    private fun isAccent(mark: MathNode?) = (mark as? MathOperator)?.let { Operators.isAccent(it.text) } ?: false

    /** Scripts on both sides: those before the base hang on nothing in front of it. */
    private fun multiscripts(children: List<Element>, scope: Scope, form: Form): MathNode {
        val base = children.firstOrNull()?.let { parse(it, scope, form) } ?: EMPTY
        val before = children.indexOfFirst { it.localName == "mprescripts" }.let { if (it < 0) children.size else it }
        fun pairs(elements: List<Element>) = elements.chunked(2).map { pair ->
            fun part(index: Int) = pair.getOrNull(index)?.takeIf { it.localName != "none" }?.let { parse(it, scope) }?.takeIf { it != EMPTY }
            part(0) to part(1)
        }.filter { it.first != null || it.second != null }
        val after = pairs(children.subList(minOf(1, before), before)).fold(base) { inner, (sub, sup) -> MathScripts(inner, sub, sup) }
        val leading = pairs(children.drop(before + 1)).map { (sub, sup) -> MathScripts(EMPTY, sub, sup) }
        return if (leading.isEmpty()) after else MathRow(leading + after)
    }

    private fun table(element: Element, scope: Scope): MathNode {
        val rows = element.children().filter { it.localName == "mtr" || it.localName == "mlabeledtr" }
        fun words(from: Element, name: String) = from.attrLocal(name)?.trim()?.lowercase()?.split(WHITESPACE)?.filter { it.isNotEmpty() }.orEmpty()
        fun align(value: String?) = when (value) {
            "left" -> Align.START
            "right" -> Align.END
            "center" -> Align.CENTER
            else -> null
        }
        val tableAligns = words(element, "columnalign")
        val written = rows.map { row ->
            val rowAligns = words(row, "columnalign").ifEmpty { tableAligns }
            val elements = row.children().filter { it.localName == "mtd" }
            // An equation's number is written before its row and stands after it.
            val ordered = if (row.localName == "mlabeledtr") elements.drop(1) + elements.take(1) else elements
            ordered.mapIndexed { column, cell ->
                MathCell(
                    content = row(cell.children(), Scope(cell.attrLocal("mathvariant") ?: scope.variant, scope.depth + 1)),
                    align = align(cell.attrLocal("columnalign")?.trim()?.lowercase()) ?: align(rowAligns.getOrNull(column) ?: rowAligns.lastOrNull()) ?: Align.CENTER,
                    columnSpan = (cell.attrLocal("columnspan") ?: cell.attrLocal("colspan"))?.trim()?.toIntOrNull()?.coerceIn(1, 100) ?: 1,
                    rowSpan = cell.attrLocal("rowspan")?.trim()?.toIntOrNull()?.coerceIn(1, 100) ?: 1,
                )
            }
        }
        // Converters pad every row with empty cells, which would push a formula off its center.
        val spanned = written.any { row -> row.any { it.columnSpan > 1 || it.rowSpan > 1 } }
        val filled = if (spanned) Int.MAX_VALUE else written.maxOfOrNull { row -> row.indexOfLast { it.content != EMPTY && it.content !is MathSpace } + 1 } ?: 0
        val cells = written.map { it.take(filled) }
        if (cells.all { it.isEmpty() }) return EMPTY
        val columns = cells.maxOf { row -> row.sumOf { it.columnSpan } }
        fun lines(name: String, count: Int): List<Boolean> {
            val values = words(element, name)
            if (values.all { it == "none" }) return emptyList()
            return List(count) { (values.getOrNull(it) ?: values.last()) != "none" }
        }
        val gaps = words(element, "columnspacing").mapNotNull { length(it)?.em }
        return MathTable(
            rows = cells,
            columnLines = lines("columnlines", columns - 1),
            rowLines = lines("rowlines", cells.size - 1),
            frame = element.attrLocal("frame")?.trim()?.lowercase().let { it == "solid" || it == "dashed" },
            columnGaps = gaps.map { it.coerceIn(0f, 3f) }.ifEmpty { listOf(0.8f) },
        ).let { if (flag(element, "displaystyle") == true) MathStyled(it, display = true) else it }
    }

    private fun styled(element: Element, content: MathNode): MathNode {
        val display = flag(element, "displaystyle")
        val level = element.attrLocal("scriptlevel")?.trim()
        val steps = level?.removePrefix("+")?.toIntOrNull()?.coerceIn(-3, 3)
        if (display == null && steps == null || content == EMPTY) return content
        return MathStyled(content, display, steps, relative = steps != null && (level.startsWith("+") || level.startsWith("-")))
    }

    private fun enclosed(element: Element, content: MathNode): MathNode {
        val notations = element.attrLocal("notation")?.trim()?.lowercase()?.split(WHITESPACE)?.filter { it.isNotEmpty() } ?: listOf("longdiv")
        if ("radical" in notations) return MathRoot(content)
        val marks = notations.flatMap { NOTATIONS[it].orEmpty() }.distinct()
        return if (marks.isEmpty()) content else MathEnclosed(content, marks)
    }

    private fun padded(element: Element, content: MathNode): MathNode {
        val width = length(element.attrLocal("width"), MathLength(ofWidth = 1f))
        val height = length(element.attrLocal("height"), MathLength(ofHeight = 1f))
        val depth = length(element.attrLocal("depth"), MathLength(ofDepth = 1f))
        val shift = length(element.attrLocal("lspace"))
        val raise = length(element.attrLocal("voffset"))
        if (width == null && height == null && depth == null && shift == null && raise == null) return content
        return MathPadded(content, width, height, depth, shift, raise)
    }

    // endregion

    /** A MathML length; one with a sign before it changes [own], the measure it is for, when there is one. */
    private fun length(value: String?, own: MathLength? = null): MathLength? {
        val text = value?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
        NAMED_SPACES[text.removePrefix("negative")]?.let { return MathLength(em = if (text.startsWith("negative")) -it else it) }
        val (number, unit) = LENGTH.matchEntire(text)?.destructured ?: return null
        val amount = number.replace(" ", "").toFloatOrNull()?.takeIf { it.isFinite() } ?: return null
        val change = own != null && (number.startsWith('+') || number.startsWith('-'))
        val percent = unit.startsWith('%')
        val share = if (percent) amount / 100 else amount
        val length = when (unit.removePrefix("%").trim()) {
            "width" -> MathLength(ofWidth = share)
            "height" -> MathLength(ofHeight = share)
            "depth" -> MathLength(ofDepth = share)
            "" -> if (own != null) own * share else MathLength(em = share)
            "em" -> MathLength(em = amount)
            "ex" -> MathLength(em = amount * 0.45f)
            "px" -> MathLength(em = amount / 16)
            "pt" -> MathLength(em = amount / 12)
            "pc" -> MathLength(em = amount)
            "mu" -> MathLength(em = amount / 18)
            "in" -> MathLength(em = amount * 6)
            "cm" -> MathLength(em = amount * 6 / 2.54f)
            "mm" -> MathLength(em = amount * 0.6f / 2.54f)
            else -> return null
        }
        return if (change) own + length else length
    }

    private operator fun MathLength.times(by: Float) = MathLength(em * by, ofWidth * by, ofHeight * by, ofDepth * by)
    private operator fun MathLength.plus(other: MathLength) =
        MathLength(em + other.em, ofWidth + other.ofWidth, ofHeight + other.ofHeight, ofDepth + other.ofDepth)

    private const val MAX_DEPTH = 100

    /** Width of an ordinary fraction bar, in em. */
    private const val ORDINARY_BAR = 0.06f

    private val WHITESPACE = Regex("[ \\t\\n\\r\\u000C]+")
    private val LENGTH = Regex("([+-]?\\s*(?:[0-9]+\\.?[0-9]*|\\.[0-9]+))\\s*(%?\\s*[a-z]*)")
    private val SPACE_LIKE = setOf("mspace", "maligngroup", "malignmark", "mphantom")
    private val PRESENTATION = setOf("MathML-Presentation", "application/mathml-presentation+xml")

    private val NAMED_SPACES = mapOf(
        "veryverythinmathspace" to 1 / 18f, "verythinmathspace" to 2 / 18f, "thinmathspace" to 3 / 18f, "mediummathspace" to 4 / 18f,
        "thickmathspace" to 5 / 18f, "verythickmathspace" to 6 / 18f, "veryverythickmathspace" to 7 / 18f,
    )

    private val NOTATIONS = mapOf(
        "box" to listOf(Enclosure.LEFT, Enclosure.RIGHT, Enclosure.TOP, Enclosure.BOTTOM),
        "roundedbox" to listOf(Enclosure.ROUNDED),
        "circle" to listOf(Enclosure.CIRCLE),
        "left" to listOf(Enclosure.LEFT),
        "right" to listOf(Enclosure.RIGHT),
        "top" to listOf(Enclosure.TOP),
        "bottom" to listOf(Enclosure.BOTTOM),
        "actuarial" to listOf(Enclosure.TOP, Enclosure.RIGHT),
        "madruwb" to listOf(Enclosure.BOTTOM, Enclosure.RIGHT),
        "updiagonalstrike" to listOf(Enclosure.UP_STRIKE),
        "downdiagonalstrike" to listOf(Enclosure.DOWN_STRIKE),
        "horizontalstrike" to listOf(Enclosure.HORIZONTAL_STRIKE),
        "verticalstrike" to listOf(Enclosure.VERTICAL_STRIKE),
        "longdiv" to listOf(Enclosure.LONG_DIVISION),
    )

    private val DOUBLE_STRUCK = mapOf('C' to '\u2102', 'H' to '\u210D', 'N' to '\u2115', 'P' to '\u2119', 'Q' to '\u211A', 'R' to '\u211D', 'Z' to '\u2124')
    private val SCRIPT = mapOf(
        'B' to '\u212C', 'E' to '\u2130', 'F' to '\u2131', 'H' to '\u210B', 'I' to '\u2110', 'L' to '\u2112', 'M' to '\u2133', 'R' to '\u211B',
        'e' to '\u212F', 'g' to '\u210A', 'o' to '\u2134',
    )
    private val FRAKTUR = mapOf('C' to '\u212D', 'H' to '\u210C', 'I' to '\u2111', 'R' to '\u211C', 'Z' to '\u2128')
}
