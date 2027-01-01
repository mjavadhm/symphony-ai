package io.github.zyrouge.symphony.ui.view.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import dev.chrisbanes.haze.hazeSource
import io.github.zyrouge.symphony.services.audio.*
import io.github.zyrouge.symphony.services.database.entities.DjTrack
import io.github.zyrouge.symphony.ui.components.GlassSettingsScaffold
import io.github.zyrouge.symphony.ui.components.GlassSurface
import io.github.zyrouge.symphony.ui.components.LocalHazeState
import io.github.zyrouge.symphony.ui.helpers.ViewContext
import kotlinx.serialization.Serializable
import kotlin.math.*

@Serializable object DjLabRoute

private fun clock(seconds: Float): String {
    val n = seconds.toInt().coerceAtLeast(0)
    return "${n / 60}:${(n % 60).toString().padStart(2, '0')}"
}

private fun bpm(value: Float) = if (value > 0) "${value.roundToInt()} BPM" else "Free tempo"

@Composable
internal fun DjLabView(context: ViewContext, model: DjLabModel) {
    val s by model.state.collectAsState()
    val idle = s.busy == null
    var picker by rememberSaveable { mutableIntStateOf(0) }
    var browsing by rememberSaveable { mutableIntStateOf(-1) }
    var library by rememberSaveable { mutableIntStateOf(-1) }
    val open = rememberLauncherForActivityResult(OpenDocument()) { uri ->
        if (uri != null) {
            if (picker == 2) model.importModel(uri) else model.choose(picker, uri)
        }
    }
    LaunchedEffect(model) { model.initLibrary(context.symphony.database.djTracks) }
    DisposableEffect(context.activity, model) {
        val life = context.activity.lifecycle
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) model.pause()
        }
        life.addObserver(observer)
        onDispose { life.removeObserver(observer); model.pause() }
    }
    if (library >= 0) {
        SavedTracks(s.tracks, library, { model.saved(library, it); library = -1 },
            { model.remove(it); library = -1 }, { library = -1 })
    }
    if (browsing >= 0) {
        SongBrowser(context, onPick = { uri ->
            model.choose(browsing, uri)
            browsing = -1
        }, onFile = {
            picker = browsing
            browsing = -1
            open.launch(arrayOf("audio/*"))
        }, close = { browsing = -1 })
    }
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.45f
    val inkA = if (dark) Color(0xFF86DDD1) else Color(0xFF13736D)
    val inkB = if (dark) Color(0xFFFFBD86) else Color(0xFFA14D15)
    GlassSettingsScaffold(context = context, title = "DJ Lab") { padding ->
        Column(
            Modifier.fillMaxSize().hazeSource(state = LocalHazeState.current, zIndex = 1f)
                .verticalScroll(rememberScrollState()).padding(padding).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val mix = s.timeline?.plan
            for (index in 0..1) {
                val slot = if (index == 0) s.a else s.b
                DeckPanel(index, slot, if (index == 0) inkA else inkB, mix, s.radius, idle,
                    s.tracks.size, onOpen = {
                        model.pause()
                        browsing = index
                    }, onSaved = { model.pause(); library = index }, onCue = { model.cue(index, it) })
            }
            s.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            if (!idle) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(s.busy.orEmpty(), Modifier.weight(1f))
                    TextButton(onClick = model::cancel) { Text("Cancel") }
                }
            }
            if (s.timeline == null) {
                Button(onClick = model::analyze, enabled = idle && s.a != null && s.b != null,
                    modifier = Modifier.fillMaxWidth()) { Text("Analyze & auto mix") }
                Text("HTDemucs saves four stems per song, about 42 MB per minute. Reuse them from Saved.",
                    style = MaterialTheme.typography.bodySmall)
            }
            if (mix != null) {
                if (s.picks.isEmpty()) {
                    FilledTonalButton(onClick = model::smart, enabled = idle, modifier = Modifier.fillMaxWidth()) {
                        Text("Smart DJ · Find top 10")
                    }
                    Text("Beat This! · Local phrase and harmony analysis saved on this device.",
                        style = MaterialTheme.typography.bodySmall)
                } else {
                    var compareStyles by remember(s.picks) { mutableStateOf(false) }
                    val visiblePicks = if (compareStyles) s.stylePicks else s.picks
                    Text("Smart DJ", style = MaterialTheme.typography.titleMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(!compareStyles, { compareStyles = false }, label = { Text("Top ${s.picks.size}") })
                        FilterChip(compareStyles, { compareStyles = true }, label = { Text("Best by style") })
                    }
                    Text("Tap to play. Score combines musical fit (55%) and rendered audio (45%).",
                        style = MaterialTheme.typography.bodySmall)
                    if (s.gains != s.scoredGains) {
                        TextButton(enabled = idle, onClick = model::smart) { Text("Levels changed · Re-score mixes") }
                    }
                    if (s.picks.size < 10) Text("Fewer distinct transitions fit these cue limits.",
                        style = MaterialTheme.typography.bodySmall)
                    if (s.playing) TextButton(onClick = model::pause) { Text("Pause preview") }
                    visiblePicks.forEachIndexed { index, pick ->
                        val p = pick.mix
                        val timing = when {
                            p.synced -> "Beat matched"
                            p.style == MixStyle.ECHO && pick.aligned -> "Bar aligned"
                            else -> "Free timing"
                        }
                        val tone = when {
                            pick.harmony == null -> "No tonal estimate"
                            pick.harmony >= 0.65f -> "Strong tonal fit"
                            pick.harmony >= 0.42f -> "Moderate tonal fit"
                            else -> "Weak tonal fit"
                        }
                        FilterChip(selected = p == mix, enabled = idle, onClick = {
                                if (context.symphony.radio.isPlaying) context.symphony.radio.pauseInstant()
                                model.audition(pick)
                            },
                            modifier = Modifier.fillMaxWidth(), label = {
                                Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                        Text("${index + 1}  ${p.style.label}", Modifier.weight(1f))
                                        Text("%.1f / 100".format(pick.score), fontWeight = FontWeight.Bold)
                                    }
                                    Text("${clock(p.a)} → ${clock(p.b)}  ·  ${clock(p.duration)} blend  ·  Audio ${pick.audioScore.roundToInt()}/100",
                                        style = MaterialTheme.typography.bodySmall)
                                    val span = if (p.measuredBars >= 1f) "≈${p.measuredBars.roundToInt()} bars · " else ""
                                    Text("$span$timing · $tone", style = MaterialTheme.typography.bodySmall)
                                }
                            })
                    }
                }
                if (s.radius != -1 || s.bars != 0) {
                    FilledTonalButton(onClick = model::autoSearch, enabled = idle, modifier = Modifier.fillMaxWidth()) {
                        Text("Smart DJ · Search all times and lengths")
                    }
                }
                Text("Manual styles", style = MaterialTheme.typography.titleMedium)
                MixStyle.values().toList().chunked(2).forEach { pair ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        pair.forEach { mode ->
                            FilterChip(selected = s.picks.isEmpty() && s.style == mode, onClick = { model.selectStyle(mode) },
                                enabled = idle, modifier = Modifier.weight(1f),
                                label = { Text(mode.label, style = MaterialTheme.typography.labelMedium) })
                        }
                    }
                }
                Text(s.style.hint, style = MaterialTheme.typography.bodySmall)
                PlayerPanel(s, model, context)
                Text("Find a transition", style = MaterialTheme.typography.titleMedium)
                Text("A starts in the final quarter. Anywhere searches all of B. Smart DJ Auto compares 2–32 bars. Exact pins both cues.", style = MaterialTheme.typography.bodySmall)
                Choices(listOf(-1, 45, 20, 8, 0), s.radius, idle,
                    { when (it) { -1 -> "Anywhere"; 0 -> "Exact"; else -> "±${it}s" } }) { radius ->
                    model.adjust {
                        if (radius == 0) it.copy(radius = 0, a = it.a?.copy(cue = mix.a), b = it.b?.copy(cue = mix.b))
                        else it.copy(radius = radius)
                    }
                }
                if (s.picks.isNotEmpty() || s.style != MixStyle.ECHO) Choices(listOf(0, 2, 4, 8, 16, 32), s.bars, idle,
                    { if (it == 0) "Auto" else "$it bars" }) { bars -> model.adjust { it.copy(bars = bars) } }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(enabled = idle, onClick = {
                        model.adjust { it.copy(a = it.b, b = it.a, gains = it.gains.drop(4) + it.gains.take(4)) }
                    }) { Text("Swap A / B") }
                    TextButton(enabled = idle, onClick = {
                        model.adjust { it.copy(radius = -1, bars = 0,
                            a = it.a?.copy(cue = it.a.deck!!.track.exitStart),
                            b = it.b?.copy(cue = min(20f, it.b.deck!!.track.seconds * 0.1f))) }
                    }) { Text("Reset auto mix") }
                }
                Mixer(s, model, inkA, inkB)
            }
            HorizontalDivider()
            Text(if (s.modelInstalled) "HTDemucs · On device" else "HTDemucs · First download 166 MB",
                style = MaterialTheme.typography.bodyMedium)
            if (!s.modelInstalled) {
                TextButton(enabled = idle, onClick = { picker = 2; open.launch(arrayOf("*/*")) }) {
                    Text("Import ${StemSeparator.FILE}")
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Use CPU for new separations", Modifier.weight(1f))
                Switch(s.safeMode, { value -> model.setCpu(value) }, enabled = idle)
            }
            Spacer(Modifier.height(36.dp))
        }
    }
}

