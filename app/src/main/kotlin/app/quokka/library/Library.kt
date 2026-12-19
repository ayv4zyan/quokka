package app.quokka.library

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.DatabaseErrorHandler
import android.database.DatabaseUtils
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteOpenHelper
import androidx.core.database.sqlite.transaction
import app.quokka.engine.position.Locator
import app.quokka.engine.position.Position
import app.quokka.pace.Rate
import app.quokka.reader.viewport.ReadingPlace
import app.quokka.reader.viewport.ReadingState
import org.json.JSONArray
import org.json.JSONException
import java.io.File

/**
 * A book in the library, as the library screen draws it. Everything here comes from the database,
 * so drawing the library never reads an EPUB.
 */
data class Shelved(
    val id: String,
    val title: String,
    /** The book's authors as the reader sees them, or null when the book names none. */
    val author: String?,
    val description: String?,
    /** The cover thumbnail, or null for a book without a cover picture. */
    val cover: File?,
    /** Words in the book's reading stream; null for a book stored before the library counted them, until it is described. */
    val words: Int?,
    /** Words before the reader's place. */
    val wordsRead: Int,
    /** The end of the book shows at the reader's place: they read it to the end. */
    val finished: Boolean,
    /** When the reader last opened the book, or null when they never have. */
    val openedAt: Long?,
    /** When the book was last added. Adding it again brings it to the top. */
    val addedAt: Long,
    val bookRate: Rate? = Rate(),
) {
    /** Reading time left in the book, or null while its words aren't counted. */
    val minutesLeft: Int? get() = words?.let { bookRate?.minutes(it - wordsRead) }
}

/** What the library shows about a book, read once from its converted form when it is added. */
class BookFacts(val title: String, val author: String?, val description: String?, val cover: File?, val words: Int)

