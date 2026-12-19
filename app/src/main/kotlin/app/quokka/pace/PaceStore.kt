package app.quokka.pace

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.ConcurrentHashMap

/**
 * One small binary record per book outside both backup transports. The UI owns edits. Shelf
 * loads/removes records and commits snapshots on its serial disk dispatcher. A deleted record
 * loses its identity even if an identical EPUB is immediately added again.
 */
internal class PaceStore(private val folder: File, private val disk: CoroutineScope) {
    private val records = ConcurrentHashMap<String, Record>()
    private val pending = ConcurrentHashMap.newKeySet<String>()

    inner class Record internal constructor(val id: String, initial: ReadingPace) {
        @Volatile
        var value = initial
            private set

        fun update(next: ReadingPace): Boolean {
            if (next == value || records[id] !== this) return false
            value = next
            disk.launch {
                if (records[id] === this@Record && value === next) write(id, next)
            }
            return true
        }
    }

    /** Never read on the UI thread or let an uninitialized record overwrite saved learning. */
    fun record(id: String): Record = records.computeIfAbsent(id) {
        check(it !in pending)
        Record(it, ReadingPace())
    }

    /** Null means the tile must wait for its saved answer before displaying a time. */
    fun rate(id: String): Rate? = if (id in pending) null else records[id]?.value?.rates?.book ?: Rate()

    /** Index names only. Opening one book should never read the other books' histories. */
    fun load(ids: Set<String>) {
        for (id in folder.list().orEmpty()) {
            if (id !in ids || !id.matches(BOOK_ID)) {
                File(folder, id).delete()
            } else if (!records.containsKey(id)) {
                pending.add(id)
            }
        }
    }

    /** Called on the serial disk dispatcher before opening a book or showing a library tile. */
    fun restore(id: String): Rate {
        if (id in pending) {
            val file = File(folder, id)
            val pace = try {
                file.inputStream().buffered().use { DataInputStream(it).readPace() }
            } catch (_: IOException) {
                null
            } catch (_: IllegalArgumentException) {
                file.delete()
                null
            }
            records[id] = Record(id, pace ?: ReadingPace())
            pending.remove(id)
        }
        return records[id]?.value?.rates?.book ?: Rate()
    }

    fun forget(id: String) {
        pending.remove(id)
        records.remove(id)
        if (id.matches(BOOK_ID)) File(folder, id).delete()
    }

    private fun write(id: String, pace: ReadingPace) {
        if (!id.matches(BOOK_ID)) return
        val temp = File(folder, "$id.tmp")
        try {
            folder.mkdirs()
            temp.outputStream().buffered().use { stream ->
                with(DataOutputStream(stream)) {
                    writeInt(VERSION)
                    writeInt(pace.rates.chapter.ticks)
                    writeInt(pace.rates.book.ticks)
                    for (seen in listOf(pace.chapterSeen, pace.bookSeen)) {
                        writeBoolean(seen != null)
                        if (seen != null) {
                            writeInt(seen.minutes)
                            writeInt(seen.rate.ticks)
                            writeInt(seen.section)
                        }
                    }
                    writeInt(pace.words)
                    writeInt(pace.elapsed)
                    writeInt(pace.recent.size)
                    for (rate in pace.recent) writeInt(rate.ticks)
                }
            }
            Files.move(temp.toPath(), File(folder, id).toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: IOException) {
            // A failed estimate write must never make the library unavailable.
            temp.delete()
        }
    }

    private fun DataInputStream.readPace(): ReadingPace {
        require(readInt() == VERSION)
        val rates = Rates(Rate(readInt()), Rate(readInt()))
        fun glance() = if (readBoolean()) Glance(readInt(), Rate(readInt()), readInt()) else null
        val chapter = glance()
        val book = glance()
        val words = readInt()
        val ms = readInt()
        val count = readInt()
        require(count in 0..HISTORY)
        val recent = List(count) { Rate(readInt()) }
        require(read() == -1)
        return ReadingPace(rates, chapter, book, recent, words, ms)
    }

    private companion object {
        const val VERSION = 1
        val BOOK_ID = Regex("[0-9a-f]{64}")
    }
}
