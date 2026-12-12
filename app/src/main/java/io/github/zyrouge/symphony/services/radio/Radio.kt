package io.github.zyrouge.symphony.services.radio

import io.github.zyrouge.symphony.Symphony
import io.github.zyrouge.symphony.utils.Eventer
import io.github.zyrouge.symphony.utils.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.util.Date
import java.util.Timer

class Radio(private val symphony: Symphony) : Symphony.Hooks {
    sealed class Events {
        sealed class Player : Events() {
            object Staged : Player()
            object Started : Player()
            object Stopped : Player()
            object Paused : Player()
            object Resumed : Player()
            object Seeked : Player()
            object Ended : Player()
        }

        sealed class Queue : Events() {
            object Modified : Queue()
            object IndexChanged : Queue()
            object Cleared : Queue()
        }

        sealed class QueueOption : Events() {
            object LoopModeChanged : QueueOption()
            object ShuffleModeChanged : QueueOption()
            object SleepTimerChanged : QueueOption()
            object SpeedChanged : QueueOption()
            object PitchChanged : QueueOption()
            object PauseOnCurrentSongEndChanged : QueueOption()
        }
    }

    data class SleepTimer(
        val duration: Long,
        val endsAt: Long,
        val timer: Timer,
        var quitOnEnd: Boolean,
    )

    val onUpdate = Eventer<Events>()
    val queue = RadioQueue(symphony)
    val shorty = RadioShorty(symphony)
    val session = RadioSession(symphony)
    var observatory = RadioObservatory(symphony)

    private val focus = RadioFocus(symphony)
    private val nativeReceiver = RadioNativeReceiver(symphony)
    private var player: RadioPlayer? = null
    private var nextPlayer: RadioPlayer? = null
    private val autoplaySession = AutoplaySession()

    val hasPlayer get() = player?.usable == true
    internal val hasStagedPlayer get() = hasPlayer || player?.state == RadioPlayer.State.Preparing
    val isPlaying get() = player?.isPlaying == true
    internal val moodListeningMs get() = player?.activelyPlayedMs ?: 0L
    val currentPlaybackPosition get() = player?.playbackPosition
    val currentSpeed get() = player?.speed ?: RadioPlayer.DEFAULT_SPEED
    val currentPitch get() = player?.pitch ?: RadioPlayer.DEFAULT_PITCH
    val audioSessionId get() = player?.audioSessionId
    val onPlaybackPositionUpdate = Eventer<RadioPlayer.PlaybackPosition>()

    var persistedSpeed = RadioPlayer.DEFAULT_SPEED
    var persistedPitch = RadioPlayer.DEFAULT_PITCH
    var sleepTimer: SleepTimer? = null
    var pauseOnCurrentSongEnd = false
    var playbackSource = "queue"

    init {
        nativeReceiver.start()
        onUpdate.subscribe(this::watchQueueUpdates)
    }

    fun ready() {
        attachGrooveListener()
        session.start()
        observatory.start()
    }

    fun destroy() {
        symphony.moods.prepareShutdown()
        stop()
        observatory.destroy()
        session.destroy()
        nativeReceiver.destroy()
    }

    data class PlayOptions(
        val index: Int = 0,
        val autostart: Boolean = true,
        val startPosition: Long? = null,
    )

