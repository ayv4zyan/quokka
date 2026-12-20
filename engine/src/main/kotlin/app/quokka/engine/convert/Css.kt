package app.quokka.engine.convert

import app.quokka.engine.model.RelativeSize
import app.quokka.engine.model.RelativeUnit
import org.jsoup.nodes.Element
import org.jsoup.select.Evaluator
import org.jsoup.select.QueryParser
import org.jsoup.select.Selector

/**
 * Just enough CSS to recover what the publisher's styling *means*: italic, bold, small caps,
 * alignment, hidden content, block versus inline, text size (to spot headings), and the size of
 * pictures set relative to the text. Every other property is ignored on purpose (Principle 4).
 */
internal class StyleSheet(private val rules: List<Rule>) {
    internal data class Rule(val evaluator: Evaluator, val specificity: Int, val order: Int, val declarations: Map<String, String>)

    private class MergedDeclarations(capacity: Int) : LinkedHashMap<String, String>(capacity)

    private val ordered: List<Rule> by lazy { rules.sortedWith(ruleOrder) }

    /** Matches the sheet against a document once, returning each element's declared properties. */
    fun match(root: Element): Map<Element, Map<String, String>> {
        if (ordered.isEmpty()) return emptyMap()
        val result = HashMap<Element, Map<String, String>>()
        for (rule in ordered) {
            val elements = try {
                root.select(rule.evaluator)
            } catch (_: Selector.SelectorParseException) {
                continue
            } catch (_: IllegalArgumentException) {
                continue
            }
            for (element in elements) {
                val existing = result[element]
                when {
                    existing == null -> result[element] = rule.declarations
                    existing is MergedDeclarations -> existing.putAll(rule.declarations)
                    else -> result[element] = MergedDeclarations(existing.size + rule.declarations.size).apply {
                        putAll(existing)
                        putAll(rule.declarations)
                    }
                }
            }
        }
        return result
    }

    companion object {
        val EMPTY = StyleSheet(emptyList())

        private val ruleOrder = compareBy<Rule>({ it.specificity }, { it.order })
        private val whitespace = Regex("\\s+")
        private val blockComment = Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL)
        private val quotedString = Regex("\"[^\"]*\"|'[^']*'")
        private val idSelector = Regex("#[\\w-]+")
        private val classSelector = Regex("\\.[\\w-]+|\\[[^]]*]|:(?!not\\b)[\\w-]+")
        private val typeSelector = Regex("(^|[\\s>+~(])([a-zA-Z][\\w-]*)")

        /** Properties the converter understands. Everything else is dropped while parsing. */
        private val relevant = setOf(
            "font-style", "font-weight", "font-variant", "font-variant-caps", "font-size", "font",
            "text-align", "text-decoration", "text-decoration-line", "vertical-align",
            "display", "visibility", "white-space", "float", "position", "width", "height",
        )

        fun parse(css: String, startOrder: Int = 0): StyleSheet {
            val rules = mutableListOf<Rule>()
            var order = startOrder
            parseBlock(stripComments(css)) { selectors, body ->
                val declarations = parseDeclarations(body)
                if (declarations.isEmpty()) return@parseBlock
                for (selector in splitSelectors(selectors)) {
                    val evaluator = try {
                        QueryParser.parse(selector)
                    } catch (_: Selector.SelectorParseException) {
                        continue
                    } catch (_: IllegalArgumentException) {
                        continue
                    }
                    rules += Rule(evaluator, specificity(selector), order++, declarations)
                }
            }
            return StyleSheet(rules)
        }

        fun combine(sheets: List<StyleSheet>): StyleSheet = when (sheets.size) {
            0 -> EMPTY
            1 -> sheets[0]
            else -> StyleSheet(sheets.flatMap { it.rules })
        }

        fun parseDeclarations(body: String): Map<String, String> {
            val result = LinkedHashMap<String, String>()
            for (declaration in splitTopLevel(body, ';')) {
                val colon = declaration.indexOf(':')
                if (colon <= 0) continue
                val name = declaration.substring(0, colon).trim().lowercase()
                if (name !in relevant) continue
                val value = declaration.substring(colon + 1).replace("!important", "", ignoreCase = true).trim().lowercase()
                if (value.isEmpty()) continue
                if (name == "font") {
                    expandFontShorthand(value, result)
                } else {
                    result[name] = value
                }
            }
            return result
        }

        private fun expandFontShorthand(value: String, into: MutableMap<String, String>) {
            val tokens = value.split(whitespace)
            for (token in tokens) {
                when {
                    token == "italic" || token == "oblique" -> into["font-style"] = token
                    token == "bold" || token == "bolder" || token.toIntOrNull()?.let { it in 100..900 } == true -> into["font-weight"] = token
                    token == "small-caps" -> into["font-variant"] = token
                    token.firstOrNull()?.isDigit() == true || token.startsWith('.') || token in sizeKeywords -> {
                        into["font-size"] = token.substringBefore('/')
                    }
                }
            }
        }

        private val sizeKeywords = setOf("xx-small", "x-small", "small", "medium", "large", "x-large", "xx-large", "xxx-large", "smaller", "larger")

