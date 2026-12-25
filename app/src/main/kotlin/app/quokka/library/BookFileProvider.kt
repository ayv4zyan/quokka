package app.quokka.library

import android.content.ClipData
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import app.quokka.MainActivity
import app.quokka.QuokkaApp
import java.io.File

/**
 * Hands a book's EPUB, or its highlights as a text file, to other apps. Every book is stored as `book.epub`, so the provider names
 * each by its title, which is what the receiving app shows and saves it as.
 */
class BookFileProvider : FileProvider() {
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
        val cursor = super.query(uri, projection, selection, selectionArgs, sortOrder)
        val name = uri.getQueryParameter(NAME) ?: return cursor
        return cursor.use { stored ->
            MatrixCursor(stored.columnNames, 1).apply {
                if (stored.moveToFirst()) {
                    addRow(
                        Array<Any?>(stored.columnCount) { column ->
                            when {
                                stored.getColumnName(column) == OpenableColumns.DISPLAY_NAME -> name
                                stored.getType(column) == Cursor.FIELD_TYPE_INTEGER -> stored.getLong(column)
                                stored.getType(column) == Cursor.FIELD_TYPE_NULL -> null
                                else -> stored.getString(column)
                            }
                        },
                    )
                }
            }
        }
    }

    companion object {
        private const val NAME = "name"
        private val UNSAFE = Regex("""[\\/:*?"<>|\p{Cntrl}]+""")

        /** A link to [book]'s EPUB that other apps can read once granted, named "Title.epub". */
        fun uri(context: Context, book: Shelved): Uri {
            val file = QuokkaApp.of(context).books.epub(book.id)
            return uri(context, file, book.title, "epub")
        }

        /** A link to [file] that other apps can read once granted, named "[title].[extension]". */
        fun uri(context: Context, file: File, title: String, extension: String): Uri {
            val name = title.replace(UNSAFE, " ").trim().take(MAX_NAME).ifEmpty { "book" }
            return getUriForFile(context, "${context.packageName}.books", file).buildUpon().appendQueryParameter(NAME, "$name.$extension").build()
        }

        private const val MAX_NAME = 120
    }
}

/** Offers [book]'s EPUB to the apps that can take it: a chat, mail, a drive. */
fun shareBook(context: Context, book: Shelved) {
    val uri = BookFileProvider.uri(context, book)
    val send = Intent(Intent.ACTION_SEND)
        .setType("application/epub+zip")
        .putExtra(Intent.EXTRA_STREAM, uri)
        .putExtra(Intent.EXTRA_TITLE, book.title)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    // The chooser shows the file too, so it gets the same grant.
    send.clipData = ClipData.newRawUri(book.title, uri)
    val chooser = Intent.createChooser(send, null)
        // Quokka opens books others send it, but sending one to itself would only add it again.
        .putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, arrayOf(ComponentName(context, MainActivity::class.java)))
    context.startActivity(chooser)
}