@Composable
private fun DeckPanel(
    index: Int, slot: Slot?, ink: Color, mix: MixPlan?, radius: Int, enabled: Boolean,
    saved: Int, onOpen: () -> Unit, onSaved: () -> Unit, onCue: (Float) -> Unit,
) {
    val label = if (index == 0) "A" else "B"
    GlassSurface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(22.dp)) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(label, color = ink, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Spacer(Modifier.width(12.dp))
                Text(slot?.title ?: if (index == 0) "Outgoing song" else "Incoming song",
                    Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.titleMedium)
            }
            val deck = slot?.deck
            if (deck != null) {
                val track = deck.track
                val at = (if (index == 0) mix?.a else mix?.b) ?: slot.cue
                val length = if (index == 0 && mix?.style == MixStyle.LOOP) mix.loopSeconds
                    else (mix?.duration ?: 0f) * if (index == 0) 1f else mix?.speed ?: 1f
                var drag by remember(track.id, slot.cue) { mutableStateOf<Float?>(null) }
                val low = if (index == 0) track.exitStart else 0f
                val high = if (index == 0) track.exitLimit else track.seconds - 2f
                val cue = (drag ?: slot.cue).coerceIn(low, high)
                Text("${clock(track.seconds)}  ·  ${bpm(track.bpm)}  ·  ${track.musicalKey}",
                    style = MaterialTheme.typography.bodySmall)
                Waveform(deck, ink, at, length, cue, radius)
                if (index == 0) Text("Final quarter · from ${clock(low)}", style = MaterialTheme.typography.labelSmall)
                Text("Cue ${clock(cue)}    Mix ${clock(at)} – ${clock(at + length)}",
                    style = MaterialTheme.typography.labelMedium, color = ink)
                if (radius == 0) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { onCue(max(low, cue - 0.05f)) }, enabled = enabled) { Text("−50 ms") }
                        Text("%.2f s".format(cue), Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
                        TextButton(onClick = { onCue(min(high, cue + 0.05f)) }, enabled = enabled) { Text("+50 ms") }
                    }
                }
                Slider(value = cue, onValueChange = { drag = it },
                    valueRange = low..max(low + 0.001f, high), enabled = enabled && high > low,
                    onValueChangeFinished = { drag?.let(onCue); drag = null },
                    colors = SliderDefaults.colors(thumbColor = ink, activeTrackColor = ink))
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton(onClick = onOpen, enabled = enabled) { Text(if (slot == null) "Choose song" else "Replace") }
                TextButton(onClick = onSaved, enabled = enabled && saved > 0) { Text("Saved ($saved)") }
            }
        }
    }
}

