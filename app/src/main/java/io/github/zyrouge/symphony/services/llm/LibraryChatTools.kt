package io.github.zyrouge.symphony.services.llm

import io.github.zyrouge.symphony.Symphony
import io.github.zyrouge.symphony.services.groove.Song
import io.github.zyrouge.symphony.services.groove.repositories.SongTextSearch
import io.github.zyrouge.symphony.utils.FuzzyResultEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal data class LibraryChatDraft(
    val request: LibraryChatRequest,
    val numberedResults: List<String>,
    val currentSongId: String?,
    val chosenSongs: Map<Int, String> = emptyMap(),
    val chosenPlaylist: String? = null,
)

internal sealed interface LibraryChatResolution {
    data class Message(val text: String) : LibraryChatResolution
    data class Results(val songIds: List<String>) : LibraryChatResolution
    data class Ready(
        val request: LibraryChatRequest,
        val songIds: List<String>,
        val playlistId: String?,
    ) : LibraryChatResolution

    data class Choice(
        val text: String,
        val draft: LibraryChatDraft,
        val ids: List<String>,
        val trackIndex: Int? = null,
    ) : LibraryChatResolution {
        fun select(number: Int): LibraryChatDraft? {
            val id = ids.getOrNull(number - 1) ?: return null
            return if (trackIndex == null) draft.copy(chosenPlaylist = id) else {
                draft.copy(chosenSongs = draft.chosenSongs + (trackIndex to id))
            }
        }
    }
}

internal class LibraryChatTools(private val symphony: Symphony) {
    private val songs get() = symphony.groove.song
    private val playlists get() = symphony.groove.playlist
    private val radio get() = symphony.radio

    suspend fun resolve(draft: LibraryChatDraft): LibraryChatResolution = withContext(Dispatchers.Default) {
        val request = draft.request
        val ids = linkedSetOf<String>()
        val resolvedReferences = mutableMapOf<Int, String>()
        for ((index, reference) in request.tracks.withIndex()) {
            val chosen = draft.chosenSongs[index]
            val matches = when {
                chosen != null -> listOf(chosen)
                reference is LibraryTrackReference.Query -> {
                    val artist = reference.artist?.let(SongTextSearch::normalize)
                    val album = reference.album?.let(SongTextSearch::normalize)
                    val candidates = if (artist == null && album == null) songs.ids() else songs.ids().filter { id ->
                        ensureActive()
                        val song = songs.get(id) ?: return@filter false
                        (artist == null || song.artists.any { SongTextSearch.normalize(it) == artist }) &&
                                (album == null || SongTextSearch.normalize(song.album.orEmpty()) == album)
                    }
                    val matches = songs.search(candidates, reference.text, LIBRARY_RESULT_LIMIT) { ensureActive() }
                    if (request.isLookup) {
                        matches.map { it.entity }
                    } else {
                        val choices = libraryWriteMatches(matches)
                        if (choices.size != 1 || matches.firstOrNull()?.let(SongTextSearch::isExactMatch) != true) {
                            if (choices.isEmpty()) return@withContext LibraryChatResolution.Message(
                                "No on-device match for “${reference.text}”. Check the title, artist or album.",
                            )
                            return@withContext LibraryChatResolution.Choice(
                                "Choose the track for “${reference.text}”.",
                                draft.copy(chosenSongs = draft.chosenSongs + resolvedReferences),
                                choices,
                                index,
                            )
                        }
                        choices
                    }
                }
                reference is LibraryTrackReference.Numbered -> listOfNotNull(draft.numberedResults.getOrNull(reference.number - 1))
                else -> listOfNotNull(draft.currentSongId)
            }
            val available = matches.filter { songs.get(it) != null }
            if (!request.isLookup && available.isEmpty()) return@withContext LibraryChatResolution.Message(
                "The referenced song is unavailable. Search your library again.",
            )
            if (!request.isLookup) resolvedReferences[index] = available.single()
            ids.addAll(available)
        }
        if (request.isLookup) return@withContext LibraryChatResolution.Results(ids.take(LIBRARY_RESULT_LIMIT))

        var playlistId = draft.chosenPlaylist
        if (request.playlist != null && playlistId == null) {
            val name = SongTextSearch.normalize(request.playlist)
            val all = playlists.values().filter { it.isNotLocal }
            val exact = all.filter { it.title.trim().equals(request.playlist, ignoreCase = true) }
            val choices = exact.ifEmpty {
                all.filter { name.isNotEmpty() && name in SongTextSearch.normalize(it.title) }
            }.sortedWith(compareBy({ it.title }, { it.id })).take(LIBRARY_RESULT_LIMIT)
            if (choices.isEmpty()) return@withContext LibraryChatResolution.Message(
                "No editable playlist named “${request.playlist}” was found.",
            )
            if (exact.size != 1) return@withContext LibraryChatResolution.Choice(
                "Choose the playlist to update.",
                draft.copy(chosenSongs = resolvedReferences.toMap()),
                choices.map { it.id },
            )
            playlistId = choices.single().id
        }
        LibraryChatResolution.Ready(request, ids.toList(), playlistId)
    }

