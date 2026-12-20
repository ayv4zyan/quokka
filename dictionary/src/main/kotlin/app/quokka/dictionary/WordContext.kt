package app.quokka.dictionary

import app.quokka.dictionary.PartOfSpeech.NOUN
import app.quokka.dictionary.PartOfSpeech.VERB
import java.util.IdentityHashMap
import kotlin.math.abs
import kotlin.math.ln

/** A bounded slice on either side of one selected word, in the original block's offsets. */
@ConsistentCopyVisibility
data class WordContext private constructor(
    internal val before: String,
    internal val after: String,
    private val previousSentence: String,
    private val nextSentence: String,
) {
    internal fun features(word: String, tag: (String) -> Int) =
        Features(keyOf(word), words(before).takeLast(WINDOW).asReversed(), words(after).take(WINDOW), tag)

    internal fun sentence(excluded: Collection<String>, read: (String, FloatArray) -> Boolean) =
        SentenceVector.encode(words(before).asReversed(), words(after), excluded, read)

    private fun clauseRight(tokens: List<String>): List<String> {
        val end = clauseBreak.find(after)?.range?.first ?: return tokens
        return words(after.substring(0, end)).take(WINDOW)
    }

    // A clause ending is informative in training, but has no attached object.
    internal fun complement(right: List<String>): Int? = complementFrame(clauseRight(right))

    private fun complementFrame(right: List<String>): Int? =
        if (right.isEmpty()) "complement:end".hashCode() else verbFrame(right)

    /** Group interchangeable complements so "told her to" can inform "tell them to". */
    internal fun verbFrame(): Int? = verbFrame(clauseRight(words(after)))

    private fun verbFrame(right: List<String>): Int? {
        // A comma or quotation breaks the construction, even if the lexical window continues.
        val next = right.firstOrNull() ?: return null
        val second = right.getOrNull(1).orEmpty()
        val third = right.getOrNull(2).orEmpty()
        val frame = when (next) {
            "here", "there", "inside", "outside", "upstairs", "downstairs", "nearby", "abroad", "home" -> "place"
            "at", "in", "under", "above", "behind", "near", "beside", "between", "below", "across", "on", "over", "by" -> "location:$next"
            "him", "her", "me", "us", "you", "them", "it" -> when {
                second in separableParticles -> "object particle:$second"
                second == "to" -> "object infinitive"
                second in clauseStarters -> "object clause"
                third in separableParticles -> "object modifier particle:$third"
                else -> "object"
            }
            "i", "we", "they", "he", "she", "that" -> "clause"
            in determiners -> {
                val article = if (next == "a" || next == "an") "indefinite" else "definite"
                when {
                    third in separableParticles -> "$article particle:$third"
                    second in separableParticles -> "$article particle:$second"
                    else -> article
                }
            }
            "why", "whether", "where", "how", "what", "when", "if" -> "question"
            in extendedPrepositions -> next
            "not" -> "negation"
            "and", "but", "or" -> "conjunction"
            else -> when {
                next.length > 4 && next.endsWith("ing") -> "gerund"
                next.length > 4 && next.endsWith("ly") -> "adverb"
                else -> return null
            }
        }
        return "complement:$frame".hashCode()
    }

    // The words introducing direct speech are outside the quotation. Preserve
    // the following sentence so it can still supply topical clues.
    internal fun forSelection(): WordContext =
        if (speechStart.containsMatchIn(before)) copy(before = "", previousSentence = "") else this

    /** Only a clear gain changes the first definition. The compact sheet can still
     * show better alternatives when the original meaning leads. */
    internal fun rank(
        lookup: Lookup,
        model: ContextModel,
        ranking: Ranking,
        irregular: (String) -> List<String>,
    ): Lookup {
        val entries = lookup.entries
        if (entries.size == 1 && entries.first().senses.size == 1) return lookup
        val features = features(lookup.query, model::tag)
        val multi = entries.size > 1
        val formKey = if (multi) formFeature(lookup.query) else null
        val left = features.left
        val right = features.right
        if (left.isEmpty() && right.isEmpty()) return lookup
        val excluded = entries.map { keyOf(it.headword) } + keyOf(lookup.query)
        val evidence = clues(left, right, excluded, irregular)
        val calibrated = ranking >= Ranking.CALIBRATED
        // The first word of a sentence is capitalized regardless of its meaning.
        val capitalized = calibrated && multi && left.isNotEmpty() && lookup.query.first().isUpperCase()
        val rare = calibrated && entries.sumOf { entry -> entry.senses.sumOf { model.observations(it.usage) } } < FULL_SUPPORT
        val hidden = if (ranking != Ranking.SPARSE && (calibrated || !multi) &&
            entries.any { entry -> entry.senses.any { model.hasVector(it.usage) } }
        ) {
            model.encode(features.masked, Format.LANGUAGE)
        } else {
            null
        }
        val grammar = PartOfSpeech.entries.map { model.grammar(it, features) }
        val bestGrammar = entries.maxOf { entry -> entry.senses.maxOf { grammar[it.partOfSpeech.code] } }
        // Keep the full sentence for topic and usage. A construction must
        // attach within the same clause on both sides of the selection.
        val phraseLeft = clauseBreak.findAll(before).lastOrNull()?.let {
            words(before.substring(it.range.last + 1)).takeLast(WINDOW).asReversed()
        } ?: left
        val phraseRight = clauseRight(right)
        val complement = if (calibrated && entries.any { entry -> entry.senses.any { it.partOfSpeech == VERB } }) {
            complementFrame(phraseRight)
        } else {
            null
        }
        val preceding = phraseLeft.firstOrNull()
        val noun = preceding in determiners && entries.any { entry -> entry.senses.any { it.partOfSpeech == NOUN } }
        val verb = grammar[VERB.code]
        val verbScore = when {
            // “That” can also introduce a clause, as in “warned that entering was dangerous”.
            noun && preceding != "that" -> -8.0
            preceding == "please" -> 6.0
            // "To" can introduce a noun ("went to bed") or an infinitive ("began to bank").
            preceding == "to" && verb <= grammar[NOUN.code] -> verb * 0.8
            preceding in verbIntroducers -> verb + 4.0
            preceding in subjects -> verb + 1.5
            else -> verb * 0.8
        }

        // Combine trained scores with a frequency prior within each part of speech.
        // A lone distant clue cannot promote a rare sense.
        val scores = IdentityHashMap<Sense, Score>()
        var best = Double.NEGATIVE_INFINITY
        var localNounMatch = false
        var directMatch = false
        val first = entries.first().senses.first()
        var winner = entries.first()
        var meaning = winner.senses.first()
        for ((order, entry) in entries.withIndex()) {
            val caseMatch = if (capitalized && entry.headword == lookup.query) 2.0 else 0.0
            var rank = 0
            var previous: PartOfSpeech? = null
            for (sense in entry.senses) {
                val part = sense.partOfSpeech
                if (part != previous) rank = 0
                previous = part
                val match = if (evidence.isEmpty()) 0 else sense.score(evidence, model)
                val lexical = if (match >= 2 && (rank < 3 || match >= 3)) match.toDouble() else 0.0
                val form = formKey?.let { model.weight(sense.usage, it) } ?: 0.0
                val local = model.score(sense.usage, features.usage)
                val sparse = (local + form) * 0.85
                val neural = hidden?.let { model.predict(sense.usage, it) }
                val usage = if (neural == null || multi) sparse else sparse * 0.7 + neural * 0.5
                // With a nearby match, cap the penalty for a meaning far down a long entry.
                val frequencyRank = if (match >= 3) rank.coerceAtMost(4) else rank
                val prior = ln(1.0 + frequencyRank) + order * 0.7
                val phrase = sense.phrase(entry.headword, phraseLeft, phraseRight, noun, model)
                if (part == NOUN && (lexical > 0 || phrase > 0)) localNounMatch = true
                if (lexical >= 4.0 || phrase > 0.0) directMatch = true
                // Discount a conflicting part of speech unless a construction supports it.
                val grammarGap = bestGrammar - grammar[part.code]
                val grammarPenalty = if (calibrated && phrase == 0.0 && grammarGap >= DECISIVE_GRAMMAR_GAP) {
                    (grammarGap - DECISIVE_GRAMMAR_GAP + 1.0) * GRAMMAR_PENALTY
                } else {
                    0.0
                }
                val syntax = (if (part == VERB) verbScore else grammar[part.code] * 0.8) - grammarPenalty
                val score = syntax + usage + lexical + phrase - prior
                val learnedGrammar = grammar[part.code] * 0.8
                val adjusted = if (calibrated) {
                    val context = calibratedUsage(rare, local * 0.85, neural, model.bias(sense.usage), sense.usage != 0)
                    val frequency = ln(1.0 + rank) * (if (rare) 2.4 else 1.0)
                    val frame = if (part == VERB && complement != null) model.weight(sense.usage, complement) else 0.0
                    syntax + context + 0.65 * form + 0.55 * match - frequency - 0.2 * order + frame + caseMatch
                } else {
                    score
                }
                scores[sense] = Score(score, learnedGrammar + sparse, neural?.plus(learnedGrammar), usage, adjusted, neural ?: 0.0)
                if (score > best) {
                    best = score
                    winner = entry
                    meaning = sense
                }
                rank++
            }
        }
        // A broader association should not displace a direct construction
        // ("food bank") or a strong lexical match.
        val semantics = if (ranking >= Ranking.SEMANTIC && !directMatch) {
            model.encode(features.semantic, Format.SEMANTIC)
        } else {
            null
        }
        // Keep the original construction and noun evidence for a specific local
        // match. This can promote a rare definition, as in “wore a gold ring”.
        val adjust = calibrated && !directMatch && !(rare && localNounMatch)
        // Development passages favor order evidence for verbs. Rare headwords
        // and direct constructions retain the original ranking.
        val sequence = if (ranking >= Ranking.HYBRID && adjust && !rare) model.sequence(left, right) else null
        val tied = (!adjust || rare) && semantics != null && meaning === first &&
            winner.senses.any { it !== first && best - scores.getValue(it).rank < MIN_SEPARATION }
        if (adjust || semantics != null) {
            best = Double.NEGATIVE_INFINITY
            for (entry in entries) {
                for (sense in entry.senses) {
                    val value = scores.getValue(sense)
                    val concept = semantics?.let { model.semantic(sense.clues, it) }
                    if (adjust) {
                        val contrast = sequence?.let { model.definition(sense.clues, it) } ?: 0.0
                        // Only verbs improved consistently as first choices during
                        // calibration. Use a smaller weight for compact alternatives.
                        val verbEvidence = if (sense.partOfSpeech == VERB) 0.5 * contrast else 0.0
                        value.rank = value.adjusted + 0.5 * (concept ?: 0.0) + verbEvidence
                        value.alternativeDelta = (if (sense.partOfSpeech == VERB) 0.3 else 0.2) * contrast - verbEvidence
                    } else if (concept != null) {
                        value.rank += 0.25 * (concept - value.usage)
                    }
                    if (value.rank > best) {
                        winner = entry
                        meaning = sense
                        best = value.rank
                    }
                }
            }
        }
        val gain = best - scores.getValue(first).rank
        val minimum = when {
            !adjust -> MIN_GAIN
            rare || localNounMatch || meaning.partOfSpeech == first.partOfSpeech -> MIN_GAIN / 2
            else -> MIN_SEPARATION
        }
        if (gain < minimum) {
            winner = entries.first()
            meaning = first
        }
        // Resolve the headword and grammar locally. A neighboring sentence can only
        // distinguish nouns in that entry, and only without direct evidence here.
        val topic = if (!localNounMatch && meaning.partOfSpeech == NOUN) nearbyNoun(winner, excluded, model) else null
        if (topic != null && topic.sense !== meaning) {
            val adjusted = scores.getValue(topic.sense).rank + topic.bonus
            if (adjusted - best >= MIN_GAIN) {
                scores.getValue(topic.sense).rank = adjusted
                meaning = topic.sense
            }
        }
        // Function words alone can distinguish a command ("told us to") from a report.
        val supportedVerb = adjust && meaning.partOfSpeech == VERB &&
            (!rare || (complement != null && model.weight(meaning.usage, complement) > 0.0))
        if (topic == null && !supportedVerb && evidence.isEmpty() && gain < 2.0 &&
            meaning.partOfSpeech == first.partOfSpeech &&
            meaning.phrase(winner.headword, phraseLeft, phraseRight, noun, model) == 0.0
        ) return lookup
        if (ranking == Ranking.SENTENCE && !directMatch && topic == null) {
            meaning = contrastMeanings(winner, meaning, scores, model, excluded, rare, localNounMatch)
        }
        val alternatives = winner.senses.filter { it !== meaning }
        // Preserve the mix of parts of speech on a tie unless enough training
        // examples support ranking the alternatives independently.
        if ((!adjust || rare) && meaning === first && alternatives.isNotEmpty()) {
            val separation = abs(scores.getValue(first).rank - alternatives.maxOf { scores.getValue(it).rank })
            if (tied || separation < MIN_SEPARATION) return lookup
        }
        val (same, others) = winner.senses.partition { it.partOfSpeech == meaning.partOfSpeech }
        val expanded = listOf(meaning) + (same - meaning) + others
        // Common verbs can have dozens of senses. Give the local word pattern
        // more weight for alternatives without disturbing the leading sense.
        val patternWeight = if (adjust && !rare && meaning.partOfSpeech == VERB) 0.25 else 0.0
        val choices = alternatives.sortedByDescending {
            scores.getValue(it).run { rank + patternWeight * masked + alternativeDelta }
        }
        // Keep the chosen alternatives in the same order as the expanded list.
        val suggested = listOf(meaning) + choices.take(DictionaryEntry.COMPACT_SIZE - 1)
        val ranked = winner.copy(senses = expanded, suggestions = expanded.filter { it in suggested })
        // Headwords are trained separately. Within one headword, require the learned
        // scores alone and the final ranking to agree by a wide margin. A compound,
        // a topic hint or a grammar rule cannot earn the label on its own.
        val lead = scores.getValue(meaning)
        // Grammar can settle the choice by itself only when one sense has this part of speech.
        val margin = if (alternatives.any { it.partOfSpeech == meaning.partOfSpeech }) SENSE_MARGIN else GRAMMAR_MARGIN
        val agreement = if (meaning === first) AGREEMENT_MARGIN else PROMOTION_MARGIN
        val strong = !multi && alternatives.all { lead.clearlyBeats(scores.getValue(it), margin, agreement) }
        return lookup.copy(entries = listOf(ranked) + (entries - winner), strongMatch = strong)
    }

    /** Compare only senses of the resolved headword and part of speech.
     * Each candidate is compared with the same incumbent, in WordNet order. */
    private fun contrastMeanings(
        entry: DictionaryEntry,
        incumbent: Sense,
        scores: Map<Sense, Score>,
        model: ContextModel,
        excluded: List<String>,
        rare: Boolean,
        localNounMatch: Boolean,
    ): Sense {
        val peers = entry.senses.filter { it.partOfSpeech == incumbent.partOfSpeech }
        if (peers.size < 2) return incumbent
        val vector = sentence(excluded, model::readWord) ?: return incumbent
        val reference = model.similarity(incumbent.clues, vector) ?: return incumbent
        val anchor = peers.indexOf(incumbent)
        val observations = model.observations(incumbent.usage)
        var best = scores.getValue(incumbent).rank + MIN_SEPARATION
        var result = incumbent
        for ((index, peer) in peers.withIndex()) {
            if (peer === incumbent) continue
            val delta = (model.similarity(peer.clues, vector) ?: continue) - reference
            // The noun model can back off from a frequency bias learned from
            // a few examples. Require stronger evidence against a local clue.
            val correction = when {
                peer.partOfSpeech != NOUN -> if (delta > 0.3) 4.0 * delta else continue
                delta > 0.35 -> 8.0 * delta
                localNounMatch || delta < 0.1 -> continue
                else -> {
                    val prior = ln((1.0 + observations) / (1.0 + model.observations(peer.usage)))
                    val order = ln((1.0 + anchor) / (1.0 + index))
                    if (rare) 3.0 * delta + 1.8 * order + 0.7 * prior else 4.0 * delta + 0.5 * prior
                }
            }
            val score = scores.getValue(peer)
            score.rank += correction
            if (correction > 0 && score.rank > best) {
                best = score.rank
                result = peer
            }
        }
        return result
    }

    // The sparse intercept includes training-corpus frequency. Discount it when
    // WordNet order is a better prior than a handful of training occurrences.
    private fun calibratedUsage(rare: Boolean, local: Double, neural: Double?, bias: Double, trained: Boolean): Double {
        val masked = neural ?: 0.0
        if (rare) return 0.2 * local - 0.75 * bias + 0.1 * masked
        if (!trained) return -0.65
        return 0.3 * (local + masked) - 0.15 * bias
    }

    private class Score(
        var rank: Double,
        val learned: Double,
        val neural: Double?,
        val usage: Double,
        val adjusted: Double,
        val masked: Double,
    ) {
        var alternativeDelta = 0.0

        fun clearlyBeats(other: Score, margin: Double, agreement: Double): Boolean {
            val lead = minOf(rank - other.rank, learned - other.learned)
            if (lead >= margin) return true
            // Relax the margin only when both models scored both senses and agree.
            return neural != null && other.neural != null &&
                lead >= agreement && neural - other.neural >= agreement
        }
    }

    private class Topic(val sense: Sense, val votes: Int) {
        val bonus get() = (votes * 1.5).coerceAtMost(6.0)
    }

    /** A term shared by competing senses tells us nothing. Keep the two sentences
     * separate so weak fragments cannot add up, and abstain when they disagree. */
    private fun nearbyNoun(entry: DictionaryEntry, excluded: List<String>, model: ContextModel): Topic? {
        if (previousSentence.isEmpty() && nextSentence.isEmpty()) return null
        val nouns = entry.senses.filter { it.partOfSpeech == NOUN }
        if (nouns.size < 2) return null
        var supported: Topic? = null
        var specific = false
        for (sentence in listOf(previousSentence, nextSentence)) {
            if (sentence.isBlank()) continue
            val tokens = words(sentence)
            if (tokens.size < 3) continue
            val votes = IntArray(nouns.size)
            val categories = BooleanArray(nouns.size)
            for (word in tokens.distinct()) {
                if (word.length < 3 || word in common || word in excluded) continue
                val clue = Clue(forms(word), 1)
                val index = nouns.indices.singleOrNull { clue.strength(nouns[it], model) > 0 } ?: continue
                val weight = clue.strength(nouns[index], model)
                votes[index] += weight
                if (weight == CATEGORY) categories[index] = true
            }
            val best = votes.max()
            if (best == 0) continue
            val index = votes.indexOf(best)
            if (votes.lastIndexOf(best) != index) return null
            if (supported != null && supported.sense !== nouns[index]) return null
            if (categories[index]) specific = true
            supported = Topic(nouns[index], maxOf(supported?.votes ?: 0, best))
        }
        // Ordinary words can corroborate or veto a category clue ("mortgage"),
        // but cannot promote a sense across a sentence boundary on their own.
        return supported?.takeIf { specific }
    }

    // A matching construction in a usage example is stronger than an isolated word.
    // For phrasal verbs, require the same particle with multiple members of the synset.
    private fun Sense.phrase(headword: String, left: List<String>, right: List<String>, noun: Boolean, model: ContextModel): Double {
        fun has(key: String) = model.contains(clues, key.hashCode())
        val preceding = left.firstOrNull()
        val next = right.firstOrNull()
        if (preceding != null && has("+$preceding")) return 15.0
        if (next != null && has("-$next")) return 15.0
        if (preceding == "of" && left.getOrNull(1) == "made" && has("@material")) return 8.0
        if (preceding == "a" && left.getOrNull(1) == "for" && left.getOrNull(2) in travelVerbs && has("@movement")) return 5.0
        val preposition = if (preceding in determiners) 1 else 0
        if (left.getOrNull(preposition) in workPrepositions && left.getOrNull(preposition + 1) in workVerbs && has("@employer")) return 6.0
        if (preceding == "s" && left.size > 1 && has(left[1])) return 3.0
        if (partOfSpeech == VERB && !noun && next != null) {
            // Permit one modifier after an article (“the afternoon train”).
            val candidates = if (next in determiners) 1..2 else 0..0
            for (index in candidates) {
                val word = right.getOrNull(index) ?: break
                if (word in common) break
                if (forms(word).any { has("object:$it") }) return 8.0
            }
        }
        if (examples.isEmpty()) return 0.0
        if (right.size >= 2 && has("=${keyOf(headword)} ${right[0]} ${right[1]}")) return 7.0
        if (partOfSpeech == VERB && !noun && right.firstOrNull() in particles && preceding !in determiners &&
            has(">${keyOf(headword)} ${right.first()}")
        ) return 7.0
        return 0.0
    }

    private fun clues(left: List<String>, right: List<String>, excluded: List<String>, irregular: (String) -> List<String>): List<Clue> {
        val clues = mutableMapOf<String, Int>()
        for (side in listOf(left, right)) {
            for ((distance, term) in side.withIndex()) {
                if (term in excluded || term in conjunctions) break
                if (term.length < 3 || term in common) continue
                val weight = when (distance) {
                    0 -> 4
                    1, 2 -> 3
                    3, 4 -> 2
                    else -> 1
                }
                clues[term] = maxOf(weight, clues[term] ?: 0)
            }
        }
        return clues.map { (term, weight) -> Clue(forms(term) + irregular(term), weight) }
    }

    private class Clue(forms: List<String>, val weight: Int) {
        private val terms = forms.map { it.hashCode() }.toIntArray()
        private val categories = forms.map { "!$it".hashCode() }.toIntArray()

        fun strength(sense: Sense, model: ContextModel): Int = when {
            categories.any { model.contains(sense.clues, it) } -> CATEGORY
            terms.any { model.contains(sense.clues, it) } -> 1
            else -> 0
        }
    }

    private fun Sense.score(evidence: List<Clue>, model: ContextModel): Int {
        var score = 0
        var literal = 0
        var adjacent = false
        for (clue in evidence) {
            when (clue.strength(this, model)) {
                CATEGORY -> score += if (clue.weight >= 3) clue.weight + 7 else clue.weight
                0 -> continue
                else -> {
                    score += clue.weight
                    literal++
                    if (clue.weight == 4) adjacent = true
                }
            }
        }
        // Two distinct words can support a less frequent noun sense. For example,
        // "smoothed" corroborates "metal" in the definition of a hand file.
        return if (partOfSpeech == NOUN && adjacent && literal > 1) score + 1 else score
    }

    companion object {
        private const val FULL_SUPPORT = 50
        private const val CATEGORY = 3
        private const val MIN_SEPARATION = 0.1
        // Score units, not a probability. ContextBenchmark checks precision and coverage separately.
        private const val AGREEMENT_MARGIN = 4.0
        private const val PROMOTION_MARGIN = 4.25
        private const val SENSE_MARGIN = 6.5
        private const val GRAMMAR_MARGIN = 4.5
        private const val MIN_GAIN = 0.6
        private const val DECISIVE_GRAMMAR_GAP = 3.0
        private const val GRAMMAR_PENALTY = 3.0
        private val clauseBreak = Regex("""[,:()\[\]—–\d"“”]""")
        internal const val WINDOW = 8
        private const val RADIUS = 128
        private const val SENTENCE_END = ".!?…"
        private const val BREAKS = SENTENCE_END + ";\n\r\t"
        private val speechStart = Regex("""[,:—]\s*["“‘]\s*$""")
        private val word = Regex("""\p{L}+""")
        private val subjects = setOf("i", "we", "they", "he", "she")
        private val verbIntroducers = setOf("to", "will", "would", "can", "could", "shall", "should", "must", "might")
        private val workPrepositions = setOf("at", "for")
        private val workVerbs = setOf("work", "works", "working", "worked")
        private val travelVerbs = setOf("go", "went", "going", "gone", "out")
        internal val particles = setOf("on", "up", "off", "out", "down", "into", "over", "away")
        private val clauseStarters = setOf("that", "how", "what", "where", "why", "when", "if")
        private val separableParticles = setOf(
            "up", "out", "off", "down", "back", "away", "over", "in", "on", "around", "apart", "aside",
            "together", "along", "through", "open", "forth", "forward",
        )
        private val extendedPrepositions = setOf(
            "of", "to", "in", "on", "at", "for", "with", "from", "by", "about", "as", "into", "over", "after",
            "under", "between", "through", "against", "upon", "out", "up", "down", "off", "away", "back", "than",
            "like", "before", "around", "toward", "towards", "without", "within", "across", "onto", "until",
            "along", "apart", "aside", "together", "forth", "forward",
        )
        private val conjunctions = setOf("and", "but", "while", "whereas")
        private val determiners = setOf("a", "an", "the", "my", "our", "your", "his", "her", "its", "their", "this", "that", "these", "those")
        internal val common = determiners + """
            about above after again all also and any are around away back because been before being between both but
            came can come could did does doing down each even every few for from get got had has have having here him
            himself how into just keep kept like made make many may might more most much must near never new nor not now off old once
            one only other out over own said same say see she should some something such take took than them then there they
            through time too under until upon very was way went were what when where which while who why will with would you
        """.trim().split(Regex("""\s+"""))

        internal fun words(text: String) = word.findAll(keyOf(text).replace("\u00ad", "")).map { it.value }.toList()

        internal fun forms(term: String): List<String> {
            if (term.last() !in "sdgn") return listOf(term)
            return listOf(term) + Morphy.bases(term, NOUN) + Morphy.bases(term, VERB)
        }

        // Keep the periods within “U.S. bank” in the window. The last period
        // can still close a sentence, as in “She left the U.S. The bank …”.
        private fun String.boundary(at: Int): Boolean {
            if (this[at] != '.' || getOrNull(at - 1)?.isUpperCase() != true) return this[at] in BREAKS
            if (getOrNull(at + 1)?.isUpperCase() == true && getOrNull(at + 2) == '.') return false
            if (getOrNull(at - 2) != '.' || getOrNull(at - 3)?.isUpperCase() != true) return true
            var next = at + 1
            while (next < length && next - at < RADIUS && this[next].category == CharCategory.SPACE_SEPARATOR) next++
            return getOrNull(next)?.isLowerCase() != true
        }

        fun around(text: String, start: Int, end: Int): WordContext =
            slice(text, start, end) { text.boundary(it) }

        // Freeze the punctuation convention of the annotated training windows.
        // Reader segmentation changes must not reshuffle the model vocabulary.
        internal fun trainingWindow(text: String, start: Int, end: Int): WordContext =
            slice(text, start, end) { text[it] in BREAKS }

        private inline fun slice(text: String, start: Int, end: Int, boundary: (Int) -> Boolean): WordContext {
            var left = start
            var right = end
            while (left > 0 && start - left < RADIUS && !boundary(left - 1)) left--
            while (right < text.length && right - end < RADIUS && !boundary(right)) right++
            val previous = if (left > 0 && text[left - 1] in SENTENCE_END) {
                var from = left - 1
                while (from > 0 && left - from <= RADIUS && !boundary(from - 1)) from--
                text.substring(from, left - 1)
            } else {
                ""
            }
            val next = if (right < text.length && text[right] in SENTENCE_END) {
                var to = right + 1
                while (to < text.length && to - right <= RADIUS && !boundary(to)) to++
                text.substring(right + 1, to)
            } else {
                ""
            }
            return WordContext(text.substring(left, start), text.substring(end, right), previous, next)
        }
    }
}