/** What Quokka remembers about the reader's books: what each is, where each was left, which was read last, and their highlights. */
class Library(context: Context, name: String = "library.db") :
    SQLiteOpenHelper(context, name, null, 5, Quarantine(context.noBackupFilesDir)) {
    // A process can die after SQLite recreates the database but before the shelf finishes
    // indexing the EPUBs. Keep the marker across restarts, outside both backup transports.
    private val rebuild = File(context.noBackupFilesDir, "$name.rebuild")
    val needsRebuild: Boolean get() = rebuild.exists()

    fun rebuilt() {
        rebuild.delete()
    }

    override fun onCreate(db: SQLiteDatabase) {
        createBooks(db, BOOKS)
        Highlights.create(db)
        if (!rebuild.isDirectory && !rebuild.mkdir()) throw SQLiteException("Can't mark library for rebuilding")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) Highlights.create(db)
        if (oldVersion < 3) {
            // Version 3 describes each book for the library; a book never opened has no opened time.
            createBooks(db, "books_v3")
            db.execSQL(
                """
                INSERT INTO books_v3 (id, title, added_at, opened_at, chapter, block, char_offset, quote_before, quote_after)
                SELECT id, title, opened_at, opened_at, chapter, block, char_offset, quote_before, quote_after FROM $BOOKS
                """.trimIndent(),
            )
            db.execSQL("DROP TABLE $BOOKS")
            db.execSQL("ALTER TABLE books_v3 RENAME TO $BOOKS")
        }
        if (oldVersion == 3) {
            db.execSQL("ALTER TABLE $BOOKS ADD COLUMN line_offset INTEGER")
            db.execSQL("ALTER TABLE $BOOKS ADD COLUMN controls_hidden INTEGER NOT NULL DEFAULT 0")
        }
        if (oldVersion in 3..4) db.execSQL("ALTER TABLE $BOOKS ADD COLUMN return_path TEXT")
    }

    /** Records what book [id] is. A book new to the library arrives at the top. */
    fun describe(id: String, facts: BookFacts, added: Boolean = false) {
        val values = ContentValues().apply {
            put("title", facts.title)
            put("author", facts.author)
            put("description", facts.description)
            put("cover", facts.cover?.path)
            put("words", facts.words)
            if (added) put("added_at", System.currentTimeMillis())
        }
        val db = writableDatabase
        db.transaction {
            if (update(BOOKS, values, "id = ?", arrayOf(id)) == 0) {
                values.put("id", id)
                values.put("added_at", System.currentTimeMillis())
                insertOrThrow(BOOKS, null, values)
            }
        }
    }

    /** Brings book [id] to the top of the library, as adding it again does. Returns false when it isn't in the library. */
    fun touch(id: String): Boolean {
        val values = ContentValues().apply { put("added_at", System.currentTimeMillis()) }
        return writableDatabase.update(BOOKS, values, "id = ?", arrayOf(id)) > 0
    }

    /** Records that the reader opened book [id] now. */
    fun opened(id: String) {
        val values = ContentValues().apply { put("opened_at", System.currentTimeMillis()) }
        writableDatabase.update(BOOKS, values, "id = ?", arrayOf(id))
    }

    fun position(id: String): ReadingState? = readableDatabase.query(
        BOOKS,
        arrayOf("chapter", "block", "char_offset", "quote_before", "quote_after", "line_offset", "controls_hidden", "return_path"),
        "id = ? AND chapter IS NOT NULL",
        arrayOf(id),
        null,
        null,
        null,
    ).use { cursor ->
        if (!cursor.moveToFirst()) return null
        val locator = Locator(Position(cursor.getInt(0), cursor.getInt(1), cursor.getInt(2)), cursor.getString(3), cursor.getString(4))
        val place = ReadingPlace(locator, if (cursor.isNull(5)) null else cursor.getInt(5), controlsHidden = cursor.getInt(6) != 0)
        readState(place, cursor.getString(7))
    }

    /**
     * Remembers [state] as the reader's place in book [id], with [wordsRead] words before it. The
     * book is [finished] when the end of the book shows at that place.
     */
    fun savePosition(id: String, state: ReadingState, wordsRead: Int, finished: Boolean) {
        val place = state.place
        val locator = place.locator
        val values = ContentValues().apply {
            put("chapter", locator.position.chapter)
            put("block", locator.position.block)
            put("char_offset", locator.position.offset)
            put("quote_before", locator.before)
            put("quote_after", locator.after)
            put("line_offset", place.lineOffset)
            put("controls_hidden", if (place.controlsHidden) 1 else 0)
            put("return_path", state.returnPath())
            put("words_read", wordsRead)
            put("finished", if (finished) 1 else 0)
        }
        writableDatabase.update(BOOKS, values, "id = ?", arrayOf(id))
    }

    // Current place and return path change in one SQLite update, including the last pop.
    private fun ReadingState.returnPath(): String? {
        if (returns.isEmpty()) return null
        val path = JSONArray().put(place.fromSearch)
        // Keep the SQLite row well within a cursor window even after prolonged exploration.
        for (origin in returns.takeLast(MAX_SAVED_JUMPS)) {
            val locator = origin.locator
            val position = locator.position
            path.put(
                JSONArray().put(position.chapter).put(position.block).put(position.offset)
                    .put(locator.before).put(locator.after).put(origin.lineOffset)
                    .put(origin.controlsHidden).put(origin.fromSearch),
            )
        }
        return path.toString()
    }

    private fun readState(place: ReadingPlace, encoded: String?): ReadingState {
        if (encoded == null) return ReadingState(place)
        return try {
            val path = JSONArray(encoded)
            val returns = buildList {
                for (i in 1 until path.length()) {
                    val item = path.getJSONArray(i)
                    val position = Position(item.getInt(0), item.getInt(1), item.getInt(2))
                    val locator = Locator(position, item.getString(3), item.getString(4))
                    add(ReadingPlace(locator, if (item.isNull(5)) null else item.getInt(5), item.getBoolean(6), item.getBoolean(7)))
                }
            }
            ReadingState(place.copy(fromSearch = path.getBoolean(0)), returns)
        } catch (_: JSONException) {
            // A damaged return path must never prevent opening the saved line.
            ReadingState(place)
        }
    }

    /** The book opened most recently, or null before the first one. */
    fun lastOpened(): Shelved? = query("opened_at IS NOT NULL", "opened_at DESC", limit = "1").firstOrNull()

    /** Every book, the most recently read or added first. */
    fun shelf(): List<Shelved> = query(null, "MAX(IFNULL(opened_at, 0), added_at) DESC")

    operator fun contains(id: String): Boolean = DatabaseUtils.queryNumEntries(readableDatabase, BOOKS, "id = ?", arrayOf(id)) > 0

    fun ids(): Set<String> = readableDatabase.query(BOOKS, arrayOf("id"), null, null, null, null, null).use { cursor ->
        buildSet { while (cursor.moveToNext()) add(cursor.getString(0)) }
    }

    /** Books stored before the library described them. */
    fun undescribed(): List<String> = readableDatabase.query(BOOKS, arrayOf("id"), "words IS NULL", null, null, null, null).use { cursor ->
        buildList { while (cursor.moveToNext()) add(cursor.getString(0)) }
    }

    /** Forgets book [id] and the reader's place in it. Its highlights belong to [Highlights.removeBook]. */
    fun remove(id: String) {
        writableDatabase.delete(BOOKS, "id = ?", arrayOf(id))
    }

    private fun query(selection: String?, order: String, limit: String? = null): List<Shelved> =
        readableDatabase.query(BOOKS, SHELVED, selection, null, null, null, order, limit).use { cursor ->
            buildList { while (cursor.moveToNext()) add(cursor.shelved()) }
        }

    private fun Cursor.shelved() = Shelved(
        id = getString(0),
        title = getString(1),
        author = getString(2),
        description = getString(3),
        cover = getString(4)?.let(::File),
        words = if (isNull(5)) null else getInt(5),
        wordsRead = getInt(6),
        finished = getInt(7) != 0,
        openedAt = if (isNull(8)) null else getLong(8),
        addedAt = getLong(9),
    )

    private companion object {
        const val MAX_SAVED_JUMPS = 256
        const val BOOKS = "books"
        val SHELVED = arrayOf("id", "title", "author", "description", "cover", "words", "words_read", "finished", "opened_at", "added_at")

        fun createBooks(db: SQLiteDatabase, name: String) {
            db.execSQL(
                """
                CREATE TABLE $name (
                    id TEXT PRIMARY KEY,
                    title TEXT NOT NULL,
                    author TEXT,
                    description TEXT,
                    cover TEXT,
                    words INTEGER,
                    words_read INTEGER NOT NULL DEFAULT 0,
                    finished INTEGER NOT NULL DEFAULT 0,
                    added_at INTEGER NOT NULL,
                    opened_at INTEGER,
                    chapter INTEGER,
                    block INTEGER,
                    char_offset INTEGER,
                    quote_before TEXT,
                    quote_after TEXT,
                    line_offset INTEGER,
                    controls_hidden INTEGER NOT NULL DEFAULT 0,
                    return_path TEXT
                )
                """.trimIndent(),
            )
        }
    }
}

/** Only SQLite's own corruption report can move a database aside. The framework retries open. */
private class Quarantine(private val root: File) : DatabaseErrorHandler {
    override fun onCorruption(dbObj: SQLiteDatabase) {
        val file = File(dbObj.path ?: throw SQLiteException("Missing database path"))
        if (dbObj.isOpen) dbObj.close()
        val directory = File(root, "${file.name}.corrupt-${System.currentTimeMillis()}")
        if (!directory.mkdir()) throw SQLiteException("Can't quarantine ${file.name}")
        // Move the main file last, so a failed move can never leave a new database with old journals.
        for (suffix in listOf("-journal", "-wal", "-shm", "")) {
            val source = File(file.path + suffix)
            if (source.exists() && !source.renameTo(File(directory, source.name))) {
                throw SQLiteException("Can't quarantine ${source.name}")
            }
        }
    }
}
