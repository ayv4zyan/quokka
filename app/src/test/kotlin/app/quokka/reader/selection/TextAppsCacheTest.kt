package app.quokka.reader.selection

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class TextAppsCacheTest {
    private fun emptyApps(canTranslate: Boolean = false) = TextApps(translator = null, systemTranslate = canTranslate, others = emptyList())

    @Test
    fun `queries once and reuses the cached apps`() = runBlocking {
        val calls = AtomicInteger()
        val first = emptyApps(canTranslate = true)
        val cache = TextAppsCache(
            locales = { "en-US" },
            load = {
                calls.incrementAndGet()
                first
            },
        )
        assertNull(cache.peek(72))
        assertSame(first, cache.get(72))
        assertSame(first, cache.peek(72))
        assertSame(first, cache.get(72))
        cache.warm(72)
        assertEquals(1, calls.get())
    }

    @Test
    fun `concurrent requests share one in-flight query`() = runBlocking {
        val calls = AtomicInteger()
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val result = emptyApps(canTranslate = true)
        val cache = TextAppsCache(
            locales = { "en-US" },
            load = {
                calls.incrementAndGet()
                started.countDown()
                assertTrue(release.await(5, TimeUnit.SECONDS))
                result
            },
            scope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
        )
        cache.warm(72)
        assertTrue(started.await(5, TimeUnit.SECONDS))
        val waiters = List(4) { async { cache.get(72) } }
        release.countDown()
        for (got in waiters.awaitAll()) assertSame(result, got)
        assertEquals(1, calls.get())
    }

    @Test
    fun `a different icon size or locale queries again`() = runBlocking {
        val calls = AtomicInteger()
        var locale = "en-US"
        val cache = TextAppsCache(
            locales = { locale },
            load = {
                calls.incrementAndGet()
                emptyApps()
            },
        )
        cache.get(72)
        assertEquals(1, calls.get())
        cache.get(96)
        assertEquals(2, calls.get())
        locale = "fr-FR"
        cache.get(96)
        assertEquals(3, calls.get())
    }

    @Test
    fun `refresh updates in the background without blocking cached reads`() = runBlocking {
        val first = emptyApps(canTranslate = false)
        val second = emptyApps(canTranslate = true)
        val calls = AtomicInteger()
        val refreshStarted = CountDownLatch(1)
        val releaseRefresh = CountDownLatch(1)
        val cache = TextAppsCache(
            locales = { "en-US" },
            load = {
                if (calls.incrementAndGet() == 1) {
                    first
                } else {
                    refreshStarted.countDown()
                    assertTrue(releaseRefresh.await(5, TimeUnit.SECONDS))
                    second
                }
            },
            scope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
        )
        assertSame(first, cache.get(72))
        cache.refresh(72)
        assertTrue(refreshStarted.await(5, TimeUnit.SECONDS))
        // While refresh is still running, selections immediately get the previous cached result.
        assertSame(first, cache.get(72))
        releaseRefresh.countDown()
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (cache.peek(72) !== second && System.nanoTime() < deadline) Thread.sleep(10)
        assertSame(second, cache.get(72))
        assertEquals(2, calls.get())
    }

    @Test
    fun `a failed query does not poison later lookups`() = runBlocking {
        val calls = AtomicInteger()
        val recovered = emptyApps(canTranslate = true)
        val cache = TextAppsCache(
            locales = { "en-US" },
            load = {
                if (calls.incrementAndGet() == 1) error("transient")
                recovered
            },
        )
        assertFailsWith<IllegalStateException> { cache.get(72) }
        assertSame(recovered, cache.get(72))
        assertEquals(2, calls.get())
    }
}
