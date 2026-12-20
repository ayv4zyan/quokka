package app.quokka.library

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.PersistableBundle
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import app.quokka.MainActivity
import app.quokka.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.launch

/** Keeps the launcher shortcuts in step with the library, away from the reader's disk work. */
class BookShortcuts(private val context: Context, shelf: () -> Shelf) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val icons by lazy { ShortcutIcons(context) }
    private val activity = ComponentName(context, MainActivity::class.java)
    private val appName get() = context.getString(R.string.app_name)

    init {
        scope.launch {
            val maxCount = ShortcutManagerCompat.getMaxShortcutCountPerActivity(context)
            shelf().state
                .mapNotNull { it.books }
                .distinctUntilChanged { old, new ->
                    old.size == new.size && old.indices.all { i ->
                        val a = old[i]
                        val b = new[i]
                        a.id == b.id && a.title == b.title && a.cover?.path == b.cover?.path &&
                            a.finished == b.finished && a.openedAt == b.openedAt && a.addedAt == b.addedAt
                    }
                }
                .mapNotNull { books -> ShortcutShelf.from(books, maxCount) }
                .distinctUntilChanged()
                .collectLatest { sync(it) }
        }
    }

    /** Opening a book in Quokka counts as using its shortcut, too. */
    fun reportUsed(id: String) {
        scope.launch { ShortcutManagerCompat.reportShortcutUsed(context, id) }
    }

    private suspend fun sync(shelf: ShortcutShelf) {
        val dynamic = shelf.recent.mapIndexed { rank, (id, book) -> shortcut(id, book, rank) }
        var published = ShortcutManagerCompat.setDynamicShortcuts(context, dynamic)
        var reconciled = reconcilePinned(shelf)
        // Android can throttle writes while the app is in the background. Retry the latest shelf.
        var attempt = 0
        while ((!published || !reconciled) && attempt++ < MAX_RETRIES) {
            delay(RETRY_MS)
            if (!published) published = ShortcutManagerCompat.setDynamicShortcuts(context, dynamic)
            if (!reconciled) reconciled = reconcilePinned(shelf)
        }
    }

    private fun reconcilePinned(shelf: ShortcutShelf): Boolean {
        val removed = mutableListOf<String>()
        val enable = mutableListOf<ShortcutInfoCompat>()
        val updates = mutableListOf<ShortcutInfoCompat>()
        val removedMessage = context.getString(R.string.shortcut_book_removed)
        for (pinned in ShortcutManagerCompat.getShortcuts(context, ShortcutManagerCompat.FLAG_MATCH_PINNED)) {
            val book = shelf.books[pinned.id]
            val labelsMatch = book != null &&
                pinned.shortLabel.toString() == book.shortLabel(appName) && pinned.longLabel?.toString() == book.longLabel(appName)
            when (val change = book.pinnedChange(pinned.extras?.bookMeta(), pinned.isEnabled, labelsMatch)) {
                PinnedChange.DISABLE -> if (pinned.isEnabled || pinned.disabledMessage?.toString() != removedMessage) removed += pinned.id
                PinnedChange.ENABLE, PinnedChange.UPDATE -> {
                    val update = shortcut(pinned.id, shelf.books.getValue(pinned.id), rank = null)
                    if (change == PinnedChange.ENABLE) enable += update
                    updates += update
                }
                PinnedChange.KEEP -> Unit
            }
        }
        if (removed.isNotEmpty()) ShortcutManagerCompat.disableShortcuts(context, removed, removedMessage)
        if (enable.isNotEmpty()) ShortcutManagerCompat.enableShortcuts(context, enable)
        return updates.isEmpty() || ShortcutManagerCompat.updateShortcuts(context, updates)
    }

    private fun shortcut(id: String, book: BookMeta, rank: Int?): ShortcutInfoCompat {
        return ShortcutInfoCompat.Builder(context, id)
            .setActivity(activity)
            .setIntent(Intent(context, MainActivity::class.java).setAction(ACTION_OPEN_BOOK).putExtra(EXTRA_BOOK_ID, id))
            .setShortLabel(book.shortLabel(appName))
            .setLongLabel(book.longLabel(appName))
            .apply { if (rank != null) setRank(rank) }
            .setIcon(icons.of(id, book))
            .setExtras(PersistableBundle().apply {
                putString(TITLE, book.title)
                putString(COVER, book.coverPath)
                book.coverLastModified?.let { putLong(COVER_MODIFIED, it) }
            })
            .build()
    }

    /** Android retains the published metadata with the shortcut even when Quokka's process dies. */
    private fun PersistableBundle.bookMeta(): BookMeta? {
        val title = getString(TITLE) ?: return null
        return BookMeta(title, getString(COVER), getLong(COVER_MODIFIED).takeIf { containsKey(COVER_MODIFIED) })
    }

    private companion object {
        const val TITLE = "title"
        const val COVER = "cover"
        const val COVER_MODIFIED = "cover_modified"
        const val RETRY_MS = 60_000L
        const val MAX_RETRIES = 3
    }
}
