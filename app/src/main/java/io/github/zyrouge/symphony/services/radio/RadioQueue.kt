package io.github.zyrouge.symphony.services.radio

import io.github.zyrouge.symphony.Symphony
import io.github.zyrouge.symphony.utils.concurrentListOf
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

class RadioQueue(private val symphony: Symphony) {
    enum class LoopMode {
        None,
        Queue,
        Song,
        Autoplay;

        companion object {
            val values = enumValues<LoopMode>()
        }
    }

    val originalQueue = concurrentListOf<String>()
    val currentQueue = concurrentListOf<String>()

    var currentSongIndex = -1
        internal set(value) {
            field = value
            symphony.radio.onUpdate.dispatch(Radio.Events.Queue.IndexChanged)
        }

    var currentShuffleMode = false
        private set(value) {
            field = value
            symphony.radio.onUpdate.dispatch(Radio.Events.QueueOption.ShuffleModeChanged)
        }

    var currentLoopMode = LoopMode.None
        private set(value) {
            field = value
            symphony.radio.onUpdate.dispatch(Radio.Events.QueueOption.LoopModeChanged)
        }

    val smartShuffleMode = MutableStateFlow(false)

    fun cycleShuffleMode() {
        if (symphony.moods.attached) return
        when {
            !currentShuffleMode -> setShuffleMode(true)   // off → normal shuffle
            !smartShuffleMode.value -> enableSmartShuffle() // normal → smart
            else -> setShuffleMode(false)                  // smart → off
        }
    }

    fun enableSmartShuffle() {
        if (symphony.moods.attached) return
        if (currentQueue.isEmpty()) {
            return
        }
        smartShuffleMode.value = true
        currentShuffleMode = true
        val currentSongId = getSongIdAt(currentSongIndex) ?: getSongIdAt(0)
        val ids = originalQueue.toList()
        symphony.groove.coroutineScope.launch {
            val ordered = try {
                symphony.recommendation.smartShuffleOrder(ids, currentSongId)
            } catch (err: Exception) {
                ids.shuffled()
            }
            currentQueue.clear()
            currentQueue.addAll(ordered)
            currentSongIndex = 0
            symphony.radio.onUpdate.dispatch(Radio.Events.Queue.Modified)
        }
    }

    fun applyFlowOrder() {
        if (symphony.moods.attached) return
        val ids = currentQueue.toList()
        if (ids.size <= 2) return
        val currentSongId = ids.getOrNull(currentSongIndex)
        symphony.groove.coroutineScope.launch {
            val ordered = try {
                symphony.flow.orderByFlow(ids, currentSongId)
            } catch (err: Exception) {
                return@launch
            }
            currentQueue.clear()
            currentQueue.addAll(ordered)
            currentSongIndex = 0
            symphony.radio.onUpdate.dispatch(Radio.Events.Queue.Modified)
        }
    }

    val currentSongId: String?
        get() = getSongIdAt(currentSongIndex)

    fun hasSongAt(index: Int) = index > -1 && index < currentQueue.size
    fun getSongIdAt(index: Int) = try {
        if (hasSongAt(index)) currentQueue[index] else null
    } catch (_: IndexOutOfBoundsException) {
        null
    }

    fun reset() {
        originalQueue.clear()
        currentQueue.clear()
        currentSongIndex = -1
        symphony.radio.onUpdate.dispatch(Radio.Events.Queue.Cleared)
    }

    fun add(
        songIds: List<String>,
        index: Int? = null,
        options: Radio.PlayOptions = Radio.PlayOptions(),
    ) = insert(songIds, index, options, prepareIfIdle = true)

    /** Queue songs without changing playback, including while a track is preparing. */
    fun enqueue(songIds: List<String>, next: Boolean) {
        if (songIds.isEmpty()) return
        val index = if (next) (currentSongIndex + 1).coerceIn(0, currentQueue.size) else null
        insert(
            songIds,
            index,
            Radio.PlayOptions(index = currentSongIndex.coerceAtLeast(0), autostart = false),
            prepareIfIdle = !symphony.radio.hasStagedPlayer && !symphony.moods.attached,
        )
    }

    private fun insert(
        songIds: List<String>,
        index: Int?,
        options: Radio.PlayOptions,
        prepareIfIdle: Boolean,
    ) {
        index?.let {
            originalQueue.addAll(it, songIds)
            currentQueue.addAll(it, songIds)
            if (it <= currentSongIndex) {
                currentSongIndex += songIds.size
            }
        } ?: run {
            originalQueue.addAll(songIds)
            currentQueue.addAll(songIds)
        }
        afterAdd(options, prepareIfIdle)
    }

    fun add(
        songId: String,
        index: Int? = null,
        options: Radio.PlayOptions = Radio.PlayOptions(),
    ) = add(listOf(songId), index, options)

