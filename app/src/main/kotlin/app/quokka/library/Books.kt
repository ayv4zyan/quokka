package app.quokka.library

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import app.quokka.engine.convert.EpubConverter
import app.quokka.engine.epub.EpubArchive
import app.quokka.engine.epub.EpubException
import app.quokka.engine.model.Book
import app.quokka.engine.position.Contents
import app.quokka.engine.position.ReadingStream
import app.quokka.engine.position.WordIndex
import app.quokka.engine.search.BookSearch
import app.quokka.engine.storage.BookCodec
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.DigestInputStream
import java.security.MessageDigest
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * A book being read: its converted form, and its EPUB, open for pictures while reading. It is
 * opened off the main thread, which also counts its words, so time left is known from the first frame.
 */
class OpenBook(val id: String, val book: Book, val archive: EpubArchive) : Closeable {
    val stream = ReadingStream(book)
    val words = WordIndex(stream)
    val contents = Contents(stream)

    /** The book's text folded for search; built on first use, which the reader makes in the background once the book shows. */
    val search by lazy { BookSearch(stream, contents) }

    override fun close() = archive.close()
}

/**
 * The reader's books on disk. Each book lives in `books/<sha256 of the file>/`: the EPUB as
 * `book.epub`, its conversion as `book.qk` and its cover thumbnail as `cover.webp`. Naming books by
 * content makes adding the same file twice a no-op.
 */
class Books(private val root: File) {
    /** Copies [input] into storage and returns the book's id. Adding a book that is already stored keeps the stored copy. */
    @Throws(IOException::class)
    fun add(input: InputStream): String {
        root.mkdirs()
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
            remove(id)
            throw e
        }
        return OpenBook(id, book, EpubArchive(epub(id)))
    }

    fun exists(id: String) = epub(id).exists()

    /** The ids of every book stored. */
    fun ids(): List<String> = root.listFiles { file -> file.isDirectory }?.map { it.name }.orEmpty()

    /** The stored EPUB of book [id], as the reader added it. */
    fun epub(id: String) = File(File(root, id), "book.epub")

    /**
     * Decodes [book]'s cover picture once into a small thumbnail beside it, so the library draws
     * covers without opening books. Returns null when the book has no cover picture Android can read.
     */
    fun thumbnail(book: OpenBook): File? {
        val source = book.book.metadata.coverImage ?: return null
        val bytes = try {
            book.archive.read(source)
        } catch (_: EpubException) {
            null
        } ?: return null
        val bitmap = try {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
                val scale = min(1f, min(COVER_WIDTH.toFloat() / info.size.width, COVER_HEIGHT.toFloat() / info.size.height))
                decoder.setTargetSize((info.size.width * scale).roundToInt().coerceAtLeast(1), (info.size.height * scale).roundToInt().coerceAtLeast(1))
                // Compressing reads the pixels back, which a hardware bitmap doesn't allow.
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
        } catch (_: IOException) {
            return null
        }
        val target = File(File(root, book.id), COVER)
        return try {
            write(target) { output -> if (!bitmap.compress(Bitmap.CompressFormat.WEBP_LOSSY, COVER_QUALITY, output)) throw IOException("Can't encode the cover") }
            target
        } catch (_: IOException) {
            null
        } finally {
            bitmap.recycle()
        }
    }

    /** Deletes book [id]: its EPUB, its conversion and its cover. */
    fun remove(id: String) {
        File(root, id).deleteRecursively()
    }

    /** Deletes the copies and conversions left unfinished when the process died. Only while nothing is being added. */
    fun discardUnfinished() {
        root.listFiles { file -> file.name.startsWith(INCOMING) }?.forEach { it.delete() }
        for (id in ids()) File(root, id).listFiles { file -> file.name.endsWith(".part") }?.forEach { it.delete() }
    }

    private fun stored(id: String): Book? {
        val file = converted(id)
        if (!file.exists()) return null
        return BookCodec.decode(file.readBytes())
    }

    private fun store(id: String, book: Book) {
        val bytes = BookCodec.encode(book)
        write(converted(id)) { it.write(bytes) }
    }

    /**
     * Writes [target] whole or not at all, through a file of its own renamed into place. A book
     * converted twice at once, from the picker and from another app, never mixes the two writes.
     */
    private fun write(target: File, content: (OutputStream) -> Unit) {
        val temp = File.createTempFile(target.name, ".part", target.parentFile)
        try {
            temp.outputStream().use(content)
            if (!temp.renameTo(target)) throw IOException("Can't store $target")
        } finally {
            temp.delete()
        }
    }

    private fun converted(id: String) = File(File(root, id), "book.qk")

    private companion object {
        const val INCOMING = "incoming"
        const val COVER = "cover.webp"

        /** Big enough for the largest cover the library draws, on the densest screens. */
        const val COVER_WIDTH = 480
        const val COVER_HEIGHT = 720
        const val COVER_QUALITY = 90
    }
}
