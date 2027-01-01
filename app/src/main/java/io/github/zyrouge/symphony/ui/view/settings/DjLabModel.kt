package io.github.zyrouge.symphony.ui.view.settings

import android.app.Application
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.zyrouge.symphony.services.audio.*
import io.github.zyrouge.symphony.services.database.entities.DjTrack
import io.github.zyrouge.symphony.services.database.store.DjTrackStore
import io.github.zyrouge.symphony.services.ml.OrtAccelerator
import io.github.zyrouge.symphony.services.ml.OrtBackendMode
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal data class Slot(val title: String, val uri: Uri? = null, val deck: Deck? = null, val cue: Float = 0f)
internal data class LabState(
    val a: Slot? = null, val b: Slot? = null,
    val tracks: List<DjTrack> = emptyList(),
    val busy: String? = null, val error: String? = null,
    val modelInstalled: Boolean = false, val safeMode: Boolean = false,
    val scoredGains: List<Float> = emptyList(),
    val stylePicks: List<Suggestion> = emptyList(),
    val picks: List<Suggestion> = emptyList(),
    val style: MixStyle = MixStyle.DRUMS,
    val radius: Int = -1, val bars: Int = 0, val full: Boolean = false,
    val timeline: DjTimeline? = null, val playing: Boolean = false,
    val gains: List<Float> = List(8) { 1f },
)

internal class DjLabModel(private val app: Application) : AndroidViewModel(app) {
    private lateinit var library: DjLibrary
    private val interruption = OrtAccelerator.consumeLastCrash(app, "htdemucs")
    val state = MutableStateFlow(LabState(
        modelInstalled = StemSeparator.installed(app), safeMode = interruption != null,
        error = interruption?.let { "Last run stopped while $it. Using CPU for recovery." },
    ))
    val position = MutableStateFlow(0f)
    private var work: Job? = null
    private var resumePreview = false
    private var player: Job? = null
    private val playbackLock = Mutex()
    private val audioManager = app.getSystemService(AudioManager::class.java)
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
        .setOnAudioFocusChangeListener { change -> if (change < 0) pause() }
        .build()

    override fun onCleared() {
        audioManager?.abandonAudioFocusRequest(focus)
    }

    fun initLibrary(store: DjTrackStore) {
        if (::library.isInitialized) return
        library = DjLibrary(app, store)
        launchWork("Opening library…", resetError = false) { refresh() }
    }

    private suspend fun refresh() {
        val tracks = library.list()
        state.update { it.copy(tracks = tracks) }
    }