        private fun stripComments(css: String): String = css.replace(blockComment, " ")

        /** Walks rules, descending into @media and @supports, skipping other at-rules. */
        private fun parseBlock(css: String, onRule: (selectors: String, body: String) -> Unit) {
            var i = 0
            while (i < css.length) {
                val open = css.indexOf('{', i)
                val semicolon = css.indexOf(';', i)
                if (open < 0) return
                val prelude = css.substring(i, open).trim()
                if (prelude.startsWith('@') && semicolon in i until open) {
                    // Statement at-rule (@import, @charset, @namespace) before the next block.
                    i = semicolon + 1
                    continue
                }
                val close = matchingBrace(css, open)
                val body = css.substring(open + 1, if (close < 0) css.length else close)
                when {
                    prelude.startsWith("@media", ignoreCase = true) || prelude.startsWith("@supports", ignoreCase = true) ->
                        if (!prelude.contains("print", ignoreCase = true) || prelude.contains("screen", ignoreCase = true)) parseBlock(body, onRule)
                    prelude.startsWith('@') -> Unit
                    else -> {
                        // A stray at-statement can hide in front of a selector: "@charset 'x'; p".
                        onRule(prelude.substringAfterLast(';').trim(), body)
                    }
                }
                if (close < 0) return
                i = close + 1
            }
        }

        private fun matchingBrace(css: String, open: Int): Int {
            var depth = 0
            for (i in open until css.length) {
                when (css[i]) {
                    '{' -> depth++
                    '}' -> if (--depth == 0) return i
                }
            }
            return -1
        }

        private fun splitSelectors(selectors: String): List<String> =
            splitTopLevel(selectors, ',').map { it.trim() }.filter { it.isNotEmpty() && "::" !in it && !hasUnsupportedPseudo(it) }

        private val unsupportedPseudo = Regex(":(before|after|first-letter|first-line|hover|active|focus|visited|link|selection)\\b", RegexOption.IGNORE_CASE)

        private fun hasUnsupportedPseudo(selector: String) = unsupportedPseudo.containsMatchIn(selector)

        private fun splitTopLevel(text: String, separator: Char): List<String> {
            val parts = mutableListOf<String>()
            var depth = 0
            var quote: Char? = null
            val current = StringBuilder()
            for (c in text) {
                when {
                    quote != null -> {
                        if (c == quote) quote = null
                        current.append(c)
                    }
                    c == '"' || c == '\'' -> {
                        quote = c
                        current.append(c)
                    }
                    c == '(' || c == '[' -> {
                        depth++
                        current.append(c)
                    }
                    c == ')' || c == ']' -> {
                        depth--
                        current.append(c)
                    }
                    c == separator && depth == 0 -> {
                        parts += current.toString()
                        current.clear()
                    }
                    else -> current.append(c)
                }
            }
            parts += current.toString()
            return parts
        }

        /** Specificity packed as ids * 10000 + classes * 100 + types. */
        fun specificity(selector: String): Int {
            val withoutStrings = selector.replace(quotedString, "")
            val ids = idSelector.findAll(withoutStrings).count()
            val classes = classSelector.findAll(withoutStrings).count()
            val types = typeSelector.findAll(withoutStrings).count()
            return ids * 10000 + classes * 100 + types
        }
    }
}

/** The properties of one element after the cascade and inheritance, reduced to meaning. */
internal data class ComputedStyle(
    val italic: Boolean = false,
    val bold: Boolean = false,
    val smallCaps: Boolean = false,
    val underline: Boolean = false,
    val strikethrough: Boolean = false,
    val align: TextAlign = TextAlign.START,
    /** Text size relative to the document's body text. */
    val fontSize: Double = 1.0,
    val preformatted: Boolean = false,
    /** From `display`; null when the CSS doesn't say, so the tag decides. */
    val display: Display? = null,
    val verticalAlign: VerticalAlign = VerticalAlign.BASELINE,
    val hidden: Boolean = false,
    /** Floated or absolutely positioned: set in the margin rather than in the text. */
    val outOfFlow: Boolean = false,
)

internal enum class TextAlign { START, CENTER, END }
internal enum class Display { BLOCK, INLINE, LIST_ITEM, NONE, TABLE }
internal enum class VerticalAlign { BASELINE, SUPER, SUB }

/** Applies declared properties to a parent's computed style, following CSS inheritance. */
internal object Cascade {
    private val fontSizePattern = Regex("^(-?[0-9]*\\.?[0-9]+)([a-z%]*)$")

