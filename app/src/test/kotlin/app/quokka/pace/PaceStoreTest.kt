package app.quokka.pace

import app.quokka.reader.chrome.Place
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.io.RandomAccessFile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

class PaceStoreTest {
    private val id = "a".repeat(64)
    private val disk = CoroutineScope(Dispatchers.Unconfined)

    @Test
    fun restartRestoresRatesGlancesAndIncompleteGroups(@TempDir dir: File) {
        val store = PaceStore(dir, disk)
        val place = Place(1, 1800, 18000, 0, 0)
        val record = store.record(id)
        repeat(6) { record.update(record.value.advance(112, 45_000, place, true)) }
        record.update(record.value.shown(1, 8, 80).advance(30, 15_000, place, true))
        val fresh = PaceStore(dir, disk)
        fresh.load(setOf(id))
        fresh.restore(id)
        val saved = fresh.record(id)
        assertEquals(record.value, saved.value)
        assertEquals(5, saved.value.recent.size)
        assertEquals(15_000, saved.value.elapsed)
        assertEquals(0, saved.value.advance(100, 30_000, place, true).elapsed)
    }

    @Test
    fun reopeningCannotRenewTheCorrectionAllowance(@TempDir dir: File) {
        val place = Place(0, 2300, 92_000, 0, 0)
        val initial = PaceStore(dir, disk).record(id)
        initial.update(ReadingPace().shown(0, 10, 400))
        repeat(4) { initial.update(initial.value.advance(90, 45_000, place, true)) }
        assertEquals(410, initial.value.rates.book.minutes(place.wordsLeftInBook))
        val fresh = PaceStore(dir, disk)
        fresh.load(setOf(id))
        fresh.restore(id)
        val restored = fresh.record(id)
        repeat(4) { restored.update(restored.value.advance(90, 45_000, place, true)) }
        assertEquals(412, restored.value.rates.book.minutes(place.wordsLeftInBook))
        assertEquals(400, restored.value.bookSeen?.minutes)
    }

    @Test
    fun openingOneBookLeavesOtherRecordsUnreadAndDeletionWinsOverQueuedLoads(@TempDir dir: File) {
        val other = "b".repeat(64)
        val original = PaceStore(dir, disk)
        val learned = ReadingPace(rates = Rates(Rate(64_000), Rate(63_000)))
        for (key in listOf(id, other)) original.record(key).update(learned)
        val fresh = PaceStore(dir, disk)
        fresh.load(setOf(id, other))
        assertNull(fresh.rate(id))
        assertEquals(learned.rates.book, fresh.restore(id))
        assertEquals(learned, fresh.record(id).value)
        assertNull(fresh.rate(other))
        fresh.forget(other)
        assertEquals(Rate(), fresh.restore(other))
        assertEquals(ReadingPace(), fresh.record(other).value)
        assertFalse(File(dir, other).exists())
    }

    @Test
    fun removalAndOrphanCleanupInvalidateDelayedUpdates(@TempDir dir: File) {
        val store = PaceStore(dir, disk)
        val stale = store.record(id)
        stale.update(ReadingPace(words = 2, elapsed = 3000))
        store.forget(id)
        val current = store.record(id)
        stale.update(ReadingPace(words = 4, elapsed = 3000))
        assertFalse(File(dir, id).exists())
        assertEquals(ReadingPace(), current.value)
        current.update(ReadingPace(words = 2, elapsed = 3000))
        PaceStore(dir, disk).load(emptySet())
        assertFalse(File(dir, id).exists())
    }

    @Test
    fun anOldIdleSampleCannotSkewTheRestoredMedian(@TempDir dir: File) {
        val original = PaceStore(dir, disk)
        original.record(id).update(ReadingPace(recent = List(3) { Rate() }))
        RandomAccessFile(File(dir, id), "rw").use {
            it.seek(it.length() - 4)
            it.writeInt(89_000 * 230)
        }
        val fresh = PaceStore(dir, disk)
        fresh.load(setOf(id))
        assertEquals(Rate(), fresh.restore(id))
        assertEquals(ReadingPace(), fresh.record(id).value)
    }

    @Test
    fun missingTruncatedOrIncompatibleFilesUseDefaultAndFailuresStayLocal(@TempDir dir: File) {
        val file = File(dir, id)
        for (data in listOf(byteArrayOf(), byteArrayOf(0, 0, 0, 1, 0), byteArrayOf(0, 0, 0, 99))) {
            file.writeBytes(data)
            val fresh = PaceStore(dir, disk)
            fresh.load(setOf(id))
            fresh.restore(id)
            assertEquals(ReadingPace(), fresh.record(id).value)
        }
        file.writeText("not a directory")
        val failed = PaceStore(file, disk)
        failed.record(id).update(ReadingPace(words = 20, elapsed = 3000))
        assertEquals("not a directory", file.readText())
    }
}
