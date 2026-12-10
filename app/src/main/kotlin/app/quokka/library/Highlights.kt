package app.quokka.library

import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.core.database.sqlite.transaction
import app.quokka.engine.position.Locator
import app.quokka.engine.position.Position

/**
 * A passage the reader highlighted. Its ends are locators, so it finds its text again after the
 * book is converted by a newer engine. [id] is made by the app, so a highlight is whole before it
 * reaches the disk.
 */
data class Highlight(val id: String, val start: Locator, val end: Locator, val text: String)

/** The reader's highlights, in the library's database. */
class Highlights(private val database: SQLiteOpenHelper) {
    /** Every highlight in book [bookId], oldest first. */
    fun inBook(bookId: String): List<Highlight> = database.readableDatabase.query(
        TABLE,
        COLUMNS,
        "book_id = ?",
        arrayOf(bookId),
        null,
        null,
        "created_at",
    ).use { cursor ->
        buildList { while (cursor.moveToNext()) add(cursor.highlight()) }
    }

    /** Stores [highlight] in book [bookId] in place of the highlights [replaced], all at once. */
    fun add(bookId: String, highlight: Highlight, replaced: Collection<String>) {
        database.writableDatabase.transaction {
            for (id in replaced) delete(TABLE, "id = ?", arrayOf(id))
            insertOrThrow(TABLE, null, highlight.values(bookId))
        }
    }

    fun remove(id: String) {
        database.writableDatabase.delete(TABLE, "id = ?", arrayOf(id))
    }

    /** Forgets every highlight in book [bookId]. */
    fun removeBook(bookId: String) {
        database.writableDatabase.delete(TABLE, "book_id = ?", arrayOf(bookId))
    }

    private fun Highlight.values(bookId: String) = ContentValues().apply {
        put("id", id)
        put("book_id", bookId)
        put("created_at", System.currentTimeMillis())
        put("text", text)
        putLocator("start", start)
        putLocator("end", end)
    }

    private fun ContentValues.putLocator(prefix: String, locator: Locator) {
        put("${prefix}_chapter", locator.position.chapter)
        put("${prefix}_block", locator.position.block)
        put("${prefix}_offset", locator.position.offset)
        put("${prefix}_before", locator.before)
        put("${prefix}_after", locator.after)
    }

    private fun Cursor.highlight() = Highlight(
        id = getString(0),
        start = Locator(Position(getInt(1), getInt(2), getInt(3)), getString(4), getString(5)),
        end = Locator(Position(getInt(6), getInt(7), getInt(8)), getString(9), getString(10)),
        text = getString(11),
    )

    companion object {
        private const val TABLE = "highlights"
        private val COLUMNS = arrayOf(
            "id",
            "start_chapter", "start_block", "start_offset", "start_before", "start_after",
            "end_chapter", "end_block", "end_offset", "end_before", "end_after",
            "text",
        )

        /** Adds the highlights table to the library's database; version 2 of its schema. */
        fun create(db: SQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE $TABLE (
                    id TEXT PRIMARY KEY,
                    book_id TEXT NOT NULL,
                    created_at INTEGER NOT NULL,
                    text TEXT NOT NULL,
                    start_chapter INTEGER NOT NULL,
                    start_block INTEGER NOT NULL,
                    start_offset INTEGER NOT NULL,
                    start_before TEXT NOT NULL,
                    start_after TEXT NOT NULL,
                    end_chapter INTEGER NOT NULL,
                    end_block INTEGER NOT NULL,
                    end_offset INTEGER NOT NULL,
                    end_before TEXT NOT NULL,
                    end_after TEXT NOT NULL
                )
                """.trimIndent(),
            )
            db.execSQL("CREATE INDEX highlights_by_book ON $TABLE (book_id)")
        }
    }
}