    fun compute(parent: ComputedStyle, tagDefaults: Map<String, String>, declared: Map<String, String>): ComputedStyle {
        val properties = when {
            tagDefaults.isEmpty() -> declared
            declared.isEmpty() -> tagDefaults
            else -> tagDefaults + declared
        }
        // Inherited properties start from the parent; others start from their initial values.
        var style = if (properties.isEmpty() && parent.display == null && parent.verticalAlign == VerticalAlign.BASELINE && !parent.outOfFlow) {
            return parent
        } else {
            parent.copy(display = null, verticalAlign = VerticalAlign.BASELINE, outOfFlow = false)
        }
        if (properties.isEmpty()) return style
        properties["font-style"]?.let { style = style.copy(italic = it == "italic" || it == "oblique") }
        properties["font-weight"]?.let { value ->
            style = style.copy(
                bold = when (value) {
                    "bold", "bolder" -> true
                    "normal", "lighter" -> false
                    else -> value.toIntOrNull()?.let { it >= 600 } ?: style.bold
                },
            )
        }
        (properties["font-variant-caps"] ?: properties["font-variant"])?.let { value ->
            style = style.copy(smallCaps = "small-caps" in value || "all-small-caps" in value)
        }
        (properties["text-decoration-line"] ?: properties["text-decoration"])?.let { value ->
            if (value == "none") {
                style = style.copy(underline = false, strikethrough = false)
            } else {
                if ("underline" in value) style = style.copy(underline = true)
                if ("line-through" in value) style = style.copy(strikethrough = true)
            }
        }
        properties["text-align"]?.let { value ->
            style = style.copy(
                align = when (value) {
                    "center", "-webkit-center" -> TextAlign.CENTER
                    "right", "end", "-webkit-right" -> TextAlign.END
                    "left", "start", "justify", "-webkit-left" -> TextAlign.START
                    else -> style.align
                },
            )
        }
        properties["font-size"]?.let { style = style.copy(fontSize = fontSize(it, parent.fontSize)) }
        properties["white-space"]?.let { style = style.copy(preformatted = it.startsWith("pre") && it != "pre-line") }
        properties["display"]?.let { value ->
            style = style.copy(
                display = when {
                    value == "none" -> Display.NONE
                    value.startsWith("inline") || value == "contents" -> Display.INLINE
                    value == "list-item" -> Display.LIST_ITEM
                    value.startsWith("table") -> Display.TABLE
                    else -> Display.BLOCK
                },
            )
        }
        properties["visibility"]?.let { style = style.copy(hidden = it == "hidden" || it == "collapse") }
        val floated = properties["float"].let { it == "left" || it == "right" }
        val positioned = properties["position"].let { it == "absolute" || it == "fixed" }
        if (floated || positioned) style = style.copy(outOfFlow = true)
        // Only the keywords mean superscript or subscript. Lengths are positioning tweaks, for
        // example to sit a formula image on the baseline.
        properties["vertical-align"]?.let { value ->
            style = style.copy(
                verticalAlign = when (value) {
                    "super" -> VerticalAlign.SUPER
                    "sub" -> VerticalAlign.SUB
                    else -> VerticalAlign.BASELINE
                },
            )
        }
        return style
    }

    /** A CSS font size, relative to the body text, given the parent's relative size. */
    fun fontSize(value: String, parent: Double): Double {
        val keyword = when (value) {
            "xx-small" -> 0.6
            "x-small" -> 0.75
            "small" -> 0.89
            "medium" -> 1.0
            "large" -> 1.2
            "x-large" -> 1.5
            "xx-large" -> 2.0
            "xxx-large" -> 3.0
            "smaller" -> return parent / 1.2
            "larger" -> return parent * 1.2
            "inherit" -> return parent
            else -> null
        }
        if (keyword != null) return keyword
        val number = fontSizePattern.find(value) ?: return parent
        val amount = number.groupValues[1].toDoubleOrNull() ?: return parent
        return when (number.groupValues[2]) {
            "em", "" -> parent * amount
            "%" -> parent * amount / 100
            "rem" -> amount
            "px" -> amount / 16
            "pt" -> amount / 12
            "ex", "ch" -> parent * amount / 2
            else -> parent
        }.takeIf { it > 0 } ?: parent
    }
}

/**
 * A picture's size from its declared width, height and vertical-align, where the book sets at
 * least one side in em or ex; null otherwise. Ex stays ex, for the reader's font to resolve, unless
 * the declarations mix em and ex: then an ex is half an em, as in CSS when a font has no x-height.
 */
internal fun relativeSize(declared: Map<String, String>): RelativeSize? {
    val width = relativeLength(declared["width"])?.takeIf { it.first > 0 }
    val height = relativeLength(declared["height"])?.takeIf { it.first > 0 }
    if (width == null && height == null) return null
    val lift = relativeLength(declared["vertical-align"])
    val unit = if (listOfNotNull(width, height, lift).all { it.second == RelativeUnit.EX }) RelativeUnit.EX else RelativeUnit.EM
    fun inUnit(length: Pair<Float, RelativeUnit>?) = length?.let { (amount, from) -> if (from == unit) amount else amount / 2 }
    return RelativeSize(inUnit(width), inUnit(height), inUnit(lift) ?: 0f, unit)
}

private val relativeLengthPattern = Regex("^([+-]?[0-9]*\\.?[0-9]+)(em|ex)$")

private fun relativeLength(value: String?): Pair<Float, RelativeUnit>? {
    val match = value?.let { relativeLengthPattern.find(it) } ?: return null
    val amount = match.groupValues[1].toFloatOrNull() ?: return null
    return amount to if (match.groupValues[2] == "em") RelativeUnit.EM else RelativeUnit.EX
}
