package app.quokka.dictionary.compiler

import app.quokka.dictionary.Morphy
import app.quokka.dictionary.PartOfSpeech.NOUN
import app.quokka.dictionary.PartOfSpeech.VERB
import app.quokka.dictionary.WordContext.Companion.common
import app.quokka.dictionary.WordContext.Companion.forms
import app.quokka.dictionary.WordContext.Companion.particles
import app.quokka.dictionary.WordContext.Companion.words
import app.quokka.dictionary.keyOf

/**
 * Other definitions can supply clues that a sense's own definition leaves out. For example,
 * several definitions mention an account together with both "bank" and "money". Assign each
 * such definition to the sense with the most overlap, breaking ties in WordNet order. Require
 * independent support from multiple definitions before adding a clue.
 */
internal fun contextWords(wordNet: WordNet): Map<String, Set<String>> {
    val word = Regex("""\p{L}{3,}""")
    val vocabulary = wordNet.entries.values.mapTo(HashSet()) { keyOf(it.writtenForm) }
    val bases = HashMap<String, String>()
    fun terms(text: String) = word.findAll(keyOf(text)).map { match ->
        val term = match.value
        bases.getOrPut(term) {
            Morphy.bases(term, NOUN).firstOrNull { it in vocabulary }
                ?: Morphy.bases(term, VERB).firstOrNull { it in vocabulary } ?: term
        }
    }.toSet()

    val definitions = wordNet.synsets.mapValues { (_, synset) -> terms(synset.definition) }
    val mentions = HashMap<String, MutableList<Set<String>>>()
    for (definition in definitions.values) {
        for (term in definition) mentions.getOrPut(term) { ArrayList() }.add(definition)
    }

    val nouns = wordNet.entries.values.filter { it.partOfSpeech == NOUN }.associateBy { keyOf(it.writtenForm) }
    val partners = compoundPartners(nouns.keys)
    val result = mutableMapOf<String, MutableSet<String>>()
    for (entry in wordNet.entries.values) {
        if (entry.synsets.size < 2) continue
        val headword = keyOf(entry.writtenForm)
        val related = mentions[headword] ?: continue
        if (related.size !in 2..1000) continue
        val senses = entry.synsets.associateWith { id ->
            val sense = wordNet.synsets.getValue(id)
            (definitions.getValue(id) + sense.examples.flatMap(::terms)).filterTo(HashSet()) {
                it != headword && mentions[it].orEmpty().size <= 1000
            }
        }
        val clues = mutableMapOf<String, MutableSet<String>>()
        val votes = mutableMapOf<String, MutableMap<String, Int>>()
        for (other in related) {
            val (id, terms) = senses.maxBy { (_, terms) -> other.count { it in terms } }
            if (other === definitions[id] || other.none { it in terms }) continue
            for (term in other) {
                if (term == headword || term in terms || mentions.getValue(term).size > 500) continue
                votes.getOrPut(term) { mutableMapOf() }.merge(id, 1, Int::plus)
            }
        }
        for ((term, counts) in votes) {
            val id = entry.synsets.maxBy { counts[it] ?: 0 }
            if (counts.getValue(id) >= 2) clues.getOrPut(id) { linkedSetOf() }.add(term)
        }

        for ((id, terms) in clues) result.getOrPut(id) { linkedSetOf() }.addAll(terms)

        // A compound can supply a more specific clue. In "bank statement", a meaning of
        // "statement" shares both "credit" and "debit" with the financial sense of "bank".
        if (entry.partOfSpeech != NOUN) continue
        for (partner in partners[headword].orEmpty()) {
            val meanings = nouns.getValue(partner).synsets.map(definitions::getValue)
            val overlap = senses.mapValues { (id, terms) ->
                meanings.maxOf { meaning -> meaning.count { it in terms || it in clues[id].orEmpty() } }
            }
            val (id, count) = overlap.maxBy { it.value }
            if (count >= 2) result.getOrPut(id) { linkedSetOf() }.add(partner)
        }
    }

    addCompounds(wordNet, nouns, definitions, result)
    addCategories(wordNet, result)
    addVerbObjects(wordNet, result)
    return withActions(wordNet, result)
}

private fun compoundPartners(nouns: Set<String>): Map<String, Set<String>> {
    val partners = mutableMapOf<String, MutableSet<String>>()
    for (phrase in nouns) {
        val parts = phrase.split(' ')
        if (parts.size != 2) continue
        val (a, b) = parts
        if (a in nouns && b in nouns) {
            partners.getOrPut(a) { linkedSetOf() }.add(b)
            partners.getOrPut(b) { linkedSetOf() }.add(a)
        }
    }
    return partners
}

