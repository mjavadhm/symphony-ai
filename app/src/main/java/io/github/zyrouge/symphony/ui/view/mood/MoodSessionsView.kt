package io.github.zyrouge.symphony.ui.view.mood

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.MoreVert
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
import dev.chrisbanes.haze.hazeSource
import io.github.zyrouge.symphony.ui.components.GlassSettingsScaffold
import io.github.zyrouge.symphony.ui.components.GlassSurface
import io.github.zyrouge.symphony.ui.components.LocalHazeState
import io.github.zyrouge.symphony.ui.components.SongCard
import io.github.zyrouge.symphony.ui.helpers.ViewContext
import io.github.zyrouge.symphony.ui.view.NowPlayingViewRoute
import io.github.zyrouge.symphony.ui.view.settings.IndexSongsSettingsRoute
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable

@Serializable
object MoodSessionsRoute

@Serializable
object MoodSeedPickerRoute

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
    val openPicker = { context.navController.navigate(MoodSeedPickerRoute) }
    var settings by remember { mutableStateOf(false) }
    var naming by remember { mutableStateOf<MoodProfile?>(null) }
    val profile = state.profile
    val run = state.run
    val current = run?.queue?.getOrNull(run.index)
    val upcoming = run?.let { it.queue.drop(it.index + 1) }.orEmpty()
    val hasHistory = run != null && state.visits.any { it.runId == run.id }
    var menu by remember { mutableStateOf(false) }
    LazyColumn(
        modifier = Modifier.fillMaxSize()
            .padding(padding)
            .clipToBounds()
            .hazeSource(state = LocalHazeState.current, zIndex = 1f),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
    ) {
        item(key = "session") {
            GlassSurface(Modifier.fillMaxWidth(), RoundedCornerShape(24.dp)) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(profile?.let(::moodDisplayName) ?: "Start a mood",
                            Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall)
                        if (profile != null) Box {
                            IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, "Session options") }
                            DropdownMenu(menu, { menu = false }) {
                                DropdownMenuItem({ Text("New mood") }, { menu = false; openPicker() })
                                DropdownMenuItem({ Text("Settings") }, { menu = false; settings = true })
                                DropdownMenuItem({ Text(if (profile.saved) "Rename" else "Save mood") }, { menu = false; naming = profile })
                                DropdownMenuItem({ Text("Fresh queue") }, { menu = false; service.resume(profile.id, fresh = true) }, enabled = !state.busy)
                                if (state.attached) DropdownMenuItem({ Text("Normal playback") }, { menu = false; service.normalPlayback() })
                            }
                        }
                    }
                    if (profile == null) {
                        Text("Choose the songs you feel like hearing.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Button(onClick = openPicker, enabled = !state.busy) { Text("Choose songs") }
                    } else if (current != null) {
                        MoodTrackRow(context, current.track, if (current.trial) "Trying a different mood" else null,
                            highlighted = state.attached)
                        MoodReactionButtons(context, profile, current.track)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = {
                                if (state.attached) context.symphony.radio.shorty.playPause() else service.resume(profile.id)
                            }) { Text(if (state.attached && (playing || state.advancing)) "Pause" else "Continue") }
                            TextButton(enabled = state.attached, onClick = { context.symphony.radio.shorty.skip() }) { Text("Next") }
                            TextButton(onClick = { context.navController.navigate(NowPlayingViewRoute) }) { Text("Open player") }
                        }
                    }
                    if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                    if (state.message.isNotBlank()) Text(state.message)
                }
            }
        }
        if (state.profiles.isNotEmpty() || hasHistory) item(key = "collections") {
            GlassSurface(Modifier.fillMaxWidth(), RoundedCornerShape(20.dp)) {
                Column(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                    if (state.profiles.isNotEmpty()) MoodCollectionLink("Your moods", Icons.Filled.LibraryMusic) {
                        context.navController.navigate(MoodLibraryRoute)
                    }
                    if (hasHistory) {
                        if (state.profiles.isNotEmpty()) HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                        MoodCollectionLink("Recently played", Icons.AutoMirrored.Filled.List) {
                            context.navController.navigate(MoodHistoryRoute)
                        }
                    }
                }
            }
        }
        if (upcoming.isNotEmpty()) item(key = "queue-heading") {
            Text("Up next", Modifier.padding(start = 4.dp, top = 4.dp), style = MaterialTheme.typography.titleMedium)
        }
        items(upcoming, key = { "queue:${it.id}" }) { entry ->
            MoodTrackRow(context, entry.track, if (entry.trial) "Trying a different mood" else null)
        }
    }
    if (settings && profile != null) MoodSettings(profile, dismiss = { settings = false }) { discovery, days ->
        settings = false
        service.configure(profile.id, discovery, days)
    }
    naming?.let { selected ->
        MoodNameDialog(selected, onDismiss = { naming = null }) { name ->
            naming = null
            service.rename(selected.id, name)
        }
    }
}