@Composable
private fun Waveform(deck: Deck, ink: Color, at: Float, length: Float, cue: Float, radius: Int) {
    val marker = MaterialTheme.colorScheme.onSurface
    val seconds = deck.track.seconds
    val peaks = remember(deck) {
        val data = deck.analysis.energy
        FloatArray(144) { i ->
            var v = 0f
            for (j in i * data.size / 144 until (i + 1) * data.size / 144) v = max(v, data[j])
            v
        }
    }
    Canvas(Modifier.fillMaxWidth().padding(vertical = 6.dp).height(48.dp)) {
        val scale = size.width / seconds
        val mid = size.height / 2
        val step = size.width / peaks.size
        drawRect(ink.copy(alpha = 0.2f), Offset(at * scale, 0f), Size(length * scale, size.height))
        for (i in peaks.indices) {
            val x = (i + 0.5f) * step
            val h = max(1f, peaks[i] * mid)
            val color = if (radius < 0 || abs(x / scale - cue) <= radius) ink else ink.copy(alpha = 0.4f)
            drawLine(color, Offset(x, mid - h), Offset(x, mid + h), step * 0.65f)
        }
        if (deck.track.bpm > 0) {
            val period = 60f / deck.track.bpm * scale
            var x = (at * scale) % period
            while (x < size.width) {
                drawLine(marker.copy(alpha = 0.6f), Offset(x, size.height - 6), Offset(x, size.height))
                x += period
            }
        }
        drawLine(marker, Offset(cue * scale, 0f), Offset(cue * scale, size.height), 2.dp.toPx())
        drawLine(ink, Offset(at * scale, 0f), Offset(at * scale, size.height), 2.dp.toPx())
    }
}