/**
 * A compound can be the same concept ("rock music"), a subtype ("baseball bat"),
 * or an expression whose definition names both words ("spring water"). Prefer the
 * explicit relationship even when another sense happens to mention the same word.
 */
private fun addCompounds(
    net: WordNet,
    nouns: Map<String, LexicalEntry>,
    definitions: Map<String, Set<String>>,
    result: MutableMap<String, MutableSet<String>>,
) {
    for ((phrase, compound) in nouns) {
        val parts = phrase.split(' ')
        if (parts.size != 2) continue
        val (first, last) = parts
        for ((head, partner) in listOf(first to last, last to first)) {
            if (partner.length < 3 || partner in common) continue
            val ids = nouns[head]?.synsets ?: continue
            if (ids.size == 1) continue
            val related = compound.synsets.flatMap { id -> net.synsets.getValue(id).parents + id }
            val matches = ids.filter { it in related }
            val marker = if (head == first) "-$partner" else "+$partner"
            if (matches.isNotEmpty()) {
                if (matches.size != 1 || compound.synsets.size != 1) continue
                val clues = result.getOrPut(matches.single()) { linkedSetOf() }
                clues.add(marker)
                // A modifier can have a more familiar synonym ("automobile trunk"
                // and "car trunk"). Require the same primary noun sense and
                // never override an existing compound with the new spelling.
                if (head != last) continue
                val primary = nouns[partner]?.synsets?.firstOrNull() ?: continue
                for (member in net.synsets.getValue(primary).members) {
                    val other = keyOf(net.entries.getValue(member).writtenForm)
                    if (other.length < 3 || ' ' in other || other in common || "$other $head" in nouns) continue
                    if (nouns[other]?.synsets?.firstOrNull() == primary) clues.add("+$other")
                }
                continue
            }
            for (id in compound.synsets) {
                val terms = definitions.getValue(id)
                if (head !in terms || partner !in terms) continue
                for (sense in ids) {
                    if (partner in definitions.getValue(sense)) result.getOrPut(sense) { linkedSetOf() }.add(marker)
                }
            }
        }
    }
}

private fun withActions(wordNet: WordNet, result: Map<String, Set<String>>): Map<String, Set<String>> {
    // Use WordNet's explicit links (e.g. withdrawal to withdraw) so that irregular
    // verbs in a passage can match a noun in a definition without guessing suffixes.
    val actions = mutableMapOf<String, MutableSet<String>>()
    for (entry in wordNet.entries.values) {
        if (entry.partOfSpeech != NOUN) continue
        for (target in entry.derivations) {
            val verb = wordNet.labels[target] ?: continue
            if (verb.part == VERB && verb.headword !in common && ' ' !in verb.headword) {
                actions.getOrPut(keyOf(entry.writtenForm)) { mutableSetOf() }.add(keyOf(verb.headword))
            }
        }
    }
    return result.mapValues { (_, clues) -> clues + clues.flatMap { actions[it].orEmpty() } }
}

/**
 * A definition often omits what a thing does. Follow WordNet's type hierarchy at build time
 * so a wading bird inherits the same clues about flight as a songbird. Limit the extra data
 * to ambiguous words. The keys identify categories in the pinned WordNet release.
 */
