package io.github.zyrouge.symphony.ui.view.mood

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.draw.clip
import coil.compose.AsyncImage
import androidx.compose.ui.layout.ContentScale
import androidx.compose.material.icons.filled.ThumbDown
import androidx.compose.material.icons.filled.ThumbUp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.zyrouge.symphony.services.groove.Song
import io.github.zyrouge.symphony.services.mood.*
import io.github.zyrouge.symphony.ui.components.GlassSettingsScaffold
import io.github.zyrouge.symphony.ui.components.ReadableText
import io.github.zyrouge.symphony.ui.helpers.ViewContext
import io.github.zyrouge.symphony.ui.view.NowPlayingViewRoute
import io.github.zyrouge.symphony.ui.view.settings.IndexSongsSettingsRoute
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable

@Serializable
object MoodSessionsRoute

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MoodSessionsView(context: ViewContext) {
    GlassSettingsScaffold(context, "Mood session") { padding -> MoodContent(context, padding) }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MoodContent(context: ViewContext, padding: PaddingValues) {
    val service = context.symphony.moods
    val state by service.state.collectAsState()
    val playing by context.symphony.radio.observatory.isPlaying.collectAsState()
    var picker by rememberSaveable { mutableStateOf(false) }
    var settings by remember { mutableStateOf(false) }
    var naming by remember { mutableStateOf<MoodProfile?>(null) }
    var deleting by remember { mutableStateOf<MoodProfile?>(null) }
    val profile = state.profile
    val run = state.run
    val currentIndex = run?.index ?: 0
    val current = run?.queue?.getOrNull(currentIndex)
    var showHistory by rememberSaveable(run?.id) { mutableStateOf(false) }
    var showProfiles by rememberSaveable { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    Surface(Modifier.fillMaxSize().padding(padding), color = MaterialTheme.colorScheme.surface) {
        LazyColumn(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp)) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(profile?.name ?: "Mood session", Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall)
                    if (profile != null) Box {
                        IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, "Session options") }
                        DropdownMenu(menu, { menu = false }) {
                            DropdownMenuItem({ Text("New mood") }, { menu = false; picker = true })
                            DropdownMenuItem({ Text("Settings") }, { menu = false; settings = true })
                            DropdownMenuItem({ Text(if (profile.saved) "Rename" else "Save mood") }, { menu = false; naming = profile })
                            DropdownMenuItem({ Text("Fresh queue") }, { menu = false; service.resume(profile.id, fresh = true) })
                            if (state.attached) DropdownMenuItem({ Text("Normal playback") }, { menu = false; service.normalPlayback() })
                        }
                    }
                }
                if (profile == null) {
                    Text("Choose songs to start your mood.", Modifier.padding(vertical = 8.dp))
                    Button(onClick = { picker = true }, enabled = !state.busy) { Text("Choose songs") }
                }
                if (state.message.isNotBlank()) Text(state.message)
            }
            if (profile != null && run != null) {
                if (current != null) item {
                    MoodTrackRow(context, current.track, if (current.trial) "Trying a different mood" else "Current song")
                    MoodReactionButtons(context, profile, current.track)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = {
                            if (state.attached) context.symphony.radio.shorty.playPause() else service.resume(profile.id)
                        }) { Text(if (state.attached && playing) "Pause" else "Continue") }
                        TextButton(enabled = state.attached, onClick = { context.symphony.radio.shorty.skip() }) { Text("Next") }
                        TextButton(onClick = { context.navController.navigate(NowPlayingViewRoute) }) { Text("Open player") }
                    }
                }
                if (run.index + 1 < run.queue.size) item {
                    Text("Up next", Modifier.padding(vertical = 12.dp), style = MaterialTheme.typography.titleMedium)
                }
                items(run.queue.drop(currentIndex + 1), key = { it.id }) { entry ->
                    MoodTrackRow(context, entry.track, if (entry.trial) "Trying a different mood" else null)
                }
                val visits = state.visits.filter { it.runId == run.id }.asReversed()
                if (visits.isNotEmpty()) item {
                    MoodSection("Recently played", showHistory) { showHistory = !showHistory }
                }
                if (showHistory) items(visits, key = { "visit:${it.id}" }) { visit ->
                    MoodTrackRow(context, visit.track)
                    MoodReactionButtons(context, profile, visit.track)
                }
            }
            if (state.profiles.isNotEmpty()) item {
                MoodSection("Your moods", showProfiles) { showProfiles = !showProfiles }
            }
            if (showProfiles) items(state.profiles, key = { it.id }) { saved ->
                Text(saved.name, Modifier.padding(top = 12.dp), style = MaterialTheme.typography.titleMedium)
                FlowRow {
                    TextButton(onClick = { service.resume(saved.id) }) { Text("Continue") }
                    TextButton(onClick = { service.resume(saved.id, fresh = true) }) { Text("Fresh queue") }
                    TextButton(onClick = { naming = saved }) { Text(if (saved.saved) "Rename" else "Save") }
                    TextButton(onClick = { deleting = saved }) { Text("Delete") }
                }
            }
        }
    }
    if (picker) MoodSeedPicker(context, dismiss = { picker = false }) { ids -> picker = false; service.create(ids) }
    if (settings && profile != null) MoodSettings(profile, dismiss = { settings = false }) { discovery, days ->
        settings = false; service.configure(profile.id, discovery, days)
    }
    naming?.let { selected ->
        var name by remember(selected.id) { mutableStateOf(if (selected.saved) selected.name else "") }
        AlertDialog(onDismissRequest = { naming = null }, title = { Text("Save mood") },
            text = { Column { OutlinedTextField(name, { name = it.take(100) }, label = { Text("Name") }); Text("Your reactions and settings keep learning automatically.") } },
            confirmButton = { TextButton(enabled = name.isNotBlank(), onClick = { service.rename(selected.id, name); naming = null }) { Text("Save") } },
            dismissButton = { TextButton(onClick = { naming = null }) { Text("Cancel") } })
    }
    deleting?.let { selected -> AlertDialog(onDismissRequest = { deleting = null }, title = { Text("Delete this mood?") },
        text = { Text("Deletes its sessions and reactions. Its reactions will also stop contributing to general recommendations. Listening history is kept.") },
        confirmButton = { TextButton(onClick = { service.delete(selected.id); deleting = null }) { Text("Delete") } },
        dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } }) }
}

