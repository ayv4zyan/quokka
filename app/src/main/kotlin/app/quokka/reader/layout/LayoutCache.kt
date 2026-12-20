package app.quokka.reader.layout

import java.io.Closeable
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReferenceArray
import java.util.concurrent.locks.LockSupport

/**
 * Laid-out blocks of the stream at the current [BlockFactory].
 *
 * A background thread lays out the blocks around the screen before they scroll into view, about two
 * screens each way and further ahead during a fling, and forgets blocks far away. The main thread
 * lays out a block itself only when it isn't ready. Layout is deterministic, so a block has the
 * same height whichever thread laid it out.
 */
class LayoutCache(private val count: Int) : Closeable {
    /** One factory and the blocks it laid out. A new factory starts empty; old results are dropped. */
    private class Generation(val factory: BlockFactory, count: Int) {
        val layouts = AtomicReferenceArray<BlockLayout?>(count)
    }

    @Volatile
    private var generation: Generation? = null

    @Volatile
    private var closed = false

    // The latest prefetch request. The serial changes last, so a worker that sees it sees the rest.
    @Volatile private var requestIndex = 0
    @Volatile private var requestAhead = 0
    @Volatile private var requestBehind = 0
    @Volatile private var requestEvict = true
    private val requestSerial = AtomicInteger()

    private val worker = Thread(::work, "quokka-layout").apply {
        isDaemon = true
        start()
    }

    val factory: BlockFactory? get() = generation?.factory

    /** Starts over with [factory]; every block is laid out again. Main thread. */
    fun configure(factory: BlockFactory) {
        generation = Generation(factory, count)
    }

    /** Block [index], laid out now if the background thread hasn't reached it. Main thread. */
    fun get(index: Int): BlockLayout {
        val generation = checkNotNull(generation) { "LayoutCache used before configure" }
        return layout(generation, index)
    }

    /** Lays out blocks from [index] on until [ahead] pixels, and before it until [behind] pixels. Main thread. */
    fun prefetch(index: Int, ahead: Int, behind: Int, evict: Boolean = true) {
        requestIndex = index
        requestAhead = ahead
        requestBehind = behind
        requestEvict = evict
        requestSerial.incrementAndGet()
        LockSupport.unpark(worker)
    }

    private fun layout(generation: Generation, index: Int): BlockLayout {
        generation.layouts.get(index)?.let { return it }
        val layout = generation.factory.layout(index)
        return if (generation.layouts.compareAndSet(index, null, layout)) layout else generation.layouts.get(index) ?: layout
    }

    private fun work() {
        var handled = requestSerial.get()
        while (!closed) {
            val serial = requestSerial.get()
            val generation = generation
            if (serial == handled || generation == null || count == 0) {
                LockSupport.park(this)
                continue
            }
            handled = serial
            val index = requestIndex.coerceIn(0, count - 1)
            val ahead = requestAhead
            val behind = requestBehind
            val evict = requestEvict

            var end = index
            var pixels = 0
            while (end < count && pixels < ahead && requestSerial.get() == serial && this.generation === generation && !closed) {
                pixels += layout(generation, end++).height
            }
            var start = index
            pixels = 0
            while (start > 0 && pixels < behind && requestSerial.get() == serial && this.generation === generation && !closed) {
                pixels += layout(generation, --start).height
            }

            // A newer request moved the window, or a dual-viewport transition is keeping outgoing blocks alive.
            if (!evict || requestSerial.get() != serial || this.generation !== generation) continue
            // Forget blocks well outside the window: as far away again as the window is long.
            val keep = maxOf(end - start, MIN_KEEP)
            for (i in 0 until count) {
                if ((i < start - keep || i >= end + keep) && generation.layouts.get(i) != null) generation.layouts.set(i, null)
            }
        }
    }

    override fun close() {
        closed = true
        LockSupport.unpark(worker)
    }

    private companion object {
        const val MIN_KEEP = 32
    }
}
