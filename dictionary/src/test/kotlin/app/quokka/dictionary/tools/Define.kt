package app.quokka.dictionary.tools

import app.quokka.dictionary.TestDictionary

/**
 * Prints what the dictionary finds for each selection, to check lookups by eye.
 *
 *     ./gradlew :dictionary:define --args="running geese 'ice cream'"
 */
fun main(args: Array<String>) {
    for (selection in args) {
        val lookup = TestDictionary.dictionary.lookup(selection)
        if (lookup == null) {
            println("$selection: nothing\n")
            continue
        }
        println("$selection → ${lookup.query}")
        for (entry in lookup.entries) {
            println("  ${entry.headword}")
            for (sense in entry.senses) {
                println("    ${sense.partOfSpeech.name.lowercase()}: ${sense.definition}")
                for (example in sense.examples) println("      \"$example\"")
                if (sense.synonyms.isNotEmpty()) println("      = ${sense.synonyms.joinToString()}")
            }
        }
        println()
    }
}
