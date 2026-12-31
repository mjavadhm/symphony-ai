package io.github.zyrouge.symphony.ui.view.settings

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.viewModelScope
import dev.chrisbanes.haze.hazeSource
import io.github.zyrouge.symphony.services.audio.MdxFiles
import io.github.zyrouge.symphony.services.audio.MdxProbe
import io.github.zyrouge.symphony.services.audio.MdxSpectrum
import io.github.zyrouge.symphony.services.audio.StemMix
import io.github.zyrouge.symphony.services.audio.playStems
import io.github.zyrouge.symphony.ui.components.GlassSettingsScaffold
import io.github.zyrouge.symphony.ui.components.GlassSurface
import io.github.zyrouge.symphony.ui.components.LocalHazeState
import io.github.zyrouge.symphony.ui.helpers.ViewContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable

@Serializable
object MdxTestViewRoute

internal data class MdxTestState(
    val installed: Boolean,
    val progress: String? = null,
    val timing: MdxProbe.Timing? = null,
    val error: String? = null,
    val song: String? = null,
    val frames: Long = 0,
    val elapsedMs: Long = 0,
    val mix: StemMix = StemMix(),
    val playing: Boolean = false,
)

internal class MdxTestModel(application: android.app.Application) : AndroidViewModel(application) {
    private val app: Context = application
    val state = MutableStateFlow(MdxTestState(MdxProbe.installed(app)))
    val position = MutableStateFlow(0L)
    private var files: MdxFiles? = null
    private var processing: Job? = null
    private var playback: Job? = null
    private val playerLock = Mutex()

    fun start(uri: Uri? = null, song: Uri? = null) {
        if (state.value.progress != null) return
        pause()
        files?.delete()
        files = null
        position.value = 0
        state.value = MdxTestState(state.value.installed, progress = "Preparing…")
        processing = viewModelScope.launch {
            var pending: MdxFiles? = null
            try {
                val result = withContext(Dispatchers.IO) {
                    val status: (String) -> Unit = { message ->
                        ensureActive()
                        state.update { it.copy(progress = message) }
                    }
                    if (song == null) {
                        val timing = MdxProbe.run(app, uri, status)
                        MdxTestState(true, timing = timing)
                    } else {
                        val name = app.contentResolver.query(song, arrayOf(OpenableColumns.DISPLAY_NAME),
                            null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
                            ?: "Selected song"
                        state.update { it.copy(song = name) }
                        val target = MdxFiles(app.cacheDir)
                        pending = target
                        val startTime = SystemClock.elapsedRealtime()
                        MdxProbe.separate(app, song, target, status)
                        MdxTestState(true, song = name, frames = target.original.length() / 4,
                            elapsedMs = SystemClock.elapsedRealtime() - startTime)
                    }
                }
                files = pending
                pending = null
                state.value = result
            } catch (e: CancellationException) {
                state.value = MdxTestState(MdxProbe.installed(app))
                throw e
            } catch (e: Exception) {
                failed(e)
            } catch (e: LinkageError) {
                failed(e)
            } catch (e: OutOfMemoryError) {
                failed(e)
            } finally {
                pending?.delete()
            }
        }
    }

    fun cancel() {
        state.update { it.copy(progress = "Cancelling…") }
        processing?.cancel()
    }

    fun pause() {
        playback?.cancel()
        state.update { it.copy(playing = false) }
    }

    fun seek(frame: Long) {
        val resume = state.value.playing
        pause()
        position.value = frame.coerceIn(0, state.value.frames)
        if (resume) play()
    }

    fun play() {
        val target = files ?: return
        if (state.value.playing) return
        val start = position.value.takeIf { it < state.value.frames } ?: 0L
        state.update { it.copy(playing = true, error = null) }
        playback = viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    playerLock.withLock {
                        playStems(target, start, { state.value.mix }) { frame ->
                            ensureActive()
                            position.value = frame
                        }
                    }
                }
                position.value = 0
                state.update { it.copy(playing = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ensureActive()
                state.update { it.copy(playing = false, error = e.message ?: "Playback failed.") }
            }
        }
    }

    override fun onCleared() {
        files?.delete()
    }

    private fun failed(e: Throwable) {
        val message = e.message?.take(400) ?: "No details available."
        state.value = MdxTestState(
            installed = MdxProbe.installed(app),
            error = "${state.value.progress}\n${e.javaClass.simpleName} — $message",
        )
    }
}

