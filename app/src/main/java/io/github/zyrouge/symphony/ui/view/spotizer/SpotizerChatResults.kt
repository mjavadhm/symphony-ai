package io.github.zyrouge.symphony.ui.view.spotizer

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import io.github.zyrouge.symphony.services.spotizer.SpotizerChatResult
import io.github.zyrouge.symphony.services.spotizer.SpotizerDownloadManager
import io.github.zyrouge.symphony.ui.components.GlassSurface
import io.github.zyrouge.symphony.ui.helpers.ViewContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SpotizerChatResults(context: ViewContext, result: SpotizerChatResult) {
    val spotizer = context.symphony.spotizer
    val currentServer by spotizer.settings.serverBaseUrl.collectAsState()
    val jobs by spotizer.downloads.items.collectAsState()
    val songIds by context.symphony.groove.song.all.collectAsState()
    val onDevice by produceState(emptySet<Long>(), result, songIds) {
        value = withContext(Dispatchers.IO) {
            result.tracks.filter(spotizer.isTrackOnDevice).mapNotNull { it.id }.toSet()
        }
    }
    val queuedIds = remember(jobs, result.server) {
        jobs.filter { it.server == result.server && (it.isActive || it.phase == SpotizerDownloadManager.Phase.Done) }
            .mapNotNull { it.track.id }.toSet()
    }
    val scope = rememberCoroutineScope()
    var included by remember(result) { mutableStateOf(result.tracks.mapNotNull { it.id }.toSet()) }
    var expanded by remember(result) { mutableStateOf(false) }
    var adding by remember { mutableStateOf(false) }
    var summary by remember(result) { mutableStateOf<String?>(null) }
    val sameServer = currentServer == result.server
    val selected = included - onDevice - queuedIds
    val visible = if (expanded) result.tracks else result.tracks.take(4)

    GlassSurface(Modifier.fillMaxWidth(), RoundedCornerShape(20.dp)) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Filled.CloudDownload, null, tint = MaterialTheme.colorScheme.primary)
                Text("Spotizer", style = MaterialTheme.typography.titleMedium)
            }
            if (!sameServer) Text("This list belongs to a different Spotizer server. Search again to refresh it.")
            if (result.tracks.isEmpty()) {
                Text(
                    if (result.failedSearches > 0) "Couldn't verify any tracks in Spotizer. Try the search again."
                    else "No matching tracks outside your device library. Try asking for different songs.",
                    style = MaterialTheme.typography.bodyMedium,
                )
            } else {
                if (result.tracks.size < result.requested) {
                    Text("Found ${result.tracks.size} of ${result.requested} requested tracks.",
                        style = MaterialTheme.typography.bodySmall)
                }
                if (result.failedSearches > 0) Text("Some catalog searches failed.", style = MaterialTheme.typography.bodySmall)
                visible.forEachIndexed { index, track ->
                    val id = track.id
                    val eligible = id != null && id !in onDevice && id !in queuedIds
                    val checked = id != null && id in selected
                    val enabled = eligible && sameServer && !adding
                    val toggle: (Boolean) -> Unit = { checked ->
                        if (id != null) included = if (checked) included + id else included - id
                    }
                    val status = when {
                        id != null && id in onDevice -> "On this device"
                        id != null && id in queuedIds -> "In downloads"
                        else -> null
                    }
                    Row(
                        Modifier.fillMaxWidth()
                            .toggleable(checked, enabled = enabled, role = Role.Checkbox, onValueChange = toggle)
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Checkbox(checked, onCheckedChange = null, enabled = enabled)
                        AsyncImage(track.smallCover, null, contentScale = ContentScale.Crop,
                            modifier = Modifier.size(36.dp).clip(RoundedCornerShape(8.dp)))
                        Column(Modifier.weight(1f)) {
                            Text("${index + 1}. ${track.title.orEmpty()}", style = MaterialTheme.typography.bodyLarge)
                            Text(listOfNotNull(track.artist, track.album).joinToString(" · "),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (status != null) Text(status, style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
                if (result.tracks.size > 4) {
                    TextButton(onClick = { expanded = !expanded }) {
                        Text(if (expanded) "Show less" else "Show all ${result.tracks.size} tracks")
                    }
                }
                summary?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall)
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Button(
                        enabled = selected.isNotEmpty() && sameServer && !adding,
                        onClick = {
                            adding = true
                            val pending = result.tracks.filter { track -> track.id?.let(selected::contains) == true }
                            scope.launch {
                                try {
                                    val eligible = withContext(Dispatchers.IO) {
                                        pending.filterNot(spotizer.isTrackOnDevice)
                                    }
                                    if (spotizer.settings.serverBaseUrl.value != result.server) {
                                        summary = "Spotizer server changed. Search again."
                                    } else {
                                        val added = eligible.count { spotizer.downloads.enqueueTrack(it, result.server) }
                                        summary = if (added == pending.size) "$added added to downloads"
                                        else "$added added · ${pending.size - added} already on this device or queued"
                                    }
                                } finally {
                                    adding = false
                                }
                            }
                        },
                    ) { Text(if (adding) "Adding…" else "Add ${selected.size} to downloads") }
                    TextButton(onClick = { context.navController.navigate(SpotizerDownloadsViewRoute) }) {
                        Text("Open downloads")
                    }
                }
            }
        }
    }
}