@Composable
private fun MoodSection(title: String, expanded: Boolean, toggle: () -> Unit) {
    HorizontalDivider()
    Row(Modifier.fillMaxWidth().clickable(onClick = toggle).padding(vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        Icon(if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
            if (expanded) "Collapse" else "Expand")
    }
}

@Composable
private fun MoodTrackRow(context: ViewContext, track: MoodTrackRef, label: String? = null) {
    val song = context.symphony.moods.song(track)
    ListItem(
        headlineContent = { Text(track.title, style = MaterialTheme.typography.titleMedium) },
        overlineContent = if (label != null) { { Text(label) } } else null,
        supportingContent = { Text(track.artists.joinToString()) },
        leadingContent = {
            AsyncImage(model = song?.createArtworkImageRequest(context.symphony)?.build(),
                contentDescription = null, contentScale = ContentScale.Crop,
                modifier = Modifier.size(48.dp).clip(MaterialTheme.shapes.small))
        },
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surface),
    )
}

@Composable
fun MoodPlayerReactions(context: ViewContext, songId: String) {
    val state by context.symphony.moods.state.collectAsState()
    val profile = state.profile ?: return
    if (!state.attached) return
    val tag = context.symphony.moods.playbackTag(songId) ?: return
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        TextButton(onClick = { context.navController.navigate(MoodSessionsRoute) }) { Text("Mood session · ${profile.name}") }
        if (tag.trial) Text("Trying a different mood")
        MoodReactionButtons(context, profile, tag.track)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MoodReactionButtons(context: ViewContext, profile: MoodProfile, track: MoodTrackRef) {
    val reaction = profile.reactions[track.key]?.value
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(selected = reaction == 1,
            onClick = { context.symphony.moods.react(profile.id, track, if (reaction == 1) null else 1) },
            label = { Text("Good for now") }, leadingIcon = { Icon(Icons.Filled.ThumbUp, null, Modifier.size(16.dp)) })
        FilterChip(selected = reaction == -1,
            onClick = { context.symphony.moods.react(profile.id, track, if (reaction == -1) null else -1) },
            label = { Text("Not now") }, leadingIcon = { Icon(Icons.Filled.ThumbDown, null, Modifier.size(16.dp)) })
    }
}