@Composable
private fun MoodCollectionLink(title: String, icon: ImageVector, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).heightIn(min = 54.dp)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun MoodTrackRow(context: ViewContext, track: MoodTrackRef, label: String? = null, highlighted: Boolean = false) {
    if (label != null) {
        Text(label, Modifier.padding(horizontal = 12.dp), style = MaterialTheme.typography.labelLarge)
    }
    val song = context.symphony.moods.song(track)
    if (song != null) {
        SongCard(context, song, highlighted = highlighted, autoHighlight = false,
            disableHeartIcon = true, showOptions = false)
    } else {
        Column(Modifier.padding(12.dp)) {
            Text(track.title, style = MaterialTheme.typography.bodyMedium)
            Text(track.artists.joinToString(), style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
fun MoodPlayerReactions(context: ViewContext, songId: String) {
    val state by context.symphony.moods.state.collectAsState()
    val profile = state.profile ?: return
    if (!state.attached) return
    val tag = context.symphony.moods.playbackTag(songId) ?: return
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        TextButton(onClick = { context.navController.navigate(MoodSessionsRoute) }) { Text("Mood session · ${moodDisplayName(profile)}") }
        if (tag.trial) Text("Trying a different mood")
        MoodReactionButtons(context, profile, tag.track)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MoodReactionButtons(context: ViewContext, profile: MoodProfile, track: MoodTrackRef) {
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MoodSeedPicker(context: ViewContext) {
    val allIds by context.symphony.groove.song.all.collectAsState()
    val indexing by context.symphony.semanticSearch.indexingState.collectAsState()
    val indexReady by context.symphony.semanticSearch.isReady.collectAsState()
    var query by rememberSaveable { mutableStateOf("") }
    var selected by rememberSaveable { mutableStateOf(listOf<String>()) }
    var ordered by rememberSaveable { mutableStateOf(false) }
    val rows by produceState<List<Song>>(emptyList(), allIds, query) {
        value = withContext(Dispatchers.Default) {
            val term = query.trim()
            context.symphony.groove.song.get(allIds).filter { song ->
                song.title.contains(term, true) || song.artists.any { it.contains(term, true) } ||
                    song.album.orEmpty().contains(term, true)
            }.sortedBy { it.title.lowercase() }
        }
    }
    GlassSettingsScaffold(context, "Starting songs") { padding ->
        Column(Modifier.fillMaxSize().padding(padding).imePadding().padding(horizontal = 14.dp)) {
            GlassSurface(Modifier.fillMaxWidth(), RoundedCornerShape(20.dp)) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(!ordered, { ordered = false }, { Text("Library") })
                        FilterChip(ordered, { ordered = true }, { Text("Selected (${selected.size})") })
                    }
                    if (!ordered) {
                        OutlinedTextField(
                            query, { query = it }, Modifier.fillMaxWidth(), singleLine = true,
                            shape = RoundedCornerShape(24.dp),
                            label = { Text("Search library") },
                            leadingIcon = { Icon(Icons.Filled.Search, null) },
                        )
                        TextButton(onClick = { context.navController.navigate(IndexSongsSettingsRoute) }) { Text("Analyze songs") }
                    }
                }
            }
            key(ordered) {
                LazyColumn(Modifier.weight(1f).fillMaxWidth().hazeSource(state = LocalHazeState.current, zIndex = 1f)) {
                    if (ordered) {
                        if (selected.isEmpty()) item {
                            Text("Choose songs from the library.", Modifier.padding(12.dp))
                        }
                        items(selected.size, key = { selected[it] }) { index ->
                            val id = selected[index]
                            val song = context.symphony.groove.song.get(id)
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.weight(1f)) {
                                    if (song != null) SongCard(
                                        context, song, autoHighlight = false, disableHeartIcon = true, showOptions = false,
                                        thumbnailLabel = { Text("${index + 1}") },
                                    ) else Text("Song unavailable", Modifier.padding(12.dp))
                                }
                                IconButton(enabled = index > 0, onClick = {
                                    selected = selected.toMutableList().apply { add(index - 1, removeAt(index)) }
                                }) { Icon(Icons.Filled.ExpandLess, "Move up") }
                                IconButton(onClick = { selected = selected - id }) { Icon(Icons.Filled.Close, "Remove") }
                            }
                        }
                    } else {
                        if (rows.isEmpty()) item {
                            Text("No songs found.", Modifier.padding(12.dp))
                        }
                        items(rows, key = { it.id }) { song ->
                            val indexed by produceState<Boolean?>(null, song, indexing.isActive, indexReady) {
                                value = withContext(Dispatchers.IO) {
                                    context.symphony.semanticSearch.getMoodEmbedding(song.path, song.title,
                                        song.artists.joinToString(), song.duration) != null
                                }
                            }
                            val checked = song.id in selected
                            val enabled = indexed == true || checked
                            val toggle = { selected = if (checked) selected - song.id else selected + song.id }
                            SongCard(
                                context, song, highlighted = checked, autoHighlight = false,
                                disableHeartIcon = true, showOptions = false,
                                leading = { Checkbox(checked, null, enabled = enabled, modifier = Modifier.padding(end = 10.dp)) },
                                thumbnailLabel = if (indexed == false) { { Text("Unanalyzed") } } else null,
                                onClick = toggle.takeIf { enabled },
                            )
                        }
                    }
                }
            }
            GlassSurface(Modifier.fillMaxWidth().padding(vertical = 8.dp), CircleShape) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("${selected.size} selected", Modifier.weight(1f))
                    Button(enabled = selected.isNotEmpty(), onClick = {
                        context.symphony.moods.create(selected)
                        context.navController.popBackStack()
                    }) { Text("Start mood") }
                }
            }
        }
    }
}