@Composable
private fun Choices(options: List<Int>, selected: Int, enabled: Boolean, label: (Int) -> String, choose: (Int) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { option ->
            FilterChip(selected == option, { choose(option) }, label = { Text(label(option)) }, enabled = enabled)
        }
    }
}

@Composable
private fun PlayerPanel(state: LabState, model: DjLabModel, context: ViewContext) {
    val timeline = state.timeline ?: return
    val plan = timeline.plan
    val position by model.position.collectAsState()
    var drag by remember(timeline) { mutableStateOf<Float?>(null) }
    val now = drag ?: position
    GlassSurface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(22.dp)) {
        Column(Modifier.padding(16.dp)) {
            Text("A  ${clock(plan.a)}    →    B  ${clock(plan.b)}", style = MaterialTheme.typography.titleLarge)
            Text("${bpm(plan.bpmA)} / ${bpm(plan.bpmB)}   ·   ${if (plan.quick) "240 ms" else clock(plan.duration)} transition")
            Text(if (plan.quick) "Short handoff · no reliable beat match"
                else if (plan.synced) "Tempo matched · B at ${(plan.speed * 100).roundToInt()}% speed"
                else if (plan.style == MixStyle.ECHO) "Echo · original speeds"
                else "No reliable beat match · original speeds", style = MaterialTheme.typography.bodySmall)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                listOf(false, true).forEach { full ->
                    FilterChip(state.full == full, { model.adjust { it.copy(full = full) } },
                        label = { Text(if (full) "Full mix" else "Transition only") }, enabled = state.busy == null)
                }
            }
            Slider(now.coerceIn(0f, timeline.duration), { drag = it }, valueRange = 0f..timeline.duration,
                onValueChangeFinished = { drag?.let(model::seek); drag = null })
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("${clock(now)} / ${clock(timeline.duration)}", Modifier.weight(1f))
                TextButton(onClick = { model.seek(max(0f, timeline.lead - 3)) }) { Text("To blend") }
            }
            Button(onClick = {
                if (state.playing) model.pause() else {
                    if (context.symphony.radio.isPlaying) context.symphony.radio.pauseInstant()
                    model.play()
                }
            }, enabled = state.busy == null, modifier = Modifier.fillMaxWidth()) {
                Text(if (state.playing) "Pause" else "Play mix")
            }
        }
    }
}

