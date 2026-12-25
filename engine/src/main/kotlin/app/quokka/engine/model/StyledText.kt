package app.quokka.engine.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Plain text plus style ranges. Maps directly to Android's styled text.
 *
 * An [InlineFormula] covers the formula written on one line. Inline images are the object replacement character U+FFFC covered by an [InlineImage] span.
 */
@Serializable
data class StyledText(
    val text: String,
    val spans: List<Span> = emptyList(),
) {
    companion object {
        const val OBJECT_REPLACEMENT = '\uFFFC'
    }
}

/** A style over `text[start, end)`. */
@Serializable
data class Span(val start: Int, val end: Int, val style: SpanStyle)

@Serializable
sealed interface SpanStyle

@Serializable @SerialName("emphasis") data object Emphasis : SpanStyle
@Serializable @SerialName("strong") data object Strong : SpanStyle
@Serializable @SerialName("small-caps") data object SmallCaps : SpanStyle
@Serializable @SerialName("underline") data object Underline : SpanStyle
@Serializable @SerialName("strikethrough") data object Strikethrough : SpanStyle
@Serializable @SerialName("superscript") data object Superscript : SpanStyle
@Serializable @SerialName("subscript") data object Subscript : SpanStyle
@Serializable @SerialName("code") data object Code : SpanStyle

@Serializable
@SerialName("link")
data class Link(val target: LinkTarget) : SpanStyle

/** A reference to a footnote or endnote. The reader sees the note in a sheet, without leaving the text. */
@Serializable
@SerialName("note-ref")
data class NoteRef(val target: BlockRange) : SpanStyle

/** Text in a language other than its block's. Used for hyphenation and the dictionary. */
@Serializable
@SerialName("language")
data class Language(val tag: String) : SpanStyle

@Serializable
@SerialName("inline-image")
data class InlineImage(val source: String, val alt: String = "", val size: RelativeSize? = null) : SpanStyle

/**
 * The small reading set beside characters, as Japanese furigana and Chinese pinyin (HTML ruby): [text]
 * says how the characters it covers are read. It is not part of the block's own text, so search,
 * selection and positions see only the words. Readings never overlap.
 */
@Serializable
@SerialName("reading")
data class Reading(val text: String) : SpanStyle

@Serializable
sealed interface LinkTarget

@Serializable
@SerialName("internal")
data class InternalTarget(val range: BlockRange) : LinkTarget

@Serializable
@SerialName("external")
data class ExternalTarget(val url: String) : LinkTarget

internal fun Span.internalTarget(): BlockRange? = when (val style = style) {
    is NoteRef -> style.target
    is Link -> (style.target as? InternalTarget)?.range
    else -> null
}
