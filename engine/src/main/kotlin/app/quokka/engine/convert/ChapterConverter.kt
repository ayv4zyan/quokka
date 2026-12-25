package app.quokka.engine.convert

import app.quokka.engine.epub.EpubArchive
import app.quokka.engine.epub.attrLocal
import app.quokka.engine.epub.descendantsNamed
import app.quokka.engine.epub.localName
import app.quokka.engine.epub.semantics
import app.quokka.engine.math.FormulaReader
import app.quokka.engine.math.ReadFormula
import app.quokka.engine.model.Align
import app.quokka.engine.model.Block
import app.quokka.engine.model.Fallback
import app.quokka.engine.model.FallbackKind
import app.quokka.engine.model.Formula
import app.quokka.engine.model.Heading
import app.quokka.engine.model.Image
import app.quokka.engine.model.InlineImage
import app.quokka.engine.model.ListMarker
import app.quokka.engine.model.MathStyled
import app.quokka.engine.model.Nesting
import app.quokka.engine.model.Numbering
import app.quokka.engine.model.Paragraph
import app.quokka.engine.model.Preformatted
import app.quokka.engine.model.RelativeSize
import app.quokka.engine.model.SceneBreak
import app.quokka.engine.model.Span
import app.quokka.engine.model.Stream
import app.quokka.engine.model.Strong
import app.quokka.engine.model.StyledText
import app.quokka.engine.model.Table
import app.quokka.engine.model.TableCell
import app.quokka.engine.model.TableRow
import org.jsoup.nodes.Comment
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode

/** A range of blocks inside one chapter, before the chapter gets its final index. */
internal data class LocalRange(val stream: Stream, val start: Int, val end: Int)

internal class ConvertedChapter(
    val blocks: List<Block>,
    val notes: List<Block>,
    /** Element id -> the blocks it covers. */
    val anchors: Map<String, LocalRange>,
)

/**
 * Converts one XHTML document into a flat list of blocks. Every block-level element is a
 * boundary, so sloppy or wrongly nested markup produces the same result as clean markup.
 */
