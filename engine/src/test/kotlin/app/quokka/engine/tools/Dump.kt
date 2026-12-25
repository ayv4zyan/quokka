package app.quokka.engine.tools

import app.quokka.engine.convert.EpubConverter
import app.quokka.engine.model.Block
import app.quokka.engine.model.Code
import app.quokka.engine.model.Emphasis
import app.quokka.engine.model.ExternalTarget
import app.quokka.engine.model.Fallback
import app.quokka.engine.model.Formula
import app.quokka.engine.model.Heading
import app.quokka.engine.model.Image
import app.quokka.engine.model.InlineFormula
import app.quokka.engine.model.InlineImage
import app.quokka.engine.model.InternalTarget
import app.quokka.engine.model.Language
import app.quokka.engine.model.Link
import app.quokka.engine.model.NoteRef
import app.quokka.engine.model.Paragraph
import app.quokka.engine.model.Preformatted
import app.quokka.engine.model.Reading
import app.quokka.engine.model.RelativeSize
import app.quokka.engine.model.SceneBreak
import app.quokka.engine.model.SmallCaps
import app.quokka.engine.model.Strikethrough
import app.quokka.engine.model.Strong
import app.quokka.engine.model.StyledText
import app.quokka.engine.model.Subscript
import app.quokka.engine.model.Superscript
import app.quokka.engine.model.Table
import app.quokka.engine.model.TocEntry
import app.quokka.engine.model.Underline
import java.io.File

/**
 * Prints a converted book as readable text, to check the converter by eye.
 *
 *     ./gradlew :engine:dump --args="corpus/gutenberg/pg84.epub3.epub [chapter]"
 */
fun main(args: Array<String>) {
    val book = EpubConverter.convert(File(args[0]))
    val only = args.getOrNull(1)?.toIntOrNull()
    println("# ${book.metadata}")
    println("TOC:")
    fun toc(entries: List<TocEntry>, depth: Int) {
        for (entry in entries) {
            println("  ".repeat(depth + 1) + "${entry.title} -> ${entry.target}")
            toc(entry.children, depth + 1)
        }
    }
    toc(book.toc, 0)
    for (chapter in book.chapters) {
        if (only != null && chapter.index != only) continue
        println("\n==== chapter ${chapter.index} '${chapter.title}' ${chapter.source} linear=${chapter.linear} words=${chapter.wordCount}")
        chapter.blocks.forEachIndexed { i, block -> println("[$i] ${render(block)}") }
        chapter.notes.forEachIndexed { i, block -> println("[note $i] ${render(block)}") }
    }
}

private fun render(block: Block): String {
    val nesting = block.nesting.let { n ->
        buildString {
            repeat(n.quoteDepth) { append("> ") }
            repeat(n.listDepth) { append("  ") }
            n.marker?.let { append(it.label()).append(' ') }
        }
    }
    return nesting + when (block) {
        is Heading -> "H${block.level} ${text(block.text)}" + (block.lang?.let { " {lang=$it}" } ?: "")
        is Paragraph -> (if (block.align.name != "START") "{${block.align}} " else "") + text(block.text) + (block.lang?.let { " {lang=$it}" } ?: "")
        is Preformatted -> "PRE ${text(block.text)}"
        is Image -> "IMG ${block.source} '${block.alt}' ${block.width}x${block.height}" + size(block.size)
        is SceneBreak -> "* * *"
        is Table -> "TABLE " + block.rows.joinToString(" | ") { row -> row.cells.joinToString(" ; ") { text(it.text) } }
        is Formula -> "FORMULA ${block.text}" + (block.spoken?.let { " '$it'" } ?: "")
        is Fallback -> "FALLBACK ${block.kind} '${block.description.take(80)}' (${block.markup.length} chars)"
    }
}

private fun text(styled: StyledText): String {
    val opens = HashMap<Int, MutableList<String>>()
    val closes = HashMap<Int, MutableList<String>>()
    for (span in styled.spans) {
        val (open, close) = when (val style = span.style) {
            Emphasis -> "_" to "_"
            Strong -> "**" to "**"
            SmallCaps -> "{sc:" to "}"
            Underline -> "{u:" to "}"
            Strikethrough -> "~~" to "~~"
            Superscript -> "^(" to ")"
            Subscript -> "_(" to ")"
            Code -> "`" to "`"
            is Link -> "[" to when (val t = style.target) {
                is InternalTarget -> "](${t.range.chapter}:${t.range.start})"
                is ExternalTarget -> "](${t.url})"
            }
            is NoteRef -> "[^" to "->${style.target.chapter}:${style.target.stream}:${style.target.start}]"
            is Language -> "{${style.tag}:" to "}"
            is Reading -> "{" to "|${style.text}}"
            is InlineFormula -> "⟪" to "⟫"
            is InlineImage -> "<img ${style.source}${size(style.size)}" to ">"
        }
        opens.getOrPut(span.start) { mutableListOf() } += open
        closes.getOrPut(span.end) { mutableListOf() }.add(0, close)
    }
    return buildString {
        for (i in 0..styled.text.length) {
            closes[i]?.forEach { append(it) }
            opens[i]?.forEach { append(it) }
            if (i < styled.text.length) append(styled.text[i].let { if (it == '\n') '/' else it })
        }
    }
}

private fun size(size: RelativeSize?): String =
    size?.let { " {${it.width ?: "auto"} x ${it.height ?: "auto"} ${it.unit.name.lowercase()}, lift ${it.lift}}" }.orEmpty()
