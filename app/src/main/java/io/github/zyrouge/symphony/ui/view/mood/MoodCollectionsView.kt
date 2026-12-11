package io.github.zyrouge.symphony.ui.view.mood

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Save
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import dev.chrisbanes.haze.hazeSource
import io.github.zyrouge.symphony.services.mood.MoodProfile
import io.github.zyrouge.symphony.ui.components.GlassSettingsScaffold
import io.github.zyrouge.symphony.ui.components.GlassSurface
import io.github.zyrouge.symphony.ui.components.LocalHazeState
import io.github.zyrouge.symphony.ui.helpers.ViewContext
import kotlinx.serialization.Serializable
import java.text.DateFormat
import java.util.Date

@Serializable
internal object MoodLibraryRoute

@Serializable
internal object MoodHistoryRoute

internal fun moodDisplayName(profile: MoodProfile): String =
    if (profile.saved) profile.name else profile.seeds.firstOrNull()?.title ?: profile.name

@Composable
internal fun MoodLibraryView(context: ViewContext) {
    val service = context.symphony.moods
    val state by service.state.collectAsState()
    val (saved, recent) = remember(state.profiles) { state.profiles.partition { it.saved } }
    var naming by remember { mutableStateOf<MoodProfile?>(null) }
    var deleting by remember { mutableStateOf<MoodProfile?>(null) }

    fun open(profile: MoodProfile, fresh: Boolean) {
        if (fresh || !state.attached || state.profile?.id != profile.id) {
            service.resume(profile.id, fresh)
        }
        context.navController.popBackStack()
    }

    GlassSettingsScaffold(context, "Your moods") { padding ->
        LazyColumn(
            Modifier.fillMaxSize().padding(padding).clipToBounds()
                .hazeSource(state = LocalHazeState.current, zIndex = 1f),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
        ) {
            if (state.profiles.isEmpty()) item {
                Text("No moods yet", Modifier.padding(12.dp), style = MaterialTheme.typography.titleMedium)
            }
            for ((label, profiles) in listOf("Saved" to saved, "Recent" to recent)) {
                if (profiles.isEmpty()) continue
                item(key = label) {
                    Text(label, Modifier.padding(start = 4.dp, top = 4.dp, bottom = 2.dp),
                        style = MaterialTheme.typography.titleMedium)
                }
                items(profiles, key = { it.id }) { mood ->
                    MoodLibraryRow(
                        context = context,
                        mood = mood,
                        current = state.attached && state.profile?.id == mood.id,
                        enabled = !state.busy,
                        onOpen = { open(mood, fresh = false) },
                        onFresh = { open(mood, fresh = true) },
                        onName = { naming = mood },
                        onDelete = { deleting = mood },
                    )
                }
            }
        }
    }

    naming?.let { mood ->
        MoodNameDialog(mood, onDismiss = { naming = null }) { name ->
            naming = null
            service.rename(mood.id, name)
        }
    }
    deleting?.let { mood ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete mood?") },
            text = { Text("“${moodDisplayName(mood)}” and its reactions will be removed. Listening history is kept.") },
            confirmButton = {
                TextButton(onClick = { deleting = null; service.delete(mood.id) }) {
                    Text("Delete", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun MoodLibraryRow(
    context: ViewContext,
    mood: MoodProfile,
    current: Boolean,
    enabled: Boolean,
    onOpen: () -> Unit,
    onFresh: () -> Unit,
    onName: () -> Unit,
    onDelete: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    val seed = mood.seeds.firstOrNull()
    val song = seed?.let(context.symphony.moods::song)
    val modified = remember(mood.updatedAt) { DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(mood.updatedAt)) }
    val subtitle = when {
        current -> "Current session"
        mood.saved -> seed?.title.orEmpty()
        else -> listOfNotNull(seed?.artists?.joinToString()?.takeIf(String::isNotBlank), modified)
            .joinToString(" · ")
    }
    GlassSurface(Modifier.fillMaxWidth(), RoundedCornerShape(18.dp), tintAlpha = if (current) 0.46f else 0.34f) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier.weight(1f)
                    .clickable(enabled = enabled, role = Role.Button, onClickLabel = if (current) "Open current mood" else "Continue mood", onClick = onOpen)
                    .padding(start = 12.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier.size(46.dp).clip(RoundedCornerShape(10.dp))
                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Filled.LibraryMusic, null, tint = MaterialTheme.colorScheme.primary)
                    if (song != null) {
                        AsyncImage(song.createArtworkImageRequest(context.symphony).build(), null,
                            modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    }
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(moodDisplayName(mood), style = MaterialTheme.typography.titleSmall,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (subtitle.isNotBlank()) Text(subtitle, style = MaterialTheme.typography.bodySmall,
                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                        color = if (current) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Icon(if (current) Icons.AutoMirrored.Filled.PlaylistPlay else Icons.Filled.PlayArrow, null,
                    modifier = Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
            }
            Box {
                IconButton(enabled = enabled, onClick = { menu = true }) {
                    Icon(Icons.Filled.MoreVert, "Options for ${moodDisplayName(mood)}")
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(
                        text = { Text("Fresh queue") },
                        leadingIcon = { Icon(Icons.AutoMirrored.Filled.PlaylistPlay, null) },
                        onClick = { menu = false; onFresh() },
                    )
                    DropdownMenuItem(
                        text = { Text(if (mood.saved) "Rename" else "Save mood") },
                        leadingIcon = { Icon(if (mood.saved) Icons.Filled.Edit else Icons.Filled.Save, null) },
                        onClick = { menu = false; onName() },
                    )
                    DropdownMenuItem(
                        text = { Text("Delete", color = MaterialTheme.colorScheme.error) },
                        leadingIcon = { Icon(Icons.Filled.Delete, null, tint = MaterialTheme.colorScheme.error) },
                        onClick = { menu = false; onDelete() },
                    )
                }
            }
        }
    }
}

@Composable
internal fun MoodHistoryView(context: ViewContext) {
    val state by context.symphony.moods.state.collectAsState()
    val profile = state.profile
    val runId = state.run?.id
    val visits = remember(runId, state.visits) {
        state.visits.filter { it.runId == runId }.asReversed()
    }
    GlassSettingsScaffold(context, "Recently played") { padding ->
        LazyColumn(
            Modifier.fillMaxSize().padding(padding).clipToBounds()
                .hazeSource(state = LocalHazeState.current, zIndex = 1f),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
        ) {
            if (profile == null || visits.isEmpty()) item {
                Text("No songs played in this mood yet", Modifier.padding(12.dp),
                    style = MaterialTheme.typography.titleMedium)
            }
            if (profile != null) items(visits, key = { it.id }) { visit ->
                GlassSurface(Modifier.fillMaxWidth(), RoundedCornerShape(18.dp)) {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp)) {
                        MoodTrackRow(context, visit.track)
                        Box(Modifier.padding(start = 12.dp, end = 12.dp, bottom = 4.dp)) {
                            MoodReactionButtons(context, profile, visit.track)
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun MoodNameDialog(profile: MoodProfile, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var name by remember(profile.id) { mutableStateOf(if (profile.saved) profile.name else "") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (profile.saved) "Rename mood" else "Save mood") },
        text = {
            OutlinedTextField(name, { name = it.take(100) }, label = { Text("Name") }, singleLine = true)
        },
        confirmButton = {
            TextButton(enabled = name.isNotBlank(), onClick = { onSave(name.trim()) }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