private fun addCategories(net: WordNet, result: MutableMap<String, MutableSet<String>>) {
    val hours = "open closed reopen hours weekday holiday call phone contact"
    val water = "swim dive beach shore ocean flipper surf"
    val computing = "browser laptop desktop keyboard usb download upload wifi tablet software malware antivirus code"
    val computerScience = "oewn-06138021-n"
    val categories = mapOf(
        computerScience to computing,
        "oewn-08071473-n" to "$hours deposit overdraft loan mortgage fraud payroll paycheck paycheque atm teller debit credit savings app @employer", // financial institution
        "oewn-02315835-v" to "check cheque paycheck earnings cash", // depositing money
        "oewn-04209460-n" to "$hours @employer", // shop
        "oewn-00283971-n" to "@movement", // locomotion
        "oewn-01189951-a" to "suitcase luggage backpack carry lift pound kilogram feather", // weight
        "oewn-01188475-a" to "suitcase luggage backpack carry lift pound kilogram burden", // weight
        "oewn-01505702-n" to "fly wing beak feather nest flock perch",
        "oewn-02064670-n" to water, // aquatic mammal
        "oewn-02514684-n" to "swim fish catch hook lake pond bait reel",
        "oewn-03282682-n" to "click cursor keyboard screen plug cable",
        "oewn-03806455-n" to "play tune band musician concert",
        "oewn-03057459-n" to "swing grip ball hit", // striking club
    )
    val children = mutableMapOf<String, MutableList<String>>()
    for ((id, sense) in net.synsets) {
        for (parent in sense.parents + sense.topics) children.getOrPut(parent) { ArrayList() }.add(id)
    }
    val ambiguous = net.entries.values.groupBy { it.writtenForm }.values
        .map { group -> group.flatMap { it.synsets } }.filter { it.size > 1 }.flatten().toSet()
    // Some software definitions name their domain directly without a topic link.
    for (id in ambiguous) {
        val sense = net.synsets.getValue(id)
        if (sense.lexfile == "noun.substance") result.getOrPut(id) { linkedSetOf() }.add("@material")
        if ("computer program" in sense.definition) {
            children.getOrPut(computerScience) { ArrayList() }.add(id)
        }
    }
    for ((root, description) in categories) {
        check(root in net.synsets) { "Missing WordNet category $root" }
        val terms = description.split(' ').map { if (it.startsWith('@')) it else "!$it" }
        val seen = hashSetOf<String>()
        fun visit(id: String) {
            if (!seen.add(id)) return
            if (id in ambiguous) result.getOrPut(id) { linkedSetOf() }.addAll(terms)
            children[id]?.forEach(::visit)
        }
        visit(root)
    }
}

/**
 * Attach noun categories to the verb senses that take them as direct objects.
 * Store words on the verb so a lookup never needs to open the object's entry.
 * Follow only hypernyms here. A topic link to music does not make a noun an instrument.
 */
private fun addVerbObjects(net: WordNet, clues: MutableMap<String, MutableSet<String>>) {
    val actions = mapOf(
        "oewn-03806455-n" to "oewn-01730049-v", // musical instrument → perform music
        "oewn-00524569-n" to "oewn-01075360-v", // sport → participate in a game
        "oewn-04025495-n" to "oewn-01846632-v", // public transport → travel by
        "oewn-08072983-n" to "oewn-02448714-v", // enterprise → manage
        "oewn-08074934-n" to "oewn-02448714-v", // company → manage
    )
    val children = mutableMapOf<String, MutableList<String>>()
    for ((id, sense) in net.synsets) {
        for (parent in sense.parents) children.getOrPut(parent) { ArrayList() }.add(id)
    }
    for ((root, verb) in actions) {
        check(verb in net.synsets && root in net.synsets)
        val terms = clues.getOrPut(verb) { linkedSetOf() }
        val seen = hashSetOf<String>()
        fun visit(id: String) {
            if (!seen.add(id)) return
            for (member in net.synsets.getValue(id).members) {
                val noun = net.entries.getValue(member)
                val word = keyOf(noun.writtenForm)
                if (word.length >= 3 && word.all { it.isLetter() } && word !in common && id in noun.synsets.take(2)) {
                    terms.add("object:$word")
                }
            }
            children[id]?.forEach(::visit)
        }
        visit(root)
    }
}

/** Compile definitions once. The reader probes only the words in the selected passage.
 * + and - mark adjacent compound words, ! a category, = an example phrase and > a verb particle. */
internal fun clueTable(sense: Synset, members: List<String>, hints: Set<String>, irregular: (String) -> List<String>): IntArray {
    if (members.all { ' ' in it }) return IntArray(0)
    val hashes = mutableSetOf<Int>()
    val heads = members.map(::keyOf)
    for (hint in hints) hashes += hint.hashCode()
    for (text in listOf(sense.definition) + members + sense.examples) {
        for (word in words(text)) {
            if (word.length < 3 || word in common) continue
            forms(word).forEach { hashes += it.hashCode() }
            irregular(word).forEach { hashes += it.hashCode() }
        }
    }
    if (sense.examples.isNotEmpty()) {
        val uses = mutableMapOf<String, MutableSet<String>>()
        for (example in sense.examples) {
            val tokens = words(example)
            for ((i, head) in tokens.withIndex()) {
                if (head !in heads) continue
                val next = tokens.getOrNull(i + 1) ?: continue
                if (next in particles) uses.getOrPut(next) { mutableSetOf() }.add(head)
                val last = tokens.getOrNull(i + 2) ?: continue
                if (last.length >= 3 && last !in common) hashes += "=$head $next $last".hashCode()
            }
        }
        for ((particle, examples) in uses) {
            for (head in heads) {
                if (examples.count { it != head } >= 2) hashes += ">$head $particle".hashCode()
            }
        }
    }
    return hashes.toIntArray().apply { sort() }
}