    fun play(options: PlayOptions, reason: String = "jump") {
        stopCurrentSong(reason)
        val song = queue.getSongIdAt(options.index)?.let { symphony.groove.song.get(it) }
        if (song == null) {
            if (queue.hasSongAt(options.index)) queue.remove(options.index, restartPlayback = false)
            onSongFinish(SongFinishSource.Exception, allowAutostart = options.autostart)
            return
        }
        try {
            queue.currentSongIndex = options.index
            player = nextPlayer?.takeIf {
                when {
                    it.id == song.id && it.source == playbackSource && it.moodTag == symphony.moods.playbackTag(song.id) -> true
                    else -> {
                        it.destroy()
                        false
                    }
                }
            } ?: RadioPlayer(symphony, song.id, song.uri, playbackSource, symphony.moods.playbackTag(song.id))
            nextPlayer = null
            player!!.setOnPreparedListener {
                options.startPosition?.let {
                    if (it > 0L) {
                        seek(it)
                    }
                }
                setSpeed(persistedSpeed, true)
                setPitch(persistedPitch, true)
                if (options.autostart) {
                    start()
                }
            }
            player!!.setOnPlaybackPositionListener {
                onPlaybackPositionUpdate.dispatch(it)
            }
            player!!.setOnFinishListener {
                onSongFinish(SongFinishSource.Finish)
            }
            player!!.setOnErrorListener { what, extra ->
                val allowAutostart = options.autostart || player?.hasPlayedOnce == true
                Logger.warn(
                    "Radio",
                    "skipping song ${queue.currentSongId} (${queue.currentSongIndex}) due to $what + $extra"
                )
                when {
                    // happens when change playback params fail, we skip it since its non-critical
                    what == 1 && extra == -22 && allowAutostart -> onSongFinish(SongFinishSource.Finish)
                    else -> {
                        queue.remove(queue.currentSongIndex, restartPlayback = false)
                        onSongFinish(SongFinishSource.Exception, allowAutostart)
                    }
                }
            }
            player!!.prepare()
            prepareNextPlayer()
            onUpdate.dispatch(Events.Player.Staged)
        } catch (err: Exception) {
            Logger.warn(
                "Radio",
                "skipping song ${queue.currentSongId} (${queue.currentSongIndex})",
                err,
            )
            queue.remove(queue.currentSongIndex, restartPlayback = false)
            onSongFinish(SongFinishSource.Exception, allowAutostart = options.autostart)
        }
    }

    private fun prepareNextPlayer() {
        if (!symphony.settings.gaplessPlayback.value) {
            return
        }
        val (nextSongIndex) = getNextSong(SongFinishSource.Finish)
        val song = queue.getSongIdAt(nextSongIndex)?.let { symphony.groove.song.get(it) } ?: return
        if (song.id == nextPlayer?.id) {
            return
        }
        try {
            nextPlayer?.destroy()
            nextPlayer = RadioPlayer(symphony, song.id, song.uri, playbackSource, symphony.moods.playbackTag(song.id)).also {
                it.prepare()
            }
        } catch (err: Exception) {
            Logger.warn(
                "Radio",
                "unable to prepare next player ${song.id} (${nextSongIndex})",
                err,
            )
        }
    }

    fun resume() = start()

    private fun start() {
        player?.let {
            val hasFocus = focus.requestFocus()
            if (symphony.settings.requireAudioFocus.value && !hasFocus) {
                return
            }
            if (it.fadePlayback) {
                it.changeVolumeInstant(RadioPlayer.MIN_VOLUME)
            }
            it.changeVolume(RadioPlayer.MAX_VOLUME) {}
            it.start()
            onUpdate.dispatch(
                when {
                    !it.hasPlayedOnce -> Events.Player.Started
                    else -> Events.Player.Resumed
                }
            )
        }
    }

    fun pause() = pause {}

    private fun pause(forceFade: Boolean = false, onFinish: () -> Unit) {
        symphony.moods.cancelPendingAdvance()
        player?.let {
            if (!it.isPlaying) {
                return@let
            }
            it.changeVolume(
                to = RadioPlayer.MIN_VOLUME,
                forceFade = forceFade,
            ) { _ ->
                it.pause()
                focus.abandonFocus()
                onFinish()
                onUpdate.dispatch(Events.Player.Paused)
            }
        }
    }

    fun pauseInstant() {
        symphony.moods.cancelPendingAdvance()
        player?.let {
            it.pause()
            onUpdate.dispatch(Events.Player.Paused)
        }
    }

    fun stop(ended: Boolean = true) {
        symphony.moods.leavePlayback()
        val wasSongRadio = autoplaySession.reset()
        stopCurrentSong()
        nextPlayer?.destroy()
        nextPlayer = null
        playbackSource = "queue"
        queue.reset()
        if (wasSongRadio) queue.setLoopMode(RadioQueue.LoopMode.None)
        clearSleepTimer()
        persistedSpeed = RadioPlayer.DEFAULT_SPEED
        persistedPitch = RadioPlayer.DEFAULT_PITCH
        if (ended) onUpdate.dispatch(Events.Player.Ended)
    }

    fun jumpTo(index: Int) = play(PlayOptions(index = index))
    fun jumpToPrevious() = jumpTo(queue.currentSongIndex - 1)
    fun jumpToNext() {
        if (symphony.moods.attached) {
            stopCurrentSong("next")
            symphony.moods.requestNext()
        } else play(PlayOptions(index = queue.currentSongIndex + 1), reason = "next")
    }
    fun canJumpToPrevious() = queue.hasSongAt(queue.currentSongIndex - 1)
    fun canJumpToNext() = queue.hasSongAt(queue.currentSongIndex + 1)

