package app.quokka.library

import android.content.Intent
import java.util.Locale

internal const val ACTION_OPEN_BOOK = "app.quokka.action.OPEN_BOOK"
internal const val EXTRA_BOOK_ID = "app.quokka.extra.BOOK_ID"
internal const val MAX_BOOK_SHORTCUTS = 4

/** A launch from Recents restores the reading session instead of replaying its shortcut. */
internal inline fun shortcutBookId(action: String?, flags: Int, id: () -> String?): String? =
    if (action == ACTION_OPEN_BOOK && flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0) id()?.takeUnless { it.isBlank() } else null

internal data class BookMeta(val title: String, val coverPath: String?, val coverLastModified: Long?) {
    /** The whole title, where the launcher has room for it. */
    fun longLabel(appName: String) = title.trim().replace(WHITESPACE, " ").ifBlank { appName }

    /** The title without its subtitle, so a home screen shows "Frankenstein", not "Frankenstein; Or, T…". */
    fun shortLabel(appName: String) = longLabel(appName).let { whole -> whole.split(';', ':', limit = 2)[0].trim().ifBlank { whole } }
}

/**
 * The launcher needs only the order of recent books and the metadata it can show. Tapping the app
 * already opens the book read last, and a finished book is done with, so neither takes a shortcut:
 * every shortcut switches to another book in progress.
 */
internal data class ShortcutShelf(val recent: List<Pair<String, BookMeta>>, val books: Map<String, BookMeta>) {
    companion object {
        fun from(books: List<Shelved>, maxCount: Int): ShortcutShelf {
            val metadata = books.associate { it.id to BookMeta(it.title, it.cover?.path, it.cover?.lastModified()) }
            val opened = books.filter { it.openedAt != null }
                .sortedWith(compareByDescending<Shelved> { it.openedAt }.thenByDescending { it.addedAt }.thenBy { it.id })
            val resumed = opened.firstOrNull()?.takeUnless { it.finished }
            val recent = opened.asSequence()
                .filter { !it.finished && it !== resumed }
                .take(minOf(MAX_BOOK_SHORTCUTS, maxCount))
                .map { it.id to metadata.getValue(it.id) }
                .toList()
            return ShortcutShelf(recent, metadata)
        }
    }
}

internal enum class PinnedChange { DISABLE, ENABLE, UPDATE, KEEP }

internal fun BookMeta?.pinnedChange(published: BookMeta?, enabled: Boolean, labelsMatch: Boolean): PinnedChange = when {
    this == null -> PinnedChange.DISABLE
    !enabled -> PinnedChange.ENABLE
    this != published || !labelsMatch -> PinnedChange.UPDATE
    else -> PinnedChange.KEEP
}

/**
 * The first letter or digit, including ones outside the Basic Multilingual Plane. A leading English
 * article is skipped, as a library files its books, so "The Hobbit" and "The Odyssey" don't both get a T.
 */
internal fun monogram(title: String, locale: Locale = Locale.getDefault()): String? {
    val filed = title.replaceFirst(LEADING_ARTICLE, "")
    val first = filed.codePoints().filter(Character::isLetterOrDigit).findFirst()
    return if (first.isPresent) String(Character.toChars(first.asInt)).uppercase(locale) else null
}

private val WHITESPACE = Regex("\\s+")
private val LEADING_ARTICLE = Regex("^[^\\p{L}\\p{N}]*(the|an|a)\\s+(?=[^\\s]*[\\p{L}\\p{N}])", RegexOption.IGNORE_CASE)
