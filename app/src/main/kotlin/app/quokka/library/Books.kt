package app.quokka.library

import app.quokka.engine.convert.EpubConverter
import app.quokka.engine.epub.EpubArchive
import app.quokka.engine.epub.EpubException
import app.quokka.engine.model.Book
import app.quokka.engine.position.Contents
import app.quokka.engine.position.ReadingStream
import app.quokka.engine.position.WordIndex
import app.quokka.engine.storage.BookCodec
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.DigestInputStream
import java.security.MessageDigest

/**
 * A book being read: its converted form, and its EPUB, open for pictures while reading. It is
 * opened off the main thread, which also counts its words, so time left is known from the first frame.
 */
class OpenBook(val id: String, val book: Book, val archive: EpubArchive) : Closeable {
    val stream = ReadingStream(book)
    val words = WordIndex(stream)
    val contents = Contents(stream)

    override fun close() = archive.close()
}

/**
 * The reader's books on disk. Each book lives in `books/<sha256 of the file>/`: the EPUB as
 * `book.epub` and its conversion as `book.qk`. Naming books by content makes adding the same file
 * twice a no-op.
 */
class Books(private val root: File) {
    /** Copies [input] into storage and returns the book's id. Adding a book that is already stored keeps the stored copy. */
    @Throws(IOException::class)
    fun add(input: InputStream): String {
        root.mkdirs()
        // A copy cut short when the process died is never finished; books are added one at a time.
        root.listFiles { file -> file.name.startsWith(INCOMING) }?.forEach { it.delete() }
        val incoming = File.createTempFile(INCOMING, ".epub", root)
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            DigestInputStream(input, digest).use { source -> incoming.outputStream().use { source.copyTo(it) } }
            val id = digest.digest().joinToString("") { "%02x".format(it) }
            val epub = epub(id)
            if (!epub.exists()) {
                epub.parentFile!!.mkdirs()
                if (!incoming.renameTo(epub)) throw IOException("Can't store $epub")
            }
            return id
        } finally {
            incoming.delete()
        }
    }

    /**
     * Opens a stored book. Its conversion is loaded when there is a current one; otherwise
     * [converting] is called and the EPUB is converted and the result stored. A file that can't be
     * read as a book is removed again.
     *
     * @throws EpubException when the EPUB can't be read as a book.
     */
    @Throws(IOException::class, EpubException::class)
    fun open(id: String, converting: () -> Unit = {}): OpenBook {
        val book = stored(id) ?: try {
            converting()
            EpubConverter.convert(epub(id)).also { store(id, it) }
        } catch (e: EpubException) {
            File(root, id).deleteRecursively()
            throw e
        }
        return OpenBook(id, book, EpubArchive(epub(id)))
    }

    fun exists(id: String) = epub(id).exists()

    private fun stored(id: String): Book? {
        val file = converted(id)
        if (!file.exists()) return null
        return BookCodec.decode(file.readBytes())
    }

    private fun store(id: String, book: Book) {
        val target = converted(id)
        val temp = File(target.parentFile, "book.qk.part")
        temp.writeBytes(BookCodec.encode(book))
        if (!temp.renameTo(target)) temp.delete()
    }

    private fun epub(id: String) = File(File(root, id), "book.epub")

    private fun converted(id: String) = File(File(root, id), "book.qk")

    private companion object {
        const val INCOMING = "incoming"
    }
}
