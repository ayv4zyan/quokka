package app.quokka.pace

import app.quokka.engine.text.TextStats
import app.quokka.reader.chrome.Place

// One millisecond is 230 ticks so the default pace and its minute boundaries are exact.
private const val TICKS_PER_MS = TextStats.WORDS_PER_MINUTE
private const val MINUTE = 60_000L * TICKS_PER_MS
internal const val GROUP_MS = 45_000
internal const val MAX_GAP_MS = 90_000
internal const val HISTORY = 5
private const val USUAL_BOOK_LIMIT = 5
private const val MAX_BOOK_LIMIT = 12
private const val FASTEST_MS_PER_WORD = 100
private const val SLOWEST_MS_PER_WORD = 2_000

// Reject traversal and long pauses followed by a nudge. Allow a brief pause in a
// fragment, but require the whole group to represent sustained progress (30–600 wpm).
internal fun plausiblePace(words: Int, ms: Long, pause: Int = 10_000): Boolean =
    ms in words.toLong() * FASTEST_MS_PER_WORD..words.toLong() * SLOWEST_MS_PER_WORD + pause

/** Time per word. All products involving word counts use Long, including for very large books. */
@JvmInline
value class Rate(val ticks: Int = 60_000) {
    init {
        require(ticks in FASTEST_MS_PER_WORD * TICKS_PER_MS..SLOWEST_MS_PER_WORD * TICKS_PER_MS)
    }

    fun minutes(words: Int): Int = if (words <= 0) 0 else
        ((words.toLong() * ticks + MINUTE - 1) / MINUTE).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()

    internal fun toward(target: Rate, words: Int, seen: Glance?, limit: Int, stepMinutes: Int? = null): Rate {
        if (words <= 0) return this
        val step = if (stepMinutes == null) ticks / 20L else minOf(ticks / 20L, stepMinutes * MINUTE / words)
        var low = ticks - step
        var high = ticks + step
        if (seen != null) {
            // A reflow or weaker evidence can leave the current rate outside
            // these bounds. Allow a gradual return without forcing a jump.
            val floor = seen.rate.ticks - limit * MINUTE / words
            val ceiling = (seen.minutes.toLong() + limit) * MINUTE / words
            low = maxOf(low, minOf(ticks.toLong(), floor))
            high = minOf(high, maxOf(ticks.toLong(), ceiling))
        }
        return Rate(target.ticks.toLong().coerceIn(low, high).toInt())
    }
}

/** Last stable answer actually exposed to the reader. Hidden corrections never move this bound. */
internal data class Glance(val minutes: Int, val rate: Rate, val section: Int = -1) {
    init {
        require(minutes > 0 && section >= -1)
    }
}

internal data class Rates(val chapter: Rate = Rate(), val book: Rate = Rate()) {
    fun chapterMinutes(place: Place, last: Boolean): Int {
        val total = book.minutes(place.wordsLeftInBook)
        return if (last) total else minOf(chapter.minutes(place.wordsLeft), total)
    }
}

/** The complete durable state for a single book. No times of day, gesture history or passages. */
internal data class ReadingPace(
    val rates: Rates = Rates(),
    val chapterSeen: Glance? = null,
    val bookSeen: Glance? = null,
    val recent: List<Rate> = emptyList(),
    val words: Int = 0,
    val elapsed: Int = 0,
) {
    init {
        require(recent.size <= HISTORY && elapsed in 0 until GROUP_MS && words in 0..elapsed)
        require((words == 0) == (elapsed == 0))
        require(chapterSeen == null || chapterSeen.section >= 0)
        require(bookSeen == null || bookSeen.section == -1)
    }

    fun shown(section: Int, chapter: Int?, book: Int?): ReadingPace = copy(
        chapterSeen = when {
            chapter != null && chapter > 0 -> Glance(chapter, rates.chapter, section)
            section < 0 || chapterSeen?.section == section -> chapterSeen
            else -> null
        },
        bookSeen = if (book != null && book > 0) Glance(book, rates.book) else bookSeen,
    )

    fun navigated() = copy(chapterSeen = null, bookSeen = null)

    private fun bookRate(wordsLeft: Int, median: Rate, sorted: List<Int>): Rate {
        var target = median
        var limit = USUAL_BOOK_LIMIT
        if (bookSeen != null) {
            val reference = bookSeen.rate.ticks
            // A few uneven scrolls can shift a long book by minutes. If the
            // samples straddle the displayed pace and the median is close,
            // keep that pace. A consistent small change can still take effect.
            val mixed = sorted.first() < reference && sorted.last() > reference
            if (mixed && kotlin.math.abs(median.ticks - reference) * 10 < reference) {
                target = bookSeen.rate
            }
            // Four groups at least 10% to the same side justify a wider correction.
            val slower = sorted.count { it * 10 >= reference * 11 }
            val faster = sorted.count { it * 10 <= reference * 9 }
            if (slower >= 4 || faster >= 4) {
                limit = (bookSeen.minutes / 25).coerceIn(USUAL_BOOK_LIMIT, MAX_BOOK_LIMIT) // 4% rounded down
            }
        }
        return rates.book.toward(target, wordsLeft, bookSeen, limit, stepMinutes = USUAL_BOOK_LIMIT)
    }

    fun advance(count: Int, duration: Int, place: Place, hidden: Boolean): ReadingPace {
        require(duration in 1..MAX_GAP_MS && count in 1..duration)
        if (!plausiblePace(count, duration.toLong())) return this
        val total = words + count
        val ms = elapsed + duration
        val sameSection = chapterSeen?.takeIf { it.section == place.section }
        if (ms < GROUP_MS) return copy(words = total, elapsed = ms, chapterSeen = sameSection)
        if (!plausiblePace(total, ms.toLong(), pause = 0)) return copy(words = 0, elapsed = 0, chapterSeen = sameSection)
        val sample = Rate((ms * TICKS_PER_MS + total / 2) / total)
        val history = (recent + sample).takeLast(HISTORY)
        val next = if (hidden && history.size >= 3) {
            val sorted = history.map { it.ticks }.sorted()
            val target = Rate((sorted[(sorted.size - 1) / 2] + sorted[sorted.size / 2]) / 2)
            Rates(
                rates.chapter.toward(target, place.wordsLeft, sameSection, 1),
                bookRate(place.wordsLeftInBook, target, sorted),
            )
        } else rates
        return copy(rates = next, chapterSeen = sameSection, recent = history, words = 0, elapsed = 0)
    }
}
