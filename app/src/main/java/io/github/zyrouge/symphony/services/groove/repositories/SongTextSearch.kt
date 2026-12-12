package io.github.zyrouge.symphony.services.groove.repositories

import io.github.zyrouge.symphony.utils.FuzzyResultEntity
import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs

/** Local metadata search. Full-title and phrase matches always outrank typo matches. */
internal object SongTextSearch {
    data class Track(
        val id: String,
        val title: String,
        val filename: String = "",
        val artists: Collection<String> = emptyList(),
        val album: String = "",
    )

    private val spaces = Regex("[\\p{Z}\\s]+")
    private val marks = Regex("\\p{M}+")
    private val separators = Regex("[^\\p{L}\\p{N}]+")
    private val versionSuffix = Regex("""\s*(?:\([^()]*\)|\[[^\[\]]*\])\s*$""")
    private const val EXACT_QUALIFIED_TITLE = 950

    private fun literal(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFKC)
        .lowercase(Locale.ROOT).replace(spaces, " ").trim()

    fun normalize(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFKD)
        .lowercase(Locale.ROOT)
        .replace('ي', 'ی').replace('ى', 'ی').replace('ك', 'ک')
        .replace("ـ", "").replace("'", "").replace("’", "")
        .replace(marks, "").replace(separators, " ").trim()

    fun isExactMatch(result: FuzzyResultEntity<String>) = result.score >= EXACT_QUALIFIED_TITLE

    fun search(query: String, tracks: Sequence<Track>, limit: Int = -1): List<FuzzyResultEntity<String>> {
        val normalized = normalize(query)
        if (normalized.isEmpty()) return emptyList()
        val terms = normalized.split(" ")
        val exact = literal(query)
        val results = tracks.mapNotNull { track ->
            score(track, exact, normalized, terms)?.let { FuzzyResultEntity(it, track.id) }
        }.sortedByDescending { it.score }
        return (if (limit >= 0) results.take(limit) else results).toList()
    }

    private fun score(track: Track, exact: String, query: String, terms: List<String>): Int? {
        if (literal(track.title) == exact) return 1000

        val title = normalize(track.title)
        if (title == query) return 990

        val filename = normalize(track.filename)
        val stem = normalize(track.filename.substringBeforeLast('.'))
        val artists = track.artists.map(::normalize).filter(String::isNotBlank)
        val album = normalize(track.album)
        val qualifiers = (artists + album).filter(String::isNotBlank)
        val combined = qualifiers.flatMap { listOf("$title $it", "$it $title") }
        val titleWords = title.split(" ")
        val metadataWords by lazy { titleWords + (listOf(filename) + qualifiers).flatMap { it.split(" ") } }

        return when {
            stem == query || filename == query -> 960
            query in combined -> EXACT_QUALIFIED_TITLE
            query.length >= 4 && title.replace(" ", "") == query.replace(" ", "") -> 930
            title.startsWith("$query ") -> 910
            " $query " in " $title " -> 900
            query.length >= 3 && query in title -> 880
            matchesWords(terms, titleWords) -> 860
            query in qualifiers -> 840
            query.length >= 3 && (query in filename || qualifiers.any { query in it }) -> 830
            matchesWords(terms, metadataWords) -> 810
            else -> {
                val bareTitle = normalize(track.title.replace(versionSuffix, ""))
                val titleScore = typoScore(query, (listOf(title, bareTitle, stem) + combined).distinct())
                titleScore
                    ?: wordTypoCost(terms, titleWords)?.let { 700 - it * 20 }
                    ?: typoScore(query, qualifiers)?.minus(90)
                    ?: wordTypoCost(terms, metadataWords)?.let { 640 - it * 20 }
            }
        }
    }

    private fun matchesWords(terms: List<String>, words: List<String>): Boolean =
        terms.all { term -> words.any { word -> matchesWord(term, word) } }

    private fun matchesWord(term: String, word: String): Boolean =
        word == term || (term.length >= 2 && word.startsWith(term))

    /** A query can name just one word from a longer title, or omit words in between. */
    private fun wordTypoCost(terms: List<String>, words: List<String>): Int? {
        var edits = 0
        for (term in terms) {
            if (words.any { matchesWord(term, it) }) continue
            val maxEdits = when (term.length) {
                in 0..3 -> return null
                in 4..7 -> 1
                else -> 2
            }
            val closest = words.asSequence().map { word ->
                val full = if (abs(term.length - word.length) <= maxEdits) {
                    editDistance(term, word, maxEdits)
                } else maxEdits + 1
                if (full <= 1 || term.length < 5 || !word.startsWith(term.take(2))) {
                    full
                } else {
                    // Allow one typo as the user types a longer prefix.
                    val prefixes = (term.length - 1..minOf(term.length + 1, word.length - 1))
                    if (prefixes.any { editDistance(term, word.take(it), 1) <= 1 }) 1 else full
                }
            }.minOrNull() ?: return null
            if (closest > maxEdits) return null
            edits += closest
            if (edits > 3) return null
        }
        return edits.takeIf { it > 0 }
    }

    private fun typoScore(query: String, candidates: List<String>): Int? {
        val maxEdits = when (query.length) {
            in 0..3 -> return null
            in 4..7 -> 1
            in 8..14 -> 2
            else -> 3
        }
        val closest = candidates.asSequence()
            .filter { it.isNotEmpty() && abs(query.length - it.length) <= maxEdits }
            .map { editDistance(query, it, maxEdits) }
            .minOrNull() ?: return null
        return if (closest <= maxEdits) 760 - closest * 20 else null
    }

    /** Insertion, deletion, replacement or a swap of two adjacent characters. */
    private fun editDistance(first: String, second: String, maxEdits: Int): Int {
        var beforePrevious = IntArray(second.length + 1)
        var previous = IntArray(second.length + 1) { it }
        var current = IntArray(second.length + 1)
        for (i in 1..first.length) {
            current[0] = i
            var lowest = i
            for (j in 1..second.length) {
                val cost = if (first[i - 1] == second[j - 1]) 0 else 1
                current[j] = minOf(previous[j] + 1, current[j - 1] + 1, previous[j - 1] + cost)
                if (i > 1 && j > 1 && first[i - 1] == second[j - 2] && first[i - 2] == second[j - 1]) {
                    current[j] = minOf(current[j], beforePrevious[j - 2] + 1)
                }
                lowest = minOf(lowest, current[j])
            }
            if (lowest > maxEdits) return maxEdits + 1
            val reusable = beforePrevious
            beforePrevious = previous
            previous = current
            current = reusable
        }
        return previous[second.length]
    }
}