@Composable
private fun Mixer(s: LabState, model: DjLabModel, inkA: Color, inkB: Color) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Stem levels", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        TextButton(onClick = { for (i in 0..7) model.gain(i, 1f) }) { Text("Reset levels") }
    }
    for (stem in listOf(3, 0, 1, 2)) {
        Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            for (side in 0..1) {
                val index = side * 4 + stem
                val value = s.gains[index]
                val ink = if (side == 0) inkA else inkB
                val name = if (side == 0) "A" else "B"
                Column(Modifier.weight(1f)) {
                    Text("$name · ${stemNames[stem]}   ${(value * 100).roundToInt()}%", color = ink,
                        modifier = Modifier.clickable { model.gain(index, if (value > 0) 0f else 1f) }.padding(vertical = 5.dp),
                        style = MaterialTheme.typography.labelLarge)
                    Slider(value = value, onValueChange = { model.gain(index, it) },
                        colors = SliderDefaults.colors(thumbColor = ink, activeTrackColor = ink))
                }
            }
        }
    }
}

@Composable
private fun SavedTracks(
    tracks: List<DjTrack>, index: Int, choose: (DjTrack) -> Unit, remove: (DjTrack) -> Unit, close: () -> Unit,
) {
    var deleting by remember { mutableStateOf<DjTrack?>(null) }
    val target = deleting
    if (target != null) {
        AlertDialog(onDismissRequest = { deleting = null },
            title = { Text("Remove saved stems?") },
            text = { Text("${target.title}\nThe original song stays on your device.") },
            confirmButton = { TextButton(onClick = { remove(target) }) { Text("Remove") } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } })
    } else {
        AlertDialog(onDismissRequest = close,
            title = { Text("Saved · Deck ${if (index == 0) "A" else "B"}") },
            text = {
                Column {
                    Text("${tracks.size} tracks · ${tracks.sumOf { it.bytes } / 1_000_000} MB", style = MaterialTheme.typography.bodySmall)
                    LazyColumn(Modifier.heightIn(max = 400.dp)) {
                        items(tracks, key = { it.id }) { track ->
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f).clickable { choose(track) }.padding(vertical = 12.dp)) {
                                    Text(track.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    Text("${clock(track.seconds)} · ${bpm(track.bpm)} · ${track.musicalKey}",
                                        style = MaterialTheme.typography.bodySmall)
                                }
                                TextButton(onClick = { deleting = track }) { Text("Remove") }
                            }
                        }
                    }
                }
            }, confirmButton = { TextButton(onClick = close) { Text("Close") } })
    }
}

@Composable
private fun SongBrowser(
    context: ViewContext, onPick: (android.net.Uri) -> Unit, onFile: () -> Unit, close: () -> Unit,
) {
    val repo = context.symphony.groove.song
    val ids by repo.all.collectAsState()
    var query by rememberSaveable { mutableStateOf("") }
    val songs = remember(ids) { ids.mapNotNull { repo.get(it) }.sortedBy { it.title.lowercase() } }
    val matches = remember(songs, query) {
        val term = query.trim()
        if (term.isEmpty()) songs else songs.filter { song ->
            song.title.contains(term, true) || song.artists.any { it.contains(term, true) }
        }
    }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Choose song") },
        text = {
            Column {
                OutlinedTextField(query, { query = it }, singleLine = true,
                    modifier = Modifier.fillMaxWidth(), placeholder = { Text("Song or artist") })
                if (matches.isEmpty()) Text("No matches. You can also open a file.", Modifier.padding(vertical = 12.dp))
                LazyColumn(Modifier.heightIn(max = 360.dp)) {
                    items(matches, key = { it.id }) { song ->
                        Column(Modifier.fillMaxWidth().clickable { onPick(song.uri) }.padding(vertical = 10.dp)) {
                            Text(song.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(song.artists.joinToString().ifBlank { song.filename },
                                style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onFile) { Text("Open file") } },
        dismissButton = { TextButton(onClick = close) { Text("Cancel") } },
    )
}