    private fun launchWork(message: String, resetError: Boolean = true, preview: Boolean = false, autoplay: Boolean = false, task: suspend () -> Unit) {
        if (state.value.busy != null) return
        val resume = autoplay || (preview && state.value.playing)
        pause()
        resumePreview = resume
        position.value = 0f
        state.update { it.copy(busy = message, error = if (resetError) null else it.error) }
        work = viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { task() }
                if (preview) position.value = ((state.value.timeline?.lead ?: 0f) - 3f).coerceAtLeast(0f)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed(e)
            } catch (e: LinkageError) {
                failed(e)
            } catch (e: OutOfMemoryError) {
                failed(e)
            } finally {
                state.update { it.copy(busy = null, modelInstalled = StemSeparator.installed(app)) }
            }
            if (resumePreview && state.value.error == null) play()
            resumePreview = false
        }
    }

    private fun failed(e: Throwable) {
        state.update { it.copy(error = e.message?.take(320) ?: e.javaClass.simpleName, playing = false) }
    }

    fun cancel() {
        if (state.value.busy != null) state.update { it.copy(busy = "Stopping…") }
        work?.cancel()
    }

    fun importModel(uri: Uri) = launchWork("Verifying HTDemucs…") {
        val job = currentCoroutineContext()
        StemSeparator.importModel(app, uri) { msg -> job.ensureActive(); state.update { it.copy(busy = msg) } }
    }

    private fun assign(index: Int, slot: Slot?) {
        state.update {
            if (index == 0) it.copy(a = slot, timeline = null, stylePicks = emptyList(), picks = emptyList())
            else it.copy(b = slot, timeline = null, stylePicks = emptyList(), picks = emptyList())
        }
    }

    fun choose(index: Int, uri: Uri) = launchWork("Reading song…") {
        val title = app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "Audio"
        assign(index, Slot(title, uri))
    }

    private fun load(index: Int, track: DjTrack) {
        val deck = library.open(track)
        val cue = if (index == 0) track.exitStart else minOf(20f, track.seconds * 0.1f)
        assign(index, Slot(track.title, deck = deck, cue = cue))
    }

    fun saved(index: Int, track: DjTrack) = launchWork("Opening stems…") {
        load(index, track)
        plan()
    }

    fun remove(track: DjTrack) = launchWork("Removing saved stems…") {
        if (state.value.a?.deck?.track?.id == track.id) assign(0, null)
        if (state.value.b?.deck?.track?.id == track.id) assign(1, null)
        library.remove(track)
        refresh()
    }

    fun analyze() = launchWork("Preparing audio…") {
        val job = currentCoroutineContext()
        val mode = if (state.value.safeMode) OrtBackendMode.CPU else OrtBackendMode.AUTO
        listOf(state.value.a, state.value.b).forEachIndexed { index, slot ->
            val uri = slot?.uri ?: return@forEachIndexed
            val track = library.prepare(uri, mode) { msg ->
                job.ensureActive()
                state.update { it.copy(busy = "${if (index == 0) "A" else "B"} · $msg") }
            }
            load(index, track)
            refresh()
        }
        plan()
    }

    private suspend fun plan(mode: MixStyle = state.value.style) {
        val s = state.value
        val a = s.a ?: return
        val b = s.b ?: return
        val first = a.deck ?: return
        val second = b.deck ?: return
        val mix = DjPlanner.plan(first, second, a.cue, b.cue, s.radius, s.bars, mode)
        currentCoroutineContext().ensureActive()
        state.update { it.copy(stylePicks = emptyList(), picks = emptyList(), style = mode, timeline = DjTimeline(mix, second.track, s.full)) }
    }

    fun smart() = launchWork("Starting Beat This!…", preview = true) { rank(state.value) }

    fun autoSearch() = launchWork("Comparing transition lengths…", preview = true) {
        rank(state.value.copy(radius = -1, bars = 0))
    }

    private suspend fun rank(s: LabState) {
        val a = s.a ?: return
        val b = s.b ?: return
        val first = a.deck ?: return
        val second = b.deck ?: return
        suspend fun map(deck: Deck, name: String): PhraseMap {
            state.update { it.copy(busy = "Beat This! · $name") }
            return PhraseMap(deck, BeatThis.features(app, deck) { percent ->
                state.update { it.copy(busy = "Beat This! · $name · $percent%") }
            })
        }
        val dj = SmartDj(map(first, "A"), map(second, "B"))
        state.update { it.copy(busy = "Matching phrases and harmony…") }
        val ranked = dj.rank(first, second, a.cue, b.cue, s.radius, s.bars, s.gains) { index, total ->
            state.update { it.copy(busy = "Listening to transitions · $index / $total") }
        }
        currentCoroutineContext().ensureActive()
        val mix = ranked.top.first().mix
        state.update { s.copy(busy = it.busy, playing = false, error = null, picks = ranked.top,
            stylePicks = ranked.byStyle, scoredGains = s.gains,
            style = mix.style, timeline = DjTimeline(mix, second.track, s.full)) }
    }

    fun audition(pick: Suggestion) = launchWork("Opening preview…", preview = true, autoplay = true) {
        state.update { s ->
            val track = s.b?.deck?.track ?: return@update s
            s.copy(style = pick.mix.style, timeline = DjTimeline(pick.mix, track, s.full))
        }
    }

    fun selectStyle(mode: MixStyle) = launchWork("Matching sections…", preview = true) {
        plan(mode)
    }

    fun adjust(change: (LabState) -> LabState) = launchWork("Matching sections…") {
        val previous = state.value
        val changed = change(previous)
        val slot = changed.a
        val track = slot?.deck?.track
        val next = if (slot != null && track != null) changed.copy(
            a = slot.copy(cue = slot.cue.coerceIn(track.exitStart, track.exitLimit))
        ) else changed
        if (previous.picks.isNotEmpty()) {
            if (previous.full != next.full) {
                val timeline = DjTimeline(checkNotNull(previous.timeline).plan, checkNotNull(next.b?.deck).track, next.full)
                state.update { it.copy(full = next.full, timeline = timeline) }
            } else rank(next)
        } else {
            state.value = next.copy(timeline = null)
            plan()
        }
    }

    fun cue(index: Int, seconds: Float) = adjust {
        val radius = if (it.radius < 0) 8 else it.radius
        if (index == 0) it.copy(a = it.a?.copy(cue = seconds), radius = radius)
        else it.copy(b = it.b?.copy(cue = seconds), radius = radius)
    }

    fun setCpu(value: Boolean) { state.update { it.copy(safeMode = value) } }

    fun gain(index: Int, value: Float) {
        if (state.value.busy != null) return
        state.update { it.copy(gains = it.gains.toMutableList().apply { set(index, value) }) }
    }

    fun pause() {
        resumePreview = false
        player?.cancel()
        if (state.value.playing) audioManager?.abandonAudioFocusRequest(focus)
        state.update { it.copy(playing = false) }
    }

    fun seek(seconds: Float) {
        val resume = state.value.playing
        pause()
        position.value = seconds.coerceIn(0f, state.value.timeline?.duration ?: 0f)
        if (resume) play()
    }

    fun play() {
        val s = state.value
        if (s.playing || s.busy != null) return
        val timeline = s.timeline ?: return
        val first = s.a?.deck ?: return
        val second = s.b?.deck ?: return
        val start = position.value.takeIf { it < timeline.duration } ?: 0f
        if (audioManager?.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            state.update { it.copy(error = "Audio is busy. Try again when the other audio stops.") }
            return
        }
        state.update { it.copy(playing = true, error = null) }
        player = viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    playbackLock.withLock {
                        ensureActive()
                        playDjMix(first, second, timeline, start, { state.value.gains }) {
                            ensureActive()
                            position.value = it
                        }
                    }
                }
                position.value = 0f
                state.update { it.copy(playing = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ensureActive()
                failed(e)
            } finally {
                if (isActive) audioManager?.abandonAudioFocusRequest(focus)
            }
        }
    }
}
