package app.quokka.dictionary.tools

import app.quokka.dictionary.Dictionary
import app.quokka.dictionary.PartOfSpeech.NOUN
import app.quokka.dictionary.Ranking
import app.quokka.dictionary.Sense
import app.quokka.dictionary.WordContext
import java.nio.channels.FileChannel
import java.nio.file.Path

/** Paired sentences with broad intended meanings. Two suitable definitions
 * can both count here. This diagnostic is separate from exact-sense accuracy. */
internal class Reading(val passage: String, vararg val prefixes: String) {
    fun accepts(sense: Sense) = sense.partOfSpeech == NOUN && prefixes.any(sense.definition::startsWith)
}

internal val readings = listOf(
    Reading("By sunset the last shift had left the steel [plant].", "buildings for carrying"),
    Reading("The leaves of the [plant] wilted in the hot sun.", "(botany) a living"),
    Reading("The choir needed another [bass] for the concert.", "an adult male singer", "the lowest adult male singing"),
    Reading("They caught a [bass] in the lake before breakfast.", "any of various North American", "nontechnical name"),
    Reading("A [crane] hoisted the concrete beam onto the roof.", "lifts and moves"),
    Reading("A [crane] stood on one leg in the shallow marsh.", "large long-necked"),
    Reading("The chess [club] elected a new president.", "a formal association"),
    Reading("The golfer selected a [club] from the bag.", "golf equipment"),
    Reading("A strong [current] carried the canoe downstream.", "a steady flow"),
    Reading("No [current] reached the broken circuit.", "a flow of electricity"),
    Reading("The [court] overturned the judge's ruling.", "an assembly"),
    Reading("The tennis players walked onto the [court].", "a specially marked"),
    Reading("He lit the lantern with his last [match].", "lighter consisting", "a burning piece"),
    Reading("Rain delayed the final [match] of the tournament.", "a formal contest"),
    Reading("The surgeon examined the damaged [organ].", "a fully differentiated"),
    Reading("In the cathedral she played a hymn on the [organ].", "wind instrument", "(music) an electronic", "a free-reeded"),
    Reading("The brass [key] turned in the lock.", "metal device"),
    Reading("One black [key] on the piano was stuck.", "a lever"),
    Reading("Every [spring] the cherry trees bloom.", "the season of growth"),
    Reading("They filled their bottles at a mountain [spring].", "a natural flow", "a point at which water"),
    Reading("The cat chased a [mouse] across the kitchen.", "any of numerous small rodents"),
    Reading("He moved the [mouse] to position the cursor.", "a hand-operated electronic"),
    Reading("A [bat] flew out of the cave at dusk.", "nocturnal mouselike"),
    Reading("The batter gripped the [bat] with both hands.", "a club used for hitting"),
)

fun main(args: Array<String>) {
    val dictionary = FileChannel.open(Path.of(args.single())).use { Dictionary(it.map(FileChannel.MapMode.READ_ONLY, 0, it.size())) }
    var before = 0
    var after = 0
    var shown = 0
    for (reading in readings) {
        val word = reading.passage.substringAfter('[').substringBefore(']')
        val start = reading.passage.indexOf('[')
        val text = reading.passage.replace("[", "").replace("]", "")
        val context = WordContext.around(text, start, start + word.length)
        val plain = checkNotNull(dictionary.lookup(word))
        val senses = plain.entries.flatMap { it.senses }
        check(reading.prefixes.all { prefix -> senses.any { it.definition.startsWith(prefix) && it.partOfSpeech == NOUN } }) { text }
        val previous = dictionary.rank(plain, context, Ranking.HYBRID).entries.first()
        val entry = checkNotNull(dictionary.lookup(word, context)).entries.first()
        if (reading.accepts(previous.senses.first())) before++
        if (entry.compactSenses().any(reading::accepts)) shown++
        if (reading.accepts(entry.senses.first())) {
            after++
        } else {
            println("Miss: ${reading.passage} → ${entry.senses.first().definition}")
        }
    }
    println("Paired reading examples: ${readings.size} selections, first $before to $after, compact $shown")
}