@Composable
private fun MoodSettings(profile: MoodProfile, dismiss: () -> Unit, save: (Float, Int) -> Unit) {
    var discovery by remember(profile.id) { mutableFloatStateOf(profile.discovery) }
    var days by remember(profile.id) { mutableIntStateOf(profile.familiarDays) }
    AlertDialog(onDismissRequest = dismiss, title = { Text("This mood's settings") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Discovery: ${(discovery * 100).toInt()}%")
            Slider(discovery, { discovery = it }, valueRange = 0f..1f, steps = 9)
            Text("Familiar ← → Discovery")
            Text("Familiar means listened to recently. Discovery is music on this device you haven't heard within this window.")
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { listOf(3, 7, 14).forEach { n ->
                FilterChip(selected = days == n, onClick = { days = n }, label = { Text("$n days") })
            } }
            Text("This mood's learned reactions do not fade with time. The requested mix is approximate when a group has too few matches.")
        }
    }, confirmButton = { TextButton(onClick = { save(discovery, days) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = dismiss) { Text("Cancel") } })
}

@Composable
private fun MoodSeedPicker(context: ViewContext, dismiss: () -> Unit, start: (List<String>) -> Unit) {
    val allIds by context.symphony.groove.song.all.collectAsState()
    val indexing by context.symphony.semanticSearch.indexingState.collectAsState()
    var query by remember { mutableStateOf("") }
    var selected by rememberSaveable { mutableStateOf(listOf<String>()) }
    var ordered by rememberSaveable { mutableStateOf(false) }
    val rows by produceState<List<Song>>(emptyList(), allIds, query) {
        value = withContext(Dispatchers.Default) {
            context.symphony.groove.song.get(allIds).filter { song ->
                query.isBlank() || song.title.contains(query, true) || song.artists.any { it.contains(query, true) }
            }.sortedBy { it.title.lowercase() }
        }
    }
    Dialog(onDismissRequest = dismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().padding(16.dp)) {
                Text("Starting songs", style = MaterialTheme.typography.headlineSmall)
                Row {
                    FilterChip(!ordered, { ordered = false }, { Text("Library") })
                    Spacer(Modifier.width(8.dp))
                    FilterChip(ordered, { ordered = true }, { Text("Selected (${selected.size})") })
                }
                if (!ordered) {
                    OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), label = { Text("Search songs or artists") }, singleLine = true)
                    TextButton(onClick = { dismiss(); context.navController.navigate(IndexSongsSettingsRoute) }) { Text("Analyze songs") }
                }
                key(ordered) {
                    LazyColumn(Modifier.weight(1f)) {
                        if (ordered) items(selected.size, key = { selected[it] }) { index ->
                            val id = selected[index]
                            val song = context.symphony.groove.song.get(id)
                            ListItem(headlineContent = { Text("${index + 1}. ${song?.title.orEmpty()}") },
                                supportingContent = { Text(song?.artists?.joinToString().orEmpty()) },
                                trailingContent = { Row {
                                    IconButton(enabled = index > 0, onClick = {
                                        selected = selected.toMutableList().apply { add(index - 1, removeAt(index)) }
                                    }) { Icon(Icons.Filled.ExpandLess, "Move up") }
                                    TextButton(onClick = { selected = selected - id }) { Text("Remove") }
                                } })
                        } else items(rows, key = { it.id }) { song ->
                            val indexed by produceState(false, song, indexing.isActive) {
                                value = withContext(Dispatchers.IO) {
                                    context.symphony.semanticSearch.getMoodEmbedding(song.path, song.title,
                                        song.artists.joinToString(), song.duration) != null
                                }
                            }
                            val checked = song.id in selected
                            ListItem(modifier = Modifier.clickable(enabled = indexed || checked) {
                                selected = if (checked) selected - song.id else selected + song.id
                            }, headlineContent = { Text(song.title) }, supportingContent = {
                                Text(if (indexed) song.artists.joinToString() else "Not analyzed yet")
                            }, leadingContent = { Checkbox(checked, null, enabled = indexed || checked) })
                        }
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(onClick = dismiss) { Text("Cancel") }
                    Button(enabled = selected.isNotEmpty(), onClick = { start(selected) }) { Text("Start mood") }
                }
            }
        }
    }
}