    fun seek(position: Long) {
        player?.let {
            it.seek(position.toInt())
            onUpdate.dispatch(Events.Player.Seeked)
        }
    }

    fun duck() {
        player?.let {
            it.changeVolume(RadioPlayer.DUCK_VOLUME) {}
        }
    }

    fun restoreVolume() {
        player?.let {
            it.changeVolume(RadioPlayer.MAX_VOLUME) {}
        }
    }

    fun setSpeed(speed: Float, persist: Boolean) {
        player?.let {
            it.changeSpeed(speed)
            if (persist) {
                persistedSpeed = speed
            }
            onUpdate.dispatch(Events.QueueOption.SpeedChanged)
        }
    }

    fun setPitch(pitch: Float, persist: Boolean) {
        player?.let {
            it.changePitch(pitch)
            if (persist) {
                persistedPitch = pitch
            }
            onUpdate.dispatch(Events.QueueOption.PitchChanged)
        }
    }

    fun setSleepTimer(
        duration: Long,
        quitOnEnd: Boolean,
    ) {
        val endsAt = System.currentTimeMillis() + duration
        val timer = Timer()
        timer.schedule(
            kotlin.concurrent.timerTask {
                val shouldQuit = sleepTimer?.quitOnEnd ?: quitOnEnd
                clearSleepTimer()
                pause(forceFade = true) {
                    if (shouldQuit) {
                        symphony.closeApp?.invoke()
                    }
                }
            },
            Date.from(Instant.ofEpochMilli(endsAt)),
        )
        clearSleepTimer()
        sleepTimer = SleepTimer(
            duration = duration,
            endsAt = endsAt,
            timer = timer,
            quitOnEnd = quitOnEnd,
        )
        onUpdate.dispatch(Events.QueueOption.SleepTimerChanged)
    }

    fun clearSleepTimer() {
        sleepTimer?.timer?.cancel()
        sleepTimer = null
        onUpdate.dispatch(Events.QueueOption.SleepTimerChanged)
    }

    @JvmName("setPauseOnCurrentSongEndTo")
    fun setPauseOnCurrentSongEnd(value: Boolean) {
        pauseOnCurrentSongEnd = value
        onUpdate.dispatch(Events.QueueOption.PauseOnCurrentSongEndChanged)
    }

    private fun stopCurrentSong(reason: String = "stop") {
        player?.let { p ->
            player = null
            p.setOnPlaybackPositionListener {}
            p.setOnPreparedListener(null)
            p.setOnFinishListener(null)
            p.setOnErrorListener(null)
            p.moodTag?.let { tag -> symphony.moods.recordVisit(tag, p.visitId, p.activelyPlayedMs, p.coveredMs, reason) }
            
            // Mood visits retain even quick skips so the shared learner can use their weak evidence.
            if (p.activelyPlayedMs >= 5_000 || (p.moodTag != null && p.activelyPlayedMs > 0)) {
                val playedMs = p.activelyPlayedMs
                val song = symphony.groove.song.get(p.id)
                // Snapshot before another queue/session changes these mutable values.
                val source = if (p.moodTag != null) "mood:${p.moodTag.runId}:${p.visitId}" else p.source
                val shuffled = queue.currentShuffleMode
                val loopMode = queue.currentLoopMode.name
                symphony.groove.coroutineScope.launch {
                    try {
                        val now = System.currentTimeMillis()
                        val cal = java.util.Calendar.getInstance().apply { timeInMillis = now }
                        val songDurationMs = song?.duration ?: 0L
                        val completion = if (songDurationMs > 0) {
                            (playedMs.toFloat() / songDurationMs).coerceIn(0f, 1f)
                        } else 0f
                        val history = io.github.zyrouge.symphony.services.database.entities.PlaybackHistory(
                            songId = p.id,
                            playedAt = now,
                            durationPlayed = playedMs,
                            isShuffleMode = shuffled,
                            loopMode = loopMode,
                            songDurationMs = songDurationMs,
                            completionRate = completion,
                            skipped = playedMs < 30_000 && completion < 0.5f,
                            hourOfDay = cal.get(java.util.Calendar.HOUR_OF_DAY),
                            dayOfWeek = cal.get(java.util.Calendar.DAY_OF_WEEK),
                            title = song?.title ?: "",
                            artist = song?.artists?.joinToString() ?: "",
                            deviceId = io.github.zyrouge.symphony.utils.DeviceInfo.deviceId(symphony.applicationContext),
                            deviceName = io.github.zyrouge.symphony.utils.DeviceInfo.deviceName(),
                            source = source,
                            audioOutput = currentAudioOutput(),
                        )
                        symphony.database.playbackHistory.insert(history)
                    } catch (e: Exception) {
                        Logger.error("Radio", "Failed to log playback history", e)
                    }
                }
            }
            
            p.changeVolume(RadioPlayer.MIN_VOLUME) { _ ->
                p.stop()
                onUpdate.dispatch(Events.Player.Stopped)
            }
        }
    }

