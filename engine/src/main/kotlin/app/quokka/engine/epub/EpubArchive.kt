package app.quokka.engine.epub

import java.io.Closeable
import java.io.File
import java.io.IOException
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.zip.ZipException
import java.util.zip.ZipFile

/**
 * Read access to the files inside an EPUB, forgiving about how publishers spell paths:
 * backslashes, percent-encoding and wrong letter case all still find the file.
 */
class EpubArchive internal constructor(file: File, private var remaining: Long?) : Closeable {
    /** Pictures may be revisited indefinitely. Only conversion has a cumulative read budget. */
    constructor(file: File) : this(file, null)

    private val zip: ZipFile = try {
        ZipFile(file)
    } catch (e: ZipException) {
        throw EpubException.NotAnEpub("Not a ZIP archive", e)
    } catch (e: IOException) {
        throw EpubException.NotAnEpub("Can't read the file", e)
    }

    /** Normalized path -> real entry name. */
    private val entries: Map<String, String>
    private val entriesLowercase: Map<String, String>

    init {
        try {
            if (zip.size() > MAX_ENTRIES) throw EpubException.NotAnEpub("Too many ZIP entries")
            val paths = LinkedHashMap<String, String>()
            val lowercase = HashMap<String, String>()
            var characters = 0
            for (entry in zip.entries()) {
                if (entry.isDirectory) continue
                characters += entry.name.length
                if (characters > MAX_PATH_CHARS) throw EpubException.NotAnEpub("Too many ZIP path characters")
                val path = normalize(entry.name)
                paths[path] = entry.name
                lowercase[path.lowercase()] = entry.name
            }
            entries = paths
            entriesLowercase = lowercase
        } catch (e: Exception) {
            zip.close()
            throw e
        }
    }

    /** All file paths in the archive, normalized. */
    val paths: Set<String> get() = entries.keys

    /** Finds the real path for [path], or null if the archive doesn't contain it. */
    fun resolve(path: String): String? {
        val normalized = normalize(path)
        entries[normalized]?.let { return normalize(it) }
        val decoded = normalize(percentDecode(path))
        entries[decoded]?.let { return normalize(it) }
        entriesLowercase[normalized.lowercase()]?.let { return normalize(it) }
        entriesLowercase[decoded.lowercase()]?.let { return normalize(it) }
        return null
    }

    fun exists(path: String) = resolve(path) != null

    fun read(path: String): ByteArray? {
        val real = resolve(path) ?: return null
        val entry = zip.getEntry(entries.getValue(real)) ?: return null
        val budget = remaining
        val limit = if (budget == null) MAX_PICTURE_BYTES else minOf(MAX_DOCUMENT_BYTES, budget)
        if (entry.size !in 0L..limit) throw EpubException.NotAnEpub("Invalid entry size for $path")
        return try {
            zip.getInputStream(entry).use { input ->
                // Never grow a buffer on the strength of the stream. Check both short and
                // overlong output, even when the central directory claims a small size.
                val bytes = ByteArray(entry.size.toInt())
                var count = 0
                while (count < bytes.size) {
                    val read = input.read(bytes, count, bytes.size - count)
                    if (read < 0) throw EpubException.NotAnEpub("Truncated entry $path")
                    count += read
                }
                if (input.read() != -1) throw EpubException.NotAnEpub("Overlong entry $path")
                if (budget != null) remaining = budget - count
                bytes
            }
        } catch (e: IOException) {
            throw EpubException.NotAnEpub("Damaged entry $path", e)
        }
    }

    override fun close() = zip.close()

    companion object {
        private const val MAX_ENTRIES = 16_384
        private const val MAX_PATH_CHARS = 2_000_000
        private const val MAX_DOCUMENT_BYTES = 8L * 1024 * 1024
        private const val MAX_PICTURE_BYTES = 32L * 1024 * 1024

        fun normalize(path: String): String {
            val parts = ArrayDeque<String>()
            for (part in path.replace('\\', '/').split('/')) {
                when (part) {
                    "", "." -> Unit
                    ".." -> parts.removeLastOrNull()
                    else -> parts.addLast(part)
                }
            }
            return parts.joinToString("/")
        }

        fun percentDecode(path: String): String = try {
            URLDecoder.decode(path.replace("+", "%2B"), StandardCharsets.UTF_8)
        } catch (_: IllegalArgumentException) {
            path
        }

        /** Directory part of [path], with a trailing slash, or "" at the root. */
        fun directoryOf(path: String): String = path.substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }

        /**
         * Resolves [href] (as written in a document at [base]) to an archive path and fragment.
         * Returns null for links that leave the book.
         */
        fun resolveHref(base: String, href: String): Pair<String, String?>? {
            val trimmed = href.trim()
            if (trimmed.isEmpty()) return null
            if (isExternal(trimmed)) return null
            val fragment = trimmed.substringAfter('#', "").takeIf { '#' in trimmed }?.let(::percentDecode)
            val pathPart = trimmed.substringBefore('#').substringBefore('?')
            if (pathPart.isEmpty()) return normalize(base) to fragment
            val joined = if (pathPart.startsWith('/')) pathPart else directoryOf(base) + pathPart
            return normalize(percentDecode(joined)) to fragment
        }

        fun isExternal(href: String): Boolean {
            val scheme = href.substringBefore(':', "")
            if (scheme.isEmpty() || scheme.length > 12) return false
            if (!scheme.all { it.isLetterOrDigit() || it == '+' || it == '-' || it == '.' }) return false
            return runCatching { URI(href).isAbsolute }.getOrDefault(true)
        }
    }
}
