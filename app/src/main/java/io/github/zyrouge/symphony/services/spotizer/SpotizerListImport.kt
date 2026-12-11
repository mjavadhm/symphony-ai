package io.github.zyrouge.symphony.services.spotizer

import java.text.Normalizer
import java.util.Locale

internal object SpotizerListImport {
    const val MAX_CHARACTERS = 64_000
    const val MAX_TRACKS = 200

    data class SourceLine(val number: Int, val text: String, val track: Track?)
    data class Track(val title: String, val artist: String, val album: String)
    data class Matches(val exact: SpotizerTrack?, val choices: List<SpotizerTrack>)

    private val spaces = Regex("\\s+")
    private val dashSeparator = Regex("\\s+[–—-]\\s+")
    private val versionSuffix = Regex("""\s*[\[(].*?[\])]\s*$""")

    fun parse(text: String): List<SourceLine> = text.lineSequence().mapIndexedNotNull { index, raw ->
        val line = raw.removePrefix("\uFEFF").trim()
        if (line.isBlank()) return@mapIndexedNotNull null
        val parts = when {
            '|' in line -> line.split('|')
            '\t' in line -> line.split('\t')
            else -> line.split(dashSeparator)
        }.map(String::trim)
        val track = if (parts.size == 3 && parts.all(String::isNotBlank)) {
            Track(parts[0], parts[1], parts[2])
        } else null
        SourceLine(index + 1, line, track)
    }.toList()

    private fun normalized(value: String?) = Normalizer.normalize(value.orEmpty(), Normalizer.Form.NFKC)
        .lowercase(Locale.ROOT).replace('’', '\'').replace(spaces, " ").trim()

    fun match(track: Track, results: List<SpotizerTrack>): Matches {
        val title = normalized(track.title)
        val artist = normalized(track.artist)
        val album = normalized(track.album)
        val valid = results.filter { it.id != null && !it.title.isNullOrBlank() }.distinctBy { it.id }
        val exact = valid.filter {
            normalized(it.title) == title && normalized(it.artist) == artist && normalized(it.album) == album
        }
        if (exact.size == 1) return Matches(exact.single(), exact)
        val choices = valid.mapNotNull { result ->
            val sameTitle = normalized(result.title) == title
            val sameArtist = normalized(result.artist) == artist
            val sameAlbum = normalized(result.album) == album
            val relatedTitle = normalized(result.title).replace(versionSuffix, "").trim() ==
                title.replace(versionSuffix, "").trim()
            if (!sameTitle && !(sameArtist && relatedTitle)) return@mapNotNull null
            val score = (if (sameTitle) 4 else 0) + (if (sameArtist) 3 else 0) + (if (sameAlbum) 2 else 0)
            result to score
        }.sortedByDescending { it.second }.take(5).map { it.first }
        return Matches(null, choices)
    }
}