    private enum class SongFinishSource {
        Finish,
        Exception,
    }

    private fun onSongFinish(source: SongFinishSource, allowAutostart: Boolean = true) {
        stopCurrentSong(if (source == SongFinishSource.Finish) "end" else "error")
        if (queue.isEmpty()) {
            queue.currentSongIndex = -1
            return
        }
        if (symphony.moods.attached) {
            if (source == SongFinishSource.Exception) {
                play(PlayOptions(queue.currentSongIndex, autostart = allowAutostart), reason = "error")
            } else if (pauseOnCurrentSongEnd) {
                setPauseOnCurrentSongEnd(false)
                if (queue.hasSongAt(queue.currentSongIndex + 1)) play(PlayOptions(queue.currentSongIndex + 1, autostart = false), reason = "end")
            } else symphony.moods.requestNext()
            return
        }
        // Autoplay: the queue ran out → instead of stopping, keep going with similar songs
        if (source == SongFinishSource.Finish &&
            queue.currentLoopMode == RadioQueue.LoopMode.Autoplay &&
            !queue.hasSongAt(queue.currentSongIndex + 1) &&
            !pauseOnCurrentSongEnd
        ) {
            extendQueueForAutoplay()
            return
        }
        var (nextSongIndex, autostart) = getNextSong(source)
        if (pauseOnCurrentSongEnd) {
            autostart = false
            setPauseOnCurrentSongEnd(false)
        }
        play(PlayOptions(nextSongIndex, autostart = autostart && allowAutostart))
    }

    internal fun startSongRadio(songId: String) {
        if (symphony.groove.song.get(songId) == null) return
        stop(ended = false)
        autoplaySession.reset(anchorSongId = songId)
        playbackSource = "radio:$songId"
        queue.setShuffleMode(false)
        queue.setLoopMode(RadioQueue.LoopMode.Autoplay)
        queue.add(songId)
        requestAutoplay(advance = false)
    }

    fun extendQueueForAutoplay() = requestAutoplay(advance = true)

    private fun requestAutoplay(advance: Boolean) {
        if (queue.currentLoopMode != RadioQueue.LoopMode.Autoplay || queue.isEmpty()) return
        val request = autoplaySession.begin(
            advanceFromIndex = if (advance) queue.currentSongIndex else null,
        ) ?: return
        val seedSongIds = queue.currentQueue.toList()
        // Lazy start lets reset cancel the job even before it is dispatched.
        val job = symphony.groove.coroutineScope.launch(
            context = Dispatchers.Main.immediate,
            start = CoroutineStart.LAZY,
        ) {
            try {
                val songIds = try {
                    withContext(Dispatchers.Default) {
                        symphony.recommendation.getAutoplaySongs(
                            seedSongIds = seedSongIds,
                            excludeSongIds = seedSongIds.toSet(),
                            anchorSongId = request.anchorSongId,
                        )
                    }
                } catch (err: CancellationException) {
                    throw err
                } catch (err: Exception) {
                    Logger.error("Radio", "autoplay recommendation failed", err)
                    emptyList()
                }
                autoplaySession.complete(request) { advanceFromIndex ->
                    if (queue.currentLoopMode != RadioQueue.LoopMode.Autoplay || queue.isEmpty()) {
                        return@complete
                    }
                    // The queue may have been edited while recommendations were loading.
                    val existing = queue.currentQueue.toSet()
                    val fresh = songIds.distinct().filter {
                        it !in existing && symphony.groove.song.get(it) != null
                    }
                    val shouldAdvance = advanceFromIndex != null &&
                        queue.currentSongIndex == advanceFromIndex
                    if (fresh.isEmpty()) {
                        if (shouldAdvance && !hasPlayer) {
                            play(PlayOptions(index = 0, autostart = false))
                        }
                        return@complete
                    }
                    val insertIndex = queue.currentSongIndex + 1
                    val hadPlayer = hasPlayer
                    queue.add(
                        fresh,
                        options = PlayOptions(
                            index = if (shouldAdvance) insertIndex else queue.currentSongIndex,
                            autostart = shouldAdvance,
                        ),
                    )
                    if (shouldAdvance && hadPlayer) play(PlayOptions(index = insertIndex))
                }
            } finally {
                autoplaySession.abandon(request)
            }
        }
        autoplaySession.onCancel(request) { job.cancel() }
        job.start()
    }

