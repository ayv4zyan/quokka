package app.quokka.pace

import app.quokka.engine.text.TextStats
import app.quokka.reader.chrome.Place
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ReadingPaceTest {
    private val place = Place(0, 2300, 23000, 0, 0)

    @Test
    fun exactMinuteBoundaries() {
        for (n in listOf(-1, 0, 1, 229, 230, 231, 460, 461, Int.MAX_VALUE)) {
            assertEquals(TextStats.minutes(n), Rate().minutes(n))
        }
        assertEquals(1, Rate(69_000).minutes(200))
        assertEquals(2, Rate(69_000).minutes(201))
    }

    @Test
    fun fragmentsCarryOverAndOutliersDoNotSetThePace() {
        var pace = ReadingPace()
        repeat(2) {
            pace = pace.advance(60, 20_000, place, true)
            pace = pace.advance(90, 30_000, place, true)
        }
        assertEquals(listOf(Rate(76667), Rate(76667)), pace.recent)
        assertEquals(Rates(), pace.rates)
        pace = pace.advance(400, 45_000, place, true)
        assertEquals(Rate(63_000), pace.rates.chapter)
        assertEquals(0, pace.elapsed)
        assertEquals(0, pace.words)
        repeat(4) { pace = pace.advance(300, 45_000, place, false) }
        assertEquals(5, pace.recent.size)
        assertEquals(Rate(63_000), pace.rates.chapter)
        // No catch-up on reveal or on a partial group.
        pace = pace.shown(0, 11, 105).advance(75, 15_000, place, true)
        assertEquals(Rate(63_000), pace.rates.chapter)
        pace = pace.advance(225, 30_000, place, true)
        assertEquals(Rate(59_850), pace.rates.chapter)
    }

    @Test
    fun slowReadingAndContinuousSmallScrollsCountButRepeatedPausesDoNot() {
        val initial = ReadingPace()
        var idle = initial
        repeat(15) { idle = idle.advance(1, 9_000, place, true) }
        assertEquals(initial, idle)
        val active = initial.advance(40, 15_000, place, true)
        assertEquals(active, active.advance(1, 89_000, place, true))
        assertEquals(active, active.advance(5, 499, place, true))
        assertEquals(listOf(Rate(460_000)), initial.advance(45, 90_000, place, true).recent)
        var small = initial
        repeat(90) { small = small.advance(1, 500, place, true) }
        assertEquals(listOf(Rate(115_000)), small.recent)
    }

    @Test
    fun eachVisibleLabelOnlyRenewsItsOwnLimit() {
        val initial = ReadingPace().shown(0, 10, 100)
        var pace = initial
        repeat(8) {
            val left = 23000 - (it + 1) * 75
            pace = pace.advance(75, 45_000, place.copy(wordsLeftInBook = left), true)
            pace = pace.shown(0, 11, null)
            assertEquals(initial.bookSeen, pace.bookSeen)
            assertTrue(pace.rates.book.minutes(left) <= 105)
        }
        assertEquals(pace.chapterSeen, pace.shown(-1, null, 105).chapterSeen)
        assertEquals(null, pace.shown(1, null, 105).chapterSeen)
    }

    @Test
    fun everyHiddenUpdateRespectsTheLastVisibleAnswer() {
        val initial = ReadingPace().shown(0, 10, 100)
        var slow = initial
        var fast = initial
        repeat(30) {
            slow = slow.advance(100, 45_000, place, true)
            fast = fast.advance(400, 45_000, place, true)
        }
        assertEquals(11, slow.rates.chapter.minutes(2300))
        assertEquals(105, slow.rates.book.minutes(23000))
        assertEquals(9, fast.rates.chapter.minutes(2300))
        assertEquals(95, fast.rates.book.minutes(23000))
        assertEquals(initial.chapterSeen, slow.chapterSeen)
        val next = slow.advance(100, 45_000, place.copy(section = 1), true)
        assertEquals(null, next.chapterSeen)
        assertEquals(initial.bookSeen, next.bookSeen)
        assertTrue(next.rates.chapter.ticks > slow.rates.chapter.ticks)
        assertEquals(null, next.navigated().bookSeen)
    }

    @Test
    fun unevenReadingNearTheLastShownPaceDoesNotMoveTheBookClock() {
        val long = place.copy(wordsLeftInBook = 92_000)
        val initial = ReadingPace().shown(0, 10, 400)
        for (counts in listOf(listOf(160, 190, 160), listOf(190, 160, 190))) {
            val pace = counts.fold(initial) { current, words -> current.advance(words, 45_000, long, true) }
            assertEquals(Rate(), pace.rates.book)
            assertTrue(pace.rates.chapter != Rate())
            assertEquals(3, pace.recent.size)
        }
        // A small but consistent change still counts. A subsequent mixed group
        // returns toward the last visible rate, without resetting that reference.
        var pace = initial
        repeat(3) { pace = pace.advance(160, 45_000, long, true) }
        assertEquals(405, pace.rates.book.minutes(long.wordsLeftInBook))
        pace = pace.advance(190, 45_000, long, true)
        assertEquals(initial.rates.book, pace.rates.book)
        assertEquals(initial.bookSeen, pace.bookSeen)
    }

    @Test
    fun stabilityUsesTheDisplayedBookRateAndIncludesTheExactTenPercentBoundaryAsEvidence() {
        val learned = Rate(69_000)
        val initial = ReadingPace(rates = Rates(book = learned)).shown(0, 10, 115)
        fun withMedian(ms: Int): ReadingPace {
            val pace = initial.advance(200, 50_000, place, true).advance(200, 74_000, place, true)
            return pace.advance(200, ms, place, true)
        }
        assertEquals(learned, withMedian(65_999).rates.book)
        assertEquals(learned, withMedian(54_001).rates.book)
        assertTrue(withMedian(66_000).rates.book.ticks > learned.ticks)
        assertTrue(withMedian(54_000).rates.book.ticks < learned.ticks)
    }

    @Test
    fun aLongBookNeedsFourConsistentGroupsAndSeveralHiddenStepsToMoveBeyondFiveMinutes() {
        val long = place.copy(wordsLeftInBook = 92_000)
        var slow = ReadingPace().shown(0, 10, 400)
        var fast = slow
        for (correction in listOf(0, 0, 5, 10, 12, 12, 12)) {
            slow = slow.advance(90, 45_000, long, true)
            fast = fast.advance(300, 45_000, long, true)
            assertEquals(400 + correction, slow.rates.book.minutes(long.wordsLeftInBook))
            assertEquals(400 - correction, fast.rates.book.minutes(long.wordsLeftInBook))
        }
        assertEquals(11, slow.rates.chapter.minutes(long.wordsLeft))
        assertEquals(9, fast.rates.chapter.minutes(long.wordsLeft))
        // When the evidence reverses, walk back to the old bound in steps of at most five.
        repeat(3) { slow = slow.advance(300, 45_000, long, true) }
        assertEquals(407, slow.rates.book.minutes(long.wordsLeftInBook))
        slow = slow.advance(300, 45_000, long, true)
        assertEquals(402, slow.rates.book.minutes(long.wordsLeftInBook))
    }

    @Test
    fun aSplitHistoryAndSmallDifferencesKeepTheOrdinaryLimit() {
        val long = place.copy(wordsLeftInBook = 46_000)
        fun corrected(words: List<Int>): Int {
            var pace = ReadingPace().shown(0, 10, 200)
            for (count in words) pace = pace.advance(count, 45_000, long, true)
            return pace.rates.book.minutes(long.wordsLeftInBook)
        }
        assertEquals(205, corrected(listOf(90, 300, 90, 300, 90)))
        assertEquals(205, corrected(List(5) { 160 }))
        assertEquals(208, corrected(listOf(90, 300, 90, 90, 90)))
        assertEquals(192, corrected(List(5) { 300 }))
    }

    @Test
    fun anEarlierTopLineCannotForceAChangeAwayFromTheLearnedPace() {
        val fastest = Rate(23_000)
        val seen = Glance(100, fastest)
        assertEquals(fastest, fastest.toward(Rate(), 64_000, seen, 5))
        assertEquals(fastest, fastest.toward(fastest, 64_000, seen, 5))
    }

    @Test
    fun finalSectionAndNearEndNeverShowMoreThanTheWholeBook() {
        val rates = Rates(Rate(100_000), Rate(55_000))
        val near = place.copy(wordsLeftInBook = 2400)
        assertEquals(rates.book.minutes(2400), rates.chapterMinutes(near, last = false))
        assertEquals(rates.book.minutes(23000), rates.chapterMinutes(place, last = true))
        assertEquals(0, rates.chapterMinutes(place.copy(wordsLeft = 0, wordsLeftInBook = 0), last = true))
    }

    @Test
    fun correctionLimitsHoldWithIrregularGlancesAndProgress() {
        val random = Random(718)
        repeat(500) {
            var pace = ReadingPace()
            var left = 90_000
            repeat(100) {
                if (random.nextInt(4) == 0) pace = pace.shown(0, pace.rates.chapter.minutes(left), pace.rates.book.minutes(left))
                val count = random.nextInt(10, 451)
                left -= count
                val old = pace.rates
                pace = pace.advance(count, 45_000, place.copy(wordsLeft = left, wordsLeftInBook = left), true)
                fun check(rate: Rate, before: Rate, seen: Glance?, bound: Int) {
                    assertTrue(kotlin.math.abs(rate.ticks - before.ticks) <= before.ticks / 20)
                    if (seen == null) return
                    assertTrue(rate.minutes(left) <= seen.minutes + bound)
                    assertTrue(rate.minutes(left) >= seen.rate.minutes(left) - bound)
                }
                check(pace.rates.chapter, old.chapter, pace.chapterSeen, 1)
                val limit = ((pace.bookSeen?.minutes ?: 0) / 25).coerceIn(5, 12)
                check(pace.rates.book, old.book, pace.bookSeen, limit)
                assertTrue(kotlin.math.abs(pace.rates.book.minutes(left) - old.book.minutes(left)) <= 5)
            }
        }
    }
}
