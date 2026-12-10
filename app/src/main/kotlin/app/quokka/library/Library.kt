package app.quokka.library

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import app.quokka.engine.position.Locator
import app.quokka.engine.position.Position

/** What Quokka remembers about the reader's books: which one was opened last, where each was left, and their highlights. */
class Library(context: Context) : SQLiteOpenHelper(context, "library.db", null, 2) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE books (
                id TEXT PRIMARY KEY,
                title TEXT NOT NULL,
                opened_at INTEGER NOT NULL,
                chapter INTEGER,
                block INTEGER,
                char_offset INTEGER,
                quote_before TEXT,
                quote_after TEXT
            )
            """.trimIndent(),
        )
        Highlights.create(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) Highlights.create(db)
    }

    /** Records that the reader opened book [id] now. */
    fun opened(id: String, title: String) {
        val values = ContentValues().apply {
            put("title", title)
            put("opened_at", System.currentTimeMillis())
        }
        val db = writableDatabase
        if (db.update("books", values, "id = ?", arrayOf(id)) == 0) {
            values.put("id", id)
            db.insert("books", null, values)
        }
    }

    /** The book opened most recently, or null before the first one. */
    fun lastOpened(): Shelved? = readableDatabase.query("books", arrayOf("id", "title"), null, null, null, null, "opened_at DESC", "1").use { cursor ->
        if (cursor.moveToFirst()) Shelved(cursor.getString(0), cursor.getString(1)) else null
    }

    fun position(id: String): Locator? = readableDatabase.query(
        "books",
        arrayOf("chapter", "block", "char_offset", "quote_before", "quote_after"),
        "id = ? AND chapter IS NOT NULL",
        arrayOf(id),
        null,
        null,
        null,
    ).use { cursor ->
        if (!cursor.moveToFirst()) return null
        Locator(Position(cursor.getInt(0), cursor.getInt(1), cursor.getInt(2)), cursor.getString(3), cursor.getString(4))
    }

    fun savePosition(id: String, locator: Locator) {
        val values = ContentValues().apply {
            put("chapter", locator.position.chapter)
            put("block", locator.position.block)
            put("char_offset", locator.position.offset)
            put("quote_before", locator.before)
            put("quote_after", locator.after)
        }
        writableDatabase.update("books", values, "id = ?", arrayOf(id))
    }

    data class Shelved(val id: String, val title: String)
}