@Composable
internal fun MdxTestView(context: ViewContext, model: MdxTestModel) {
    val state by model.state.collectAsState()
    val busy = state.progress != null
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) model.start(uri)
    }
    val songs = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) model.start(song = uri)
    }
    DisposableEffect(context.activity, model) {
        val lifecycle = context.activity.lifecycle
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) model.pause()
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            model.pause()
        }
    }
    GlassSettingsScaffold(context = context, title = "MDX-Net HQ3") { padding ->
        Column(
            modifier = Modifier.fillMaxSize()
                .hazeSource(state = LocalHazeState.current, zIndex = 1f)
                .verticalScroll(rememberScrollState())
                .padding(padding).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            GlassSurface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(24.dp)) {
                Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("FP32 · CPU · 4 threads", style = MaterialTheme.typography.titleMedium)
                    state.song?.let { Text(it, style = MaterialTheme.typography.titleLarge) }
                    if (state.frames > 0) {
                        Text("Separated in ${state.elapsedMs / 1000.0} s")
                        StemControls(context, model, state)
                    }
                    if (busy) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Text(state.progress.orEmpty())
                    } else {
                        Text(if (state.installed) "Model saved on device" else "One-time download from GitHub · 66.8 MB")
                    }
                    state.timing?.let {
                        Text("Test passed", color = MaterialTheme.colorScheme.primary,
                            style = MaterialTheme.typography.titleLarge)
                        Text("Model load    ${it.loadMs} ms\nFirst inference    ${it.inferenceMs} ms")
                        Text("Output verified · 1 × 4 × 3072 × 256", style = MaterialTheme.typography.bodySmall)
                    }
                    state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            }
            if (busy) {
                TextButton(onClick = model::cancel, modifier = Modifier.fillMaxWidth()) { Text("Cancel") }
                return@Column
            }
            if (state.installed) {
                Button(onClick = {
                    model.pause()
                    songs.launch(arrayOf("audio/*"))
                }, modifier = Modifier.fillMaxWidth()) {
                    Text(if (state.frames > 0) "Choose another song" else "Choose song & separate")
                }
                Text("Processes the full song on this device. Leaving this test clears the audio.",
                    style = MaterialTheme.typography.bodySmall)
            }
            TextButton(onClick = { model.start() }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                Text(when {
                    !state.installed -> "Download & test"
                    state.timing != null -> "Run again"
                    else -> "Run synthetic test"
                })
            }
            TextButton(
                onClick = { picker.launch(arrayOf("*/*")) },
                enabled = !busy,
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Import ONNX file & test") }
            Text(MdxProbe.FILE, style = MaterialTheme.typography.bodySmall)
        }
    }
}


private fun timestamp(frames: Long): String {
    val seconds = frames / MdxSpectrum.RATE
    return "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"
}

@Composable
private fun StemControls(context: ViewContext, model: MdxTestModel, state: MdxTestState) {
    val position by model.position.collectAsState()
    var dragging by remember { mutableStateOf<Float?>(null) }
    val shown = dragging ?: position.toFloat()
    Slider(
        value = shown.coerceIn(0f, state.frames.toFloat()),
        valueRange = 0f..state.frames.toFloat(),
        onValueChange = { dragging = it },
        onValueChangeFinished = {
            dragging?.let { model.seek(it.toLong()) }
            dragging = null
        },
    )
    Text("${timestamp(shown.toLong())} / ${timestamp(state.frames)}")
    Button(onClick = {
        if (state.playing) model.pause() else {
            if (context.symphony.radio.isPlaying) context.symphony.radio.pauseInstant()
            model.play()
        }
    }, modifier = Modifier.fillMaxWidth()) { Text(if (state.playing) "Pause" else "Play") }
    StemSwitch("Vocals", state.mix.vocals) { value ->
        model.state.update { it.copy(mix = it.mix.copy(vocals = value)) }
    }
    StemSwitch("Instrumental", state.mix.music) { value ->
        model.state.update { it.copy(mix = it.mix.copy(music = value)) }
    }
}

@Composable
private fun StemSwitch(label: String, enabled: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically) {
        Text(label)
        Switch(checked = enabled, onCheckedChange = change)
    }
}