    data class QueueSnapshot(val currentIndex: Int, val ids: List<String>, val source: String, val mood: Boolean)

    private fun queueSnapshot() = QueueSnapshot(
        radio.queue.currentSongIndex,
        radio.queue.currentQueue.toList(),
        radio.playbackSource,
        symphony.moods.attached,
    )

    data class Confirmation(val target: LibraryChatResolution.Ready, val snapshot: QueueSnapshot)

    fun requiredConfirmation(target: LibraryChatResolution.Ready, approved: QueueSnapshot?): Confirmation? {
        if (!target.request.play) return null
        val snapshot = queueSnapshot()
        return if ((snapshot.ids.isNotEmpty() || snapshot.mood) && snapshot != approved) {
            Confirmation(target, snapshot)
        } else null
    }

    suspend fun execute(target: LibraryChatResolution.Ready): String {
        val (request, ids, playlistId) = target
        val tracks = songs.get(ids)
        if (tracks.isEmpty() || tracks.size != ids.size) return "A selected song is unavailable. Search your library again."
        val playlist = playlistId?.let(playlists::get)
        if (request.playlist != null && playlist?.isNotLocal != true) {
            return "The selected playlist is unavailable. Choose an editable playlist."
        }
        val feedback = mutableListOf<String>()
        val trackLabel = tracks.singleOrNull()?.let { "“${it.title}”" } ?: "${tracks.size} tracks"
        if (request.play) {
            radio.shorty.playQueue(ids, source = "discover_chat")
            feedback += if (radio.hasStagedPlayer && radio.queue.currentSongId == ids.first()) {
                "Starting playback for $trackLabel."
            } else {
                "Couldn't start playback for $trackLabel."
            }
        }
        request.queue?.let { position ->
            val sizeBefore = radio.queue.currentQueue.size
            radio.queue.enqueue(ids, next = position == LibraryQueuePosition.NEXT)
            val count = (radio.queue.currentQueue.size - sizeBefore).coerceIn(0, ids.size)
            val place = if (position == LibraryQueuePosition.NEXT) "to play next" else "to the queue"
            feedback += when (count) {
                ids.size -> "Added $trackLabel $place."
                0 -> "Couldn't add $trackLabel $place."
                else -> "Added $count of ${ids.size} tracks $place."
            }
        }
        if (playlist != null) {
            feedback += try {
                val count = playlists.appendSongs(playlist.id, ids)
                when (count) {
                    0 -> "Already in “${playlist.title}”."
                    1 -> "Added 1 track to “${playlist.title}”."
                    else -> "Added $count tracks to “${playlist.title}”."
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                "Couldn't save the changes to “${playlist.title}”."
            }
        }
        return feedback.joinToString("\n")
    }

    fun songName(id: String) = songs.get(id)?.title
    fun songOption(id: String): LibraryChatOption? = songs.get(id)?.let { song ->
        val metadata = listOf(song.artists.joinToString(), song.album.orEmpty(), duration(song))
        LibraryChatOption(song.title, metadata.filter(String::isNotBlank).joinToString(" · "))
    }

    fun choiceOption(choice: LibraryChatResolution.Choice, id: String): LibraryChatOption? =
        if (choice.trackIndex != null) songOption(id) else playlists.get(id)?.let { playlist ->
            val tracks = playlist.getSongIds(symphony).asSequence().mapNotNull(::songName).take(2).toList()
            LibraryChatOption(playlist.title, (listOf("${playlist.numberOfTracks} tracks") + tracks).joinToString(" · "))
        }

    private fun duration(song: Song): String {
        val seconds = song.duration / 1000
        return "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"
    }
}

internal data class LibraryChatOption(val title: String, val detail: String)

/** When exact results exist, every exact version must remain selectable. */
internal fun libraryWriteMatches(results: List<FuzzyResultEntity<String>>): List<String> =
    results.filter(SongTextSearch::isExactMatch).ifEmpty { results }.map { it.entity }