    private fun afterAdd(options: Radio.PlayOptions, prepareIfIdle: Boolean = true) {
        if (prepareIfIdle && !symphony.radio.hasPlayer) {
            symphony.radio.play(options)
        }
        symphony.radio.onUpdate.dispatch(Radio.Events.Queue.Modified)
    }

    fun remove(index: Int, restartPlayback: Boolean = true) = remove(listOf(index), restartPlayback)

    fun remove(indices: List<Int>, restartPlayback: Boolean = true) {
        val result = QueueRemoval.remove(originalQueue.toList(), currentQueue.toList(), currentSongIndex, indices)
        if (result.current == currentQueue) return
        val wasPlaying = symphony.radio.isPlaying
        originalQueue.clear()
        originalQueue.addAll(result.original)
        currentQueue.clear()
        currentQueue.addAll(result.current)
        currentSongIndex = result.currentIndex
        symphony.radio.onUpdate.dispatch(Radio.Events.Queue.Modified)
        if (result.current.isEmpty()) {
            symphony.radio.stop()
        } else if (result.currentRemoved && restartPlayback) {
            symphony.radio.play(Radio.PlayOptions(index = currentSongIndex, autostart = wasPlaying))
        }
    }

    fun setLoopMode(loopMode: LoopMode) {
        if (symphony.moods.attached && loopMode != LoopMode.None) return
        currentLoopMode = loopMode
    }

    fun toggleLoopMode() {
        val next = (currentLoopMode.ordinal + 1) % LoopMode.values.size
        setLoopMode(LoopMode.values[next])
    }

    fun toggleShuffleMode() = setShuffleMode(!currentShuffleMode)

    fun setShuffleMode(to: Boolean) {
        if (symphony.moods.attached && to) return
        smartShuffleMode.value = false
        currentShuffleMode = to
        if (currentQueue.isNotEmpty()) {
            val currentSongId = getSongIdAt(currentSongIndex) ?: getSongIdAt(0) ?: return
            currentSongIndex = if (currentShuffleMode) {
                val newQueue = originalQueue.toMutableList()
                newQueue.removeAt(currentSongIndex)
                newQueue.shuffle()
                newQueue.add(0, currentSongId)
                currentQueue.clear()
                currentQueue.addAll(newQueue)
                0
            } else {
                currentQueue.clear()
                currentQueue.addAll(originalQueue)
                originalQueue.indexOfFirst { it == currentSongId }
            }
        }
        symphony.radio.onUpdate.dispatch(Radio.Events.Queue.Modified)
    }

    fun isEmpty() = originalQueue.isEmpty()

    internal fun replaceMoodQueue(songIds: List<String>, index: Int) {
        if (!symphony.moods.attached) return
        originalQueue.clear(); originalQueue.addAll(songIds)
        currentQueue.clear(); currentQueue.addAll(songIds)
        currentSongIndex = if (songIds.isEmpty()) -1 else index.coerceIn(songIds.indices)
        symphony.radio.onUpdate.dispatch(Radio.Events.Queue.Modified)
    }

    data class Serialized(
        val currentSongIndex: Int,
        val playedDuration: Long,
        val originalQueue: List<String>,
        val currentQueue: List<String>,
        val shuffled: Boolean,
    ) {
        fun serialize() =
            listOf(
                currentSongIndex.toString(),
                playedDuration.toString(),
                originalQueue.joinToString(","),
                currentQueue.joinToString(","),
                shuffled.toString(),
            ).joinToString(";")

        companion object {
            fun create(queue: RadioQueue, playbackPosition: RadioPlayer.PlaybackPosition) =
                Serialized(
                    currentSongIndex = queue.currentSongIndex,
                    playedDuration = playbackPosition.played,
                    originalQueue = queue.originalQueue.toList(),
                    currentQueue = queue.currentQueue.toList(),
                    shuffled = queue.currentShuffleMode,
                )

            fun parse(data: String): Serialized? {
                try {
                    val semi = data.split(";")
                    return Serialized(
                        currentSongIndex = semi[0].toInt(),
                        playedDuration = semi[1].toLong(),
                        originalQueue = semi[2].split(","),
                        currentQueue = semi[3].split(","),
                        shuffled = semi[4].toBoolean(),
                    )
                } catch (_: Exception) {
                }
                return null
            }
        }
    }

    fun restore(serialized: Serialized) {
        if (serialized.originalQueue.isNotEmpty()) {
            symphony.radio.stop(ended = false)
            originalQueue.clear()
            originalQueue.addAll(serialized.originalQueue)
            currentQueue.clear()
            currentQueue.addAll(serialized.currentQueue)
            symphony.radio.onUpdate.dispatch(Radio.Events.Queue.Modified)
            currentShuffleMode = serialized.shuffled
            afterAdd(
                Radio.PlayOptions(
                    index = serialized.currentSongIndex,
                    autostart = false,
                    startPosition = serialized.playedDuration,
                )
            )
        }
    }
}
