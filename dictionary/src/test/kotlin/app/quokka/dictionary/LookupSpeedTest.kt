package app.quokka.dictionary

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LookupSpeedTest {
    /** Every word of a real passage as a reader would select it, punctuation and all, plus the hardest cases. */
    private val selections = PASSAGE.split(Regex("\\s+")) + POLYSEMOUS + listOf("geese", "mothers-in-law", "ice creams", "café", "qwertyuiop")

    @Test
    fun `a lookup takes well under a millisecond after the first`() {
        val openNanos = measure { TestDictionary.open() }
        val dictionary = TestDictionary.open()
        val firstNanos = measure { dictionary.lookup("run") }
        repeat(WARMUP_ROUNDS) { selections.forEach { dictionary.lookup(it) } }

        val nanos = Array(selections.size) { LongArray(ROUNDS) }
        var senses = 0
        for (round in 0 until ROUNDS) {
            for ((index, selection) in selections.withIndex()) {
                val start = System.nanoTime()
                val lookup = dictionary.lookup(selection)
                nanos[index][round] = System.nanoTime() - start
                senses += lookup?.entries?.sumOf { it.senses.size } ?: 0
            }
        }

        val all = nanos.flatMap { it.asList() }.sorted()
        val medians = nanos.map { it.sorted()[ROUNDS / 2] }
        val slowest = selections.indices.maxBy { medians[it] }
        println(
            "Opening the dictionary: ${micros(openNanos)}. First lookup: ${micros(firstNanos)}. " +
                "Then ${all.size} lookups of ${selections.size} selections: median ${micros(all[all.size / 2])}, " +
                "p99 ${micros(all[all.size * 99 / 100])}, max ${micros(all.last())}. " +
                "Slowest selection: \"${selections[slowest]}\", median ${micros(medians[slowest])}.",
        )

        val found = selections.count { dictionary.lookup(it) != null }
        assertEquals(senses, ROUNDS * selections.sumOf { selection -> dictionary.lookup(selection)?.entries?.sumOf { it.senses.size } ?: 0 })
        assertTrue(found > selections.size / 2, "only $found of ${selections.size} selections were found")
        assertTrue(medians[slowest] < 250_000, "\"${selections[slowest]}\" takes ${micros(medians[slowest])}")
    }

    private fun measure(block: () -> Unit): Long {
        val start = System.nanoTime()
        block()
        return System.nanoTime() - start
    }

    private fun micros(nanos: Long) = "%.1f µs".format(nanos / 1000.0)

    private companion object {
        const val WARMUP_ROUNDS = 200
        const val ROUNDS = 200

        /** The words with the most senses in WordNet: the most text to decode. */
        val POLYSEMOUS = listOf("break", "cut", "run", "play", "make", "light", "set", "take", "go", "get", "give", "hold")

        const val PASSAGE = """It is a truth universally acknowledged, that a single man in possession of a good fortune,
must be in want of a wife. However little known the feelings or views of such a man may be on his first
entering a neighbourhood, this truth is so well fixed in the minds of the surrounding families, that he is
considered as the rightful property of some one or other of their daughters. “My dear Mr. Bennet,” said his
lady to him one day, “have you heard that Netherfield Park is let at last?” Mr. Bennet replied that he had not.
“But it is,” returned she; “for Mrs. Long has just been here, and she told me all about it.”"""
    }
}
