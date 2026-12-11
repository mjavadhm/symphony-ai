package io.github.zyrouge.symphony.services.spotizer

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.Serializable
import io.github.zyrouge.symphony.services.spotizer.SpotizerListImport.normalized

data class SpotizerChatCandidate(val title: String, val artist: String, val album: String? = null)

@Serializable
internal data class SpotizerChatResult(
    val server: String,
    val tracks: List<SpotizerTrack>,
    val requested: Int,
    val failedSearches: Int = 0,
) {
    fun select(numbers: List<Int>?): SpotizerChatResult? {
        val selected = if (numbers == null) tracks else numbers.distinct().map { row ->
            tracks.getOrNull(row - 1) ?: return null
        }
        return selected.takeIf { it.isNotEmpty() }?.let { copy(tracks = it, requested = it.size, failedSearches = 0) }
    }
}

internal suspend fun searchSpotizerForChat(
    candidates: List<SpotizerChatCandidate>,
    count: Int,
    server: String,
    lookup: suspend (String) -> List<SpotizerTrack>,
    onDevice: (SpotizerTrack) -> Boolean,
): SpotizerChatResult {
    val unique = candidates.distinctBy { normalized(it.title) to normalized(it.artist) }
    val tracks = mutableListOf<SpotizerTrack>()
    var failures = 0
    for (batch in unique.chunked(3)) {
        val matches = coroutineScope {
            batch.map { candidate ->
                async {
                    try {
                        fun matching(tracks: List<SpotizerTrack>) = tracks.filter {
                            it.id != null &&
                                normalized(it.title) == normalized(candidate.title) &&
                                normalized(it.artist) == normalized(candidate.artist)
                        }
                        val first = matching(lookup("${candidate.title} ${candidate.artist}"))
                        val album = candidate.album
                        val full = if (album != null && first.none { normalized(it.album) == normalized(album) }) {
                            first + matching(lookup("${candidate.title} ${candidate.artist} $album"))
                        } else first
                        val preferred = if (album == null) full.firstOrNull() else {
                            full.firstOrNull { normalized(it.album) == normalized(album) }
                        }
                        // A different release of a recording on the device is still a duplicate.
                        Result.success(preferred?.takeUnless { full.any(onDevice) })
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Result.failure<SpotizerTrack?>(e)
                    }
                }
            }.awaitAll()
        }
        for (match in matches) {
            if (match.isFailure) failures++
            val track = match.getOrNull() ?: continue
            if (tracks.none { it.id == track.id }) tracks.add(track)
        }
        if (tracks.size >= count) break
    }
    return SpotizerChatResult(server, tracks.take(count), count, failures)
}