internal class ChapterConverter(
    private val archive: EpubArchive,
    /** Path of this document inside the EPUB. */
    private val path: String,
    private val document: Document,
    private val styles: Map<Element, Map<String, String>>,
    private val bookLanguage: String?,
) {
    private class ListItemState(val marker: ListMarker) {
        var consumed = false
    }

    private data class Context(
        val style: ComputedStyle,
        val run: RunStyle,
        val nesting: Nesting,
        val lang: String?,
        val headingLevel: Int?,
        val stream: Stream,
        val listItem: ListItemState?,
        /** Text size of the nearest block element, not of inline elements such as drop caps. */
        val blockFontSize: Double,
    )

    private val main = mutableListOf<Block>()
    private val notes = mutableListOf<Block>()
    private val anchors = LinkedHashMap<String, LocalRange>()

    /** Text size of each main-stream block's text, for spotting headings styled as paragraphs. */
    private val mainFontSizes = HashMap<Int, Double>()

    /** Indices of main-stream blocks that came from empty spacer paragraphs. */
    private val spacers = mutableSetOf<Int>()

    private var builder = TextBuilder()
    private var owner: Context? = null
    private var ownerFontSize = 1.0

    /** While converting table cells, blocks go here and anchors point at the table. */
    private var scratch: MutableList<Block>? = null
    private var anchorOverride: LocalRange? = null
    private val orderedNumbers = HashMap<Element, Int>()

    fun convert(): ConvertedChapter {
        val root = firstDescendantNamed(document, "html") ?: document
        val body = firstDescendantNamed(root, "body") ?: root
        val lang = root.attrLocal("lang")?.trim()?.takeIf { it.isNotEmpty() } ?: bookLanguage
        val rootStyle = Cascade.compute(ComputedStyle(), emptyMap(), styles[root].orEmpty())
        val bodyStyle = Cascade.compute(rootStyle, emptyMap(), styles[body].orEmpty())
        val context = Context(
            style = bodyStyle,
            run = RunStyle(lang = lang),
            nesting = Nesting.NONE,
            lang = lang,
            headingLevel = null,
            stream = Stream.MAIN,
            listItem = null,
            blockFontSize = bodyStyle.fontSize,
        )
        if (body.id().isNotEmpty()) anchors[body.id()] = LocalRange(Stream.MAIN, 0, 1)
        visitChildren(body, context.copy(run = runFor(context.run, context.style, body)))
        flush()
        return finish()
    }

    private fun firstDescendantNamed(root: Element, name: String): Element? {
        if (root.localName == name) return root
        for (child in root.children()) firstDescendantNamed(child, name)?.let { return it }
        return null
    }

    // region Walking

    private fun visitChildren(element: Node, context: Context) {
        for (child in element.childNodes()) visit(child, context)
    }

    private fun visit(node: Node, parent: Context) {
        when (node) {
            is TextNode -> {
                if (parent.style.hidden) return
                val value = node.wholeText
                if (value.isEmpty()) return
                if (builder.isEmpty && value.all { TextBuilder.isCollapsible(it) } && !parent.style.preformatted) return
                startInline(parent)
                builder.append(value, parent.run, parent.style.preformatted)
            }
            is Element -> visitElement(node, parent)
        }
    }

    private fun visitElement(element: Element, parent: Context) {
        val name = element.localName
        if (name in skippedTags) return
        val semantics = element.semantics()

        if (name == "aside" && semantics.any { it in noteTypes } && parent.stream == Stream.MAIN) {
            flush()
            val noteContext = parent.copy(stream = Stream.NOTES, nesting = Nesting.NONE, listItem = null, headingLevel = null)
            withAnchor(element, Stream.NOTES) { visitChildren(element, contextFor(element, noteContext)) }
            flush()
            return
        }
        if ("pagebreak" in semantics) {
            // Page numbers belong to paper; keep only the anchor so links to the page still land.
            recordEmptyAnchor(element, parent.stream)
            return
        }
        if (element.hasAttr("hidden")) return

        val context = contextFor(element, parent)
        if (context.style.display == Display.NONE) return
        // Line numbers set in the margin of poems and plays belong to print; in the text they
        // would read as "dust.30". At the start of a paragraph a floated letter is a drop cap
        // ("I" of "It is a truth"), so only digits count as a line number there.
        if (context.style.outOfFlow && isMarginNumber(element.text().trim())) {
            recordEmptyAnchor(element, context.stream)
            return
        }

        withAnchor(element, context.stream) {
            when (name) {
                "br" -> {
                    startInline(context)
                    builder.lineBreak(context.run)
                    visitChildren(element, context)
                }
                "wbr" -> {
                    startInline(context)
                    builder.append("\u200B", context.run, preserveWhitespace = true)
                }
                "hr" -> {
                    flush()
                    emit(SceneBreak(context.nesting), context.stream, null)
                    visitChildren(element, context)
                }
                "img" -> {
                    addImage(element.attr("src"), element.attr("alt"), element, relativeSize(declarations(element)), context)
                    visitChildren(element, context)
                }
                "svg" -> visitSvg(element, context)
                "math" -> visitMath(element, context)
                "ruby" -> visitRuby(element, context)
                "switch" -> visitSwitch(element, context)
                "table" -> visitTable(element, context)
                "q" -> {
                    startInline(context)
                    builder.append("\u201C", context.run, preserveWhitespace = false)
                    visitChildren(element, context)
                    builder.append("\u201D", context.run, preserveWhitespace = false)
                }
                else -> if (isBlock(element, context)) {
                    flush()
                    visitChildren(element, context)
                    flush()
                } else {
                    visitChildren(element, context)
                }
            }
        }
    }

    /** The properties the stylesheets and the element's own style attribute declare for it. */
    private fun declarations(element: Element): Map<String, String> {
        val sheet = styles[element].orEmpty()
        val inline = element.attr("style")
        if (inline.isBlank()) return sheet
        val parsed = StyleSheet.parseDeclarations(inline)
        return if (sheet.isEmpty()) parsed else sheet + parsed
    }

    private fun contextFor(element: Element, parent: Context): Context {
        val name = element.localName
        val computed = Cascade.compute(parent.style, tagDefaults[name].orEmpty(), declarations(element))
        val display = computed.display ?: defaultDisplay(name)
        // Alignment belongs to blocks: an inline element's own text-align doesn't move its line.
        val style = if (display == Display.INLINE) computed.copy(align = parent.style.align) else computed
        val lang = element.attrLocal("lang")?.trim()?.takeIf { it.isNotEmpty() } ?: parent.lang
        var nesting = parent.nesting.copy(marker = null)
        var listItem = parent.listItem
        var headingLevel = parent.headingLevel

        when (name) {
            "blockquote" -> nesting = nesting.copy(quoteDepth = nesting.quoteDepth + 1)
            "ul", "ol", "menu", "dir", "dd" -> nesting = nesting.copy(listDepth = nesting.listDepth + 1)
            "h1", "h2", "h3", "h4", "h5", "h6" -> headingLevel = name[1].digitToInt()
        }
        if (element.attr("role") == "heading") {
            headingLevel = element.attr("aria-level").toIntOrNull()?.coerceIn(1, 6) ?: 2
        }
        if (name == "li" || display == Display.LIST_ITEM) {
            listItem = ListItemState(markerFor(element))
            if (nesting.listDepth == 0) nesting = nesting.copy(listDepth = 1)
        }
        val isBlockElement = display != Display.INLINE
        return Context(
            style = style,
            run = runFor(parent.run, style, element).copy(lang = lang),
            nesting = nesting,
            lang = lang,
            headingLevel = headingLevel,
            stream = parent.stream,
            listItem = if (isBlockElement || name == "li") listItem else parent.listItem,
            blockFontSize = if (isBlockElement) style.fontSize else parent.blockFontSize,
        )
    }

    private fun runFor(parent: RunStyle, style: ComputedStyle, element: Element): RunStyle {
        val name = element.localName
        var link = parent.link
        if (name == "a") {
            val href = element.attr("href").ifBlank { element.attrLocal("href").orEmpty() }
            if (href.isNotBlank()) link = linkFor(href, element)
        }
        return parent.copy(
            italic = style.italic,
            bold = style.bold,
            smallCaps = style.smallCaps,
            underline = style.underline,
            strikethrough = style.strikethrough,
            vertical = if (style.verticalAlign != VerticalAlign.BASELINE) style.verticalAlign else parent.vertical,
            code = parent.code || name in codeTags || style.preformatted && name == "pre",
            link = link,
        )
    }

    private fun linkFor(href: String, element: Element): String? {
        if (EpubArchive.isExternal(href)) {
            val scheme = href.substringBefore(':').lowercase()
            return href.takeIf { scheme in externalSchemes }
        }
        val (target, fragment) = EpubArchive.resolveHref(path, href) ?: return null
        val resolved = archive.resolve(target) ?: target
        val key = if (fragment.isNullOrEmpty()) resolved else "$resolved#$fragment"
        return (if (isNoteRef(element)) LinkMarker.NOTE else LinkMarker.LINK) + key
    }

    private fun isNoteRef(element: Element): Boolean {
        val semantics = element.semantics()
        if ("noteref" in semantics || "footnote" in semantics || "endnote" in semantics) return true
        if (semantics.any { it == "backlink" || it == "referrer" }) return false
        val text = element.text().trim()
        if (!noteLabel.matches(text)) return false
        val raised = element.parents().take(3).any { it.localName == "sup" } ||
            element.children().any { it.localName == "sup" } ||
            styles[element]?.get("vertical-align")?.let { it == "super" } == true ||
            element.parents().take(2).any { styles[it]?.get("vertical-align") == "super" }
        return raised || text.startsWith('[') && text.endsWith(']')
    }

    private fun isBlock(element: Element, context: Context): Boolean =
        (context.style.display ?: defaultDisplay(element.localName)) != Display.INLINE

    private fun markerFor(item: Element): ListMarker {
        val list = item.parents().firstOrNull { it.localName in listTags }
        if (list == null || list.localName != "ol") return ListMarker(ordered = false)
        val number = orderedNumbers[item] ?: run {
            var current = list.attr("start").trim().toIntOrNull() ?: 1
            for (sibling in list.children()) {
                if (sibling.localName != "li") continue
                sibling.attr("value").trim().toIntOrNull()?.let { current = it }
                orderedNumbers[sibling] = current
                current++
            }
            orderedNumbers[item] ?: current
        }
        val numbering = when (list.attr("type").trim()) {
            "a" -> Numbering.LOWER_ALPHA
            "A" -> Numbering.UPPER_ALPHA
            "i" -> Numbering.LOWER_ROMAN
            "I" -> Numbering.UPPER_ROMAN
            else -> Numbering.DECIMAL
        }
        return ListMarker(ordered = true, number = number, numbering = numbering)
    }

    // endregion

    // region Special elements

    private fun addImage(src: String, alt: String, element: Element, size: RelativeSize?, context: Context) {
        if (src.isBlank() || src.startsWith("data:")) return
        val (target, _) = EpubArchive.resolveHref(path, src) ?: return
        val resolved = archive.resolve(target) ?: return
        startInline(context)
        // A decorative drop cap drawn as a picture is read as its letter.
        if (alt.trim().length == 1 && alt.trim()[0].isLetter()) {
            builder.append(alt.trim(), context.run, preserveWhitespace = false)
            return
        }
        builder.image(resolved, alt.trim(), dimension(element.attr("width")), dimension(element.attr("height")), size, context.run)
    }

    private fun isMarginNumber(text: String): Boolean {
        val afterText = owner != null && builder.hasWords()
        return if (afterText) marginNumber.matches(text) else marginDigits.matches(text)
    }

    private fun dimension(value: String): Int? = value.trim().removeSuffix("px").toIntOrNull()?.takeIf { it > 0 }

    private fun visitSvg(element: Element, context: Context) {
        val images = element.descendantsNamed("image")
        if (images.isNotEmpty()) {
            // The svg element is the picture's box in the text, so its style sizes a picture it wraps alone.
            val size = if (images.size == 1) relativeSize(declarations(element)) else null
            for (image in images) {
                val href = image.attrLocal("href").orEmpty()
                val alt = element.descendantsNamed("title").firstOrNull()?.text().orEmpty()
                addImage(href, alt, image, size, context)
            }
            return
        }
        flush()
        val description = (element.descendantsNamed("title") + element.descendantsNamed("desc")).joinToString(" ") { it.text().trim() }.trim()
        emit(Fallback(FallbackKind.SVG, element.outerHtml(), description, context.nesting), context.stream, null)
    }

    private fun visitMath(element: Element, context: Context) {
        if (context.style.hidden) return
        val formula = FormulaReader.read(element)
        if (formula == null) {
            // A formula the book left empty still has its words.
            val words = element.attr("alttext").trim()
            if (words.isEmpty()) return
            startInline(context)
            builder.append(words, context.run, preserveWhitespace = false)
        } else if (element.attr("display") == "block" || element.attr("mode") == "display" || standsAlone(element)) {
            flush()
            emit(Formula(formula.content, formula.text, formula.spoken, context.nesting), context.stream, null)
        } else {
            startInline(context)
            // The parts of a formula run left to right, which a line running right to left would turn around.
            val language = (context.lang ?: bookLanguage).orEmpty().substringBefore('-').lowercase()
            builder.formula(formula.inline(breakable = language !in rightToLeft), context.run)
        }
    }

    /** Characters that readings are set beside: a run of the text in [builder] from [start] up to [end]. */
    private class ReadingBase(val builder: TextBuilder, val start: Int, var end: Int, val marked: Boolean)

    /**
     * Characters with their readings, as HTML pairs them: a run of `rt` belongs to the characters
     * since the run before it, one to each `rb` where the book marks them. An `rtc` holds another
     * set of readings for the same characters, or one reading for all of them.
     */
    private fun visitRuby(element: Element, context: Context) {
        var bases = mutableListOf<ReadingBase>()
        var next = 0
        var readingsStarted = false

        fun base(marked: Boolean, visit: () -> Unit) {
            if (readingsStarted) {
                bases = mutableListOf()
                next = 0
                readingsStarted = false
            }
            val before = builder
            val from = builder.length
            visit()
            val start = if (builder === before) from else 0
            if (builder.length <= start) return
            val last = bases.lastOrNull()
            if (!marked && last != null && !last.marked && last.builder === builder) {
                last.end = builder.length
            } else {
                bases += ReadingBase(builder, start, builder.length, marked)
            }
        }

        fun reading(rt: Element, over: List<ReadingBase>) {
            recordEmptyAnchor(rt, context.stream)
            val style = contextFor(rt, context)
            if (rt.hasAttr("hidden") || style.style.display == Display.NONE || style.style.hidden) return
            val text = rt.text().trim()
            if (text.isEmpty()) return
            val set = over.isNotEmpty() && over.first().builder === builder && builder.read(over.first().start, over.last().end, text)
            if (set) return
            // A reading with nothing under it is still the book's words.
            startInline(style)
            builder.append(text, style.run, preserveWhitespace = false)
        }

        fun nextReading(rt: Element) {
            readingsStarted = true
            reading(rt, listOfNotNull(bases.getOrNull(next) ?: bases.lastOrNull()))
            next++
        }

        fun walk(parent: Element) {
            for (child in parent.childNodes()) {
                when ((child as? Element)?.localName) {
                    "rp" -> Unit
                    "rbc" -> walk(child)
                    "rb" -> base(marked = true) { visit(child, context) }
                    "rt" -> nextReading(child)
                    "rtc" -> {
                        next = 0
                        readingsStarted = true
                        val each = child.children().filter { it.localName == "rt" }
                        if (each.isEmpty()) reading(child, bases) else each.forEach(::nextReading)
                    }
                    null -> if (child is TextNode && child.isBlank) visit(child, context) else base(marked = false) { visit(child, context) }
                    else -> base(marked = false) { visit(child, context) }
                }
            }
        }
        walk(element)
    }

    /** Whether [math] is all its paragraph holds. In a list item, a cell or a heading it is that element's text instead. */
    private fun standsAlone(math: Element): Boolean {
        if (!builder.isEmpty) return false
        var element = math
        while (true) {
            val parent = element.parent() ?: return true
            if (parent.childNodes().any { it !== element && !(it is TextNode && it.isBlank) && it !is Comment }) return false
            if (defaultDisplay(parent.localName) != Display.INLINE) return parent.localName in standingTags
            element = parent
        }
    }

    /**
     * A choice between notations of the same thing: the formula when there is one Quokka draws,
     * else what the book offers instead.
     */
    private fun visitSwitch(element: Element, context: Context) {
        val choice = element.children().firstOrNull { it.localName == "case" && it.descendantsNamed("math").isNotEmpty() }
            ?: element.children().firstOrNull { it.localName == "default" }
        visitChildren(choice ?: element, context)
    }

    private fun visitTable(element: Element, context: Context) {
        val rows = element.getAllElements().filter { row ->
            row.localName == "tr" && row.parents().firstOrNull { it.localName == "table" } === element
        }
        val cellsPerRow = rows.map { row -> row.children().filter { it.localName == "td" || it.localName == "th" } }
        val layoutTable = cellsPerRow.all { it.size <= 1 } || cellsPerRow.flatten().any { cell ->
            cell.children().count { defaultDisplay(it.localName) != Display.INLINE } > 2
        }
        if (layoutTable) {
            // Tables used only to position content: read their content as ordinary blocks.
            flush()
            visitChildren(element, context)
            flush()
            return
        }
        flush()
        val stream = streamList(context.stream)
        val tableIndex = stream.size
        val previousScratch = scratch
        val previousOverride = anchorOverride
        anchorOverride = LocalRange(context.stream, tableIndex, tableIndex + 1)
        val tableRows = cellsPerRow.map { cells ->
            TableRow(
                cells.map { cell ->
                    val cellContext = contextFor(cell, context.copy(nesting = Nesting.NONE, listItem = null, headingLevel = null))
                    val blocks = mutableListOf<Block>()
                    scratch = blocks
                    withAnchor(cell, context.stream) { visitChildren(cell, cellContext) }
                    flush()
                    TableCell(
                        text = joinBlocks(blocks),
                        header = cell.localName == "th",
                        colSpan = cell.attr("colspan").toIntOrNull()?.coerceIn(1, 100) ?: 1,
                        rowSpan = cell.attr("rowspan").toIntOrNull()?.coerceIn(1, 1000) ?: 1,
                    )
                },
            )
        }.filter { it.cells.isNotEmpty() }
        scratch = previousScratch
        anchorOverride = previousOverride
        val captions = element.children().filter { it.localName == "caption" }
        for (caption in captions) withAnchor(caption, context.stream) {
            visitChildren(caption, contextFor(caption, context))
            flush()
        }
        if (tableRows.isNotEmpty()) emit(Table(tableRows, context.nesting), context.stream, null)
    }

    private fun joinBlocks(blocks: List<Block>): StyledText {
        val text = StringBuilder()
        val spans = mutableListOf<Span>()
        for (block in blocks) {
            val part: StyledText = when (block) {
                is Paragraph -> block.text
                is Heading -> block.text
                is Preformatted -> block.text
                is Image -> StyledText(StyledText.OBJECT_REPLACEMENT.toString(), listOf(Span(0, 1, InlineImage(block.source, block.alt, block.size))))
                is Fallback -> StyledText(block.description)
                is Formula -> ReadFormula(MathStyled(block.content, display = true), block.text, block.spoken).inline(breakable = false)
                is Table, is SceneBreak -> continue
            }
            if (part.text.isEmpty()) continue
            if (text.isNotEmpty()) text.append('\n')
            val offset = text.length
            text.append(part.text)
            part.spans.forEach { spans += it.copy(start = it.start + offset, end = it.end + offset) }
        }
        return StyledText(text.toString(), spans)
    }

    // endregion

    // region Blocks and anchors

    private fun startInline(context: Context) {
        if (owner == null) {
            owner = context
            ownerFontSize = context.blockFontSize
        }
    }

    private fun flush() {
        val context = owner ?: return
        val current = builder
        builder = TextBuilder()
        owner = null
        if (current.isEmpty) return

        var nesting = context.nesting.copy(marker = takeMarker(context))
        // A heading can hold the chapter's illustration and its caption, set apart from its words
        // by a blank line. They are not the heading's words: the pictures and captions come first.
        val pieces = context.headingLevel?.let { current.splitIllustration() } ?: listOf(current to false)
        for ((piece, illustration) in pieces) {
            emitText(piece, context, nesting, illustration)
            nesting = nesting.copy(marker = null)
        }
    }

    /** Emits the block built in [current]; [caption] marks the caption of a heading's illustration. */
    private fun emitText(current: TextBuilder, context: Context, nesting: Nesting, caption: Boolean) {
        if (!current.hasText()) {
            val images = current.pendingImages()
            if (images.isEmpty()) {
                // An empty paragraph used as vertical space; often a section break in disguise.
                if (context.stream == Stream.MAIN && scratch == null && context.headingLevel == null) {
                    spacers += main.size
                    emit(SceneBreak(nesting), context.stream, null)
                }
                return
            }
            images.forEachIndexed { i, image ->
                emit(Image(image.source, image.alt, image.width, image.height, image.size, if (i == 0) nesting else nesting.copy(marker = null)), context.stream, null)
            }
            return
        }

        val blockLang = context.lang
        val lang = blockLang?.takeIf { !TextBuilder.sameLanguage(it, bookLanguage) }
        val headingBase = RunStyle(bold = true, italic = context.style.italic, smallCaps = context.style.smallCaps)
        val block: Block = when {
            context.style.preformatted -> Preformatted(current.build(blockLang = blockLang), nesting)
            caption -> Paragraph(current.build(headingBase, blockLang), context.style.align.toAlign(), lang, nesting)
            context.headingLevel != null -> Heading(context.headingLevel, current.build(headingBase, blockLang), lang, nesting)
            else -> {
                val text = current.build(blockLang = blockLang)
                if (isSceneBreakText(text.text)) SceneBreak(nesting) else Paragraph(text, context.style.align.toAlign(), lang, nesting)
            }
        }
        // A caption keeps its heading's text size, which must not make it a heading again.
        emit(block, context.stream, if (block is Paragraph && !caption) ownerFontSize else null)
    }

    private fun takeMarker(context: Context): ListMarker? {
        val item = context.listItem ?: return null
        if (item.consumed) return null
        item.consumed = true
        return item.marker
    }

    private fun emit(block: Block, stream: Stream, fontSize: Double?) {
        val list = streamList(stream)
        if (fontSize != null && list === main) mainFontSizes[main.size] = fontSize
        list += block
    }

    private fun streamList(stream: Stream): MutableList<Block> = scratch ?: if (stream == Stream.MAIN) main else notes

    private inline fun withAnchor(element: Element, stream: Stream, body: () -> Unit) {
        val id = element.id().trim()
        if (id.isEmpty() || id in anchors) return body()
        val override = anchorOverride
        if (override != null) {
            anchors[id] = override
            return body()
        }
        val list = streamList(stream)
        val start = list.size
        body()
        val end = list.size + if (!builder.isEmpty && owner?.stream == stream) 1 else 0
        anchors[id] = LocalRange(stream, start, maxOf(end, start + 1))
    }

    private fun recordEmptyAnchor(element: Element, stream: Stream) {
        val id = element.id().trim()
        if (id.isEmpty() || id in anchors) return
        val start = anchorOverride?.start ?: streamList(stream).size
        anchors[id] = anchorOverride ?: LocalRange(stream, start, start + 1)
    }

    /**
     * Final clean-up of the main stream: paragraphs set in large type become headings, spacer
     * paragraphs become section breaks only when they are rare (otherwise the book just uses them
     * for spacing), and section breaks are kept only where they mean something.
     */
    private fun finish(): ConvertedChapter {
        val paragraphCount = main.count { it is Paragraph }
        val spacersAreBreaks = spacers.size * 10 <= paragraphCount
        val bodySize = bodyFontSize()

        val promoted = main.mapIndexed { index, block -> promoteToHeading(index, block, bodySize) }
        val keep = BooleanArray(main.size) { index -> !(index in spacers && !spacersAreBreaks) }
        // A section break means "the text changes here" between two runs of text. Next to a
        // heading, at the edges of a chapter or after another break, it says nothing.
        var previous: Block? = null
        for (index in promoted.indices) {
            if (!keep[index]) continue
            val block = promoted[index]
            if (block is SceneBreak) {
                val next = (index + 1 until promoted.size).firstOrNull { keep[it] }?.let { promoted[it] }
                if (previous == null || previous is SceneBreak || previous is Heading || next == null || next is Heading || next is SceneBreak) {
                    keep[index] = false
                    continue
                }
            }
            previous = block
        }

        val result = mutableListOf<Block>()
        val newIndex = IntArray(main.size + 1)
        for (index in promoted.indices) {
            newIndex[index] = result.size
            if (keep[index]) result += promoted[index]
        }
        newIndex[main.size] = result.size

        val remapped = anchors.mapValues { (_, range) ->
            val (start, end) = if (range.stream == Stream.MAIN) {
                newIndex[range.start.coerceIn(0, main.size)] to newIndex[range.end.coerceIn(0, main.size)]
            } else {
                range.start to range.end
            }
            val size = if (range.stream == Stream.MAIN) result.size else notes.size
            val clampedStart = start.coerceIn(0, maxOf(size - 1, 0))
            LocalRange(range.stream, clampedStart, end.coerceIn(clampedStart + 1, maxOf(size, clampedStart + 1)))
        }
        return ConvertedChapter(result, notes.toList(), remapped)
    }

    /** The text size most of the chapter's text is set in. */
    private fun bodyFontSize(): Double {
        val weighted = mainFontSizes.entries.map { (index, size) -> size to main[index].plainText().length }
        val total = weighted.sumOf { it.second }
        if (total == 0) return 1.0
        var accumulated = 0
        for ((size, length) in weighted.sortedBy { it.first }) {
            accumulated += length
            if (accumulated * 2 >= total) return size
        }
        return 1.0
    }

    private fun promoteToHeading(index: Int, block: Block, bodySize: Double): Block {
        if (block !is Paragraph) return block
        val size = mainFontSizes[index] ?: return block
        val ratio = size / bodySize
        val text = block.text.text
        if (ratio < 1.25 || text.length > 120 || '\n' in text && text.length > 80) return block
        val level = when {
            ratio >= 1.9 -> 1
            ratio >= 1.5 -> 2
            else -> 3
        }
        val spans = block.text.spans.filter { it.style != Strong }
        return Heading(level, StyledText(text, spans), block.lang, block.nesting)
    }

    private fun isSceneBreakText(text: String): Boolean {
        val trimmed = text.trim()
        if (trimmed.isEmpty() || trimmed.length > 24) return false
        return trimmed.all { it.isWhitespace() || it in sceneBreakCharacters } && trimmed.any { it in sceneBreakCharacters && it != '.' }
    }

    private fun TextAlign.toAlign() = when (this) {
        TextAlign.START -> Align.START
        TextAlign.CENTER -> Align.CENTER
        TextAlign.END -> Align.END
    }

    // endregion

    companion object {
        private val skippedTags = setOf(
            "head", "script", "style", "title", "meta", "link", "template", "noscript", "audio", "video",
            "iframe", "embed", "canvas", "input", "button", "select", "textarea", "rp", "param",
            "source", "track", "map", "area", "base",
        )

        private val noteTypes = setOf("footnote", "endnote", "rearnote", "note")

        private val marginNumber = Regex("^([0-9]{1,5}|[ivxlcdm]{1,8}|[IVXLCDM]{1,8})\\.?$")
        private val marginDigits = Regex("^[0-9]{1,5}\\.?$")

        private val codeTags = setOf("code", "kbd", "samp", "tt")
        private val externalSchemes = setOf("http", "https", "mailto")
        private val rightToLeft = setOf("ar", "he", "iw", "fa", "ur", "yi", "ps", "sd", "ug", "dv", "ckb")

        /** Blocks a formula alone in them stands on its own line in. */
        private val standingTags = setOf("p", "div", "figure", "section", "article", "body", "center", "blockquote", "main", "aside")
        private val listTags = setOf("ol", "ul", "menu", "dir")

        private val noteLabel = Regex("^[\\[(]?([0-9]{1,4}|[*\u2020\u2021\u00A7\u00B6#]{1,3}|[a-z]|[ivxlc]{1,6})[\\])]?$")

        private val sceneBreakCharacters = "*\u2217\u2042\u2051\u2055~#\u2014\u2013-=_+.\u00B7\u2022\u25C6\u25C7\u2666\u25CF\u25CB\u2726\u2727\u2731\u273B\u2767\u2619\u2E3B\u00A7"
            .toSet()

        private val blockTags = setOf(
            "address", "article", "aside", "blockquote", "body", "center", "dd", "details", "dialog", "dir", "div", "dl",
            "dt", "fieldset", "figcaption", "figure", "footer", "form", "h1", "h2", "h3", "h4", "h5", "h6", "header",
            "hgroup", "hr", "html", "main", "menu", "nav", "ol", "p", "pre", "section", "summary", "ul", "caption",
            "legend", "listing", "plaintext", "xmp", "tr", "td", "th", "thead", "tbody", "tfoot", "table", "li",
        )

        fun defaultDisplay(name: String): Display = when (name) {
            "li" -> Display.LIST_ITEM
            in blockTags -> Display.BLOCK
            else -> Display.INLINE
        }

        /** The few browser defaults that carry meaning. */
        private val tagDefaults: Map<String, Map<String, String>> = buildMap {
            for (tag in listOf("em", "i", "cite", "dfn", "var", "address")) put(tag, mapOf("font-style" to "italic"))
            for (tag in listOf("strong", "b", "th")) put(tag, mapOf("font-weight" to "bold"))
            for (tag in listOf("u", "ins")) put(tag, mapOf("text-decoration" to "underline"))
            for (tag in listOf("s", "strike", "del")) put(tag, mapOf("text-decoration" to "line-through"))
            put("sup", mapOf("vertical-align" to "super", "font-size" to "smaller"))
            put("sub", mapOf("vertical-align" to "sub", "font-size" to "smaller"))
            put("center", mapOf("text-align" to "center"))
            for (tag in listOf("pre", "listing", "xmp", "plaintext")) put(tag, mapOf("white-space" to "pre"))
            put("small", mapOf("font-size" to "smaller"))
            put("big", mapOf("font-size" to "larger"))
        }
    }
}
