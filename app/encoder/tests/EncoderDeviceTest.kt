package app.quokka

import android.os.Bundle
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.quokka.dictionary.WordContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EncoderDeviceTest {
    @Test
    fun installedEncoderScoresTheSelectedOccurrenceAndReportsLatency() {
        val instrumentation = Device.instrumentation
        val dictionary = QuokkaApp.of(instrumentation.targetContext).dictionary
        val samples = listOf(
            "She deposited money at the [bank] by the river bank.",
            "She deposited money at the bank by the river [bank].",
            "The young woman walked to the store for a [pound] of butter before it closed for the night.",
            "He moved the [mouse] to position the cursor.",
            "In the cathedral she played a hymn on the [organ].",
            "The boat was moving slowly in the [current] when the wind picked up again.",
            "She [played] the piano every night.",
            "The [court] overturned the judge's ruling.",
        ).map { Triple(it.replace("[", "").replace("]", ""), it.indexOf('['), it.substringAfter('[').substringBefore(']')) }
        val times = mutableListOf<Long>()
        val definitions = mutableListOf<String>()
        repeat(25) { round ->
            for ((text, start, word) in samples) {
                val begin = System.nanoTime()
                val context = WordContext.around(text, start, start + word.length)
                val entry = checkNotNull(dictionary.lookup(word, context)).entries.first()
                if (round >= 5) times += (System.nanoTime() - begin) / 1000
                assertEquals(entry.senses.first(), entry.compactSenses().first())
                if (round == 0) definitions += entry.senses.first().definition
            }
        }
        times.sort()
        val report = "Encoder warm lookup, ${times.size} samples, median ${times[times.size / 2]} µs, p95 ${times[times.size * 95 / 100]} µs"
        instrumentation.sendStatus(0, Bundle().apply { putString("stream", "\n$report\n${definitions.take(2)}\n") })
        assertTrue(definitions[0], "financial institution" in definitions[0])
        assertTrue(definitions[1], "sloping land" in definitions[1])
    }
}