    private fun getNextSong(source: SongFinishSource): Pair<Int, Boolean> {
        if (queue.isEmpty()) {
            return -1 to false
        }
        var autostart: Boolean
        var nextSongIndex: Int
        when (queue.currentLoopMode) {
            RadioQueue.LoopMode.Song -> {
                nextSongIndex = queue.currentSongIndex
                autostart = source == SongFinishSource.Finish
                if (!queue.hasSongAt(nextSongIndex)) {
                    nextSongIndex = 0
                    autostart = false
                }
            }

            else -> {
                nextSongIndex = when (source) {
                    SongFinishSource.Finish -> queue.currentSongIndex + 1
                    SongFinishSource.Exception -> queue.currentSongIndex
                }
                autostart = true
                if (!queue.hasSongAt(nextSongIndex)) {
                    nextSongIndex = 0
                    autostart = queue.currentLoopMode == RadioQueue.LoopMode.Queue
                }
            }
        }
        return nextSongIndex to autostart
    }

    private fun attachGrooveListener() {
        symphony.groove.coroutineScope.launch {
            symphony.groove.readyDeferred.await()
            if (!symphony.moods.restorePlayback()) restorePreviousQueue()
        }
    }

    private fun restorePreviousQueue() {
        if (!queue.isEmpty()) {
            return
        }
        symphony.settings.previousSongQueue.value?.let { previous ->
            var currentSongIndex = previous.currentSongIndex
            var playedDuration = previous.playedDuration
            val originalQueue = mutableListOf<String>()
            val currentQueue = mutableListOf<String>()
            previous.originalQueue.forEach { songId ->
                if (symphony.groove.song.get(songId) != null) {
                    originalQueue.add(songId)
                }
            }
            previous.currentQueue.forEachIndexed { i, songId ->
                if (symphony.groove.song.get(songId) != null) {
                    currentQueue.add(songId)
                } else {
                    if (i < currentSongIndex) currentSongIndex--
                }
            }
            if (originalQueue.isEmpty() || hasPlayer) {
                return@let
            }
            if (currentSongIndex >= originalQueue.size) {
                currentSongIndex = 0
                playedDuration = 0
            }
            queue.restore(
                RadioQueue.Serialized(
                    currentSongIndex = currentSongIndex,
                    playedDuration = playedDuration,
                    originalQueue = originalQueue,
                    currentQueue = currentQueue,
                    shuffled = previous.shuffled,
                )
            )
        }
    }

    internal fun watchQueueUpdates(event: Events) {
        if (event !is Events.Queue) {
            return
        }
        prepareNextPlayer()
    }

    override fun onSymphonyReady() {
        ready()
    }

    override fun onSymphonyDestroy() {
        saveCurrentQueue()
        destroy()
    }

    override fun onSymphonyActivityPause() {
        saveCurrentQueue()
    }

    override fun onSymphonyActivityDestroy() {
        saveCurrentQueue()
    }

    private fun saveCurrentQueue() {
        if (queue.isEmpty()) {
            return
        }
        symphony.settings.previousSongQueue.setValue(
            RadioQueue.Serialized.create(
                queue = queue,
                playbackPosition = currentPlaybackPosition ?: RadioPlayer.PlaybackPosition.zero
            )
        )
    }

    private fun currentAudioOutput(): String {
        return try {
            val am = symphony.applicationContext
                .getSystemService(android.content.Context.AUDIO_SERVICE) as android.media.AudioManager
            val devices = am.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS)
            when {
                devices.any {
                    it.type == android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                    it.type == android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO
                } -> "bluetooth"
                devices.any {
                    it.type == android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                    it.type == android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                    it.type == android.media.AudioDeviceInfo.TYPE_USB_HEADSET
                } -> "wired"
                else -> "speaker"
            }
        } catch (e: Exception) { "" }
    }
}
