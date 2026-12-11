package io.github.zyrouge.symphony.ui.view.spotizer

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.hazeSource
import io.github.zyrouge.symphony.services.spotizer.SpotizerListImport
import io.github.zyrouge.symphony.services.spotizer.SpotizerListImport.SourceLine
import io.github.zyrouge.symphony.services.spotizer.SpotizerTrack
import io.github.zyrouge.symphony.ui.components.GlassSurface
import io.github.zyrouge.symphony.ui.components.LocalHazeState
import io.github.zyrouge.symphony.ui.helpers.ViewContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable

@Serializable
object SpotizerListImportRoute

private data class TrackReview(
    val line: SourceLine,
    val choices: List<SpotizerTrack> = emptyList(),
    val exact: SpotizerTrack? = null,
    val searchFailed: Boolean = false,
)

@Composable
fun SpotizerListImportView(context: ViewContext) {
    val server by context.symphony.spotizer.settings.serverBaseUrl.collectAsState()
    var input by rememberSaveable { mutableStateOf("") }
    SpotizerPageScaffold(context, "Import track list") { padding ->
        key(server) {
            TrackListImportContent(context, padding, server, input, onInput = { input = it })
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TrackListImportContent(
    context: ViewContext,
    padding: PaddingValues,
    server: String,
    input: String,
    onInput: (String) -> Unit,
) {
    val spotizer = context.symphony.spotizer
    val scope = rememberCoroutineScope()
    var message by remember { mutableStateOf<String?>(null) }
    var readInProgress by remember { mutableStateOf(false) }
    var search by remember { mutableStateOf<Job?>(null) }
    var done by remember { mutableIntStateOf(0) }
    var total by remember { mutableIntStateOf(0) }
    var reviews by remember { mutableStateOf<List<TrackReview>?>(null) }
    val selections = remember { mutableStateMapOf<Int, SpotizerTrack>() }
    var queued by remember { mutableStateOf<Int?>(null) }
    var skipped by remember { mutableIntStateOf(0) }

    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            readInProgress = true
            message = null
            scope.launch {
                try {
                    val text = withContext(Dispatchers.IO) {
                        val stream = context.activity.contentResolver.openInputStream(uri)
                            ?: error("Unable to read text file")
                        stream.reader(Charsets.UTF_8).use { readTrackList(it) }
                    }
                    onInput(text)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    message = if (e is IllegalArgumentException) e.message else "Couldn't read the text file."
                } finally {
                    readInProgress = false
                }
            }
        }
    }

    fun findTracks() {
        val lines = SpotizerListImport.parse(input)
        if (lines.size > SpotizerListImport.MAX_TRACKS) {
            message = "Use up to ${SpotizerListImport.MAX_TRACKS} lines at a time."
            return
        }
        message = null
        done = 0
        total = lines.size
        selections.clear()
        search = scope.launch {
            try {
                val result = mutableListOf<TrackReview>()
                // Limit the number of simultaneous queries to the configured catalog.
                for (chunk in lines.chunked(3)) {
                    val batch = coroutineScope {
                        chunk.map { line ->
                            async {
                                val track = line.track ?: return@async TrackReview(line)
                                try {
                                    val first = spotizer.client.searchTracks(
                                        "${track.title} ${track.artist}", limit = 30, server = server,
                                    )
                                    val initial = SpotizerListImport.match(track, first.results)
                                    val match = if (initial.choices.isNotEmpty()) initial else {
                                        val byAlbum = spotizer.client.searchTracks(
                                            "${track.title} ${track.album}", limit = 20, server = server,
                                        )
                                        SpotizerListImport.match(track, byAlbum.results)
                                    }
                                    TrackReview(line, match.choices, match.exact)
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (_: Exception) {
                                    TrackReview(line, searchFailed = true)
                                }
                            }
                        }.awaitAll()
                    }
                    result.addAll(batch)
                    done += batch.size
                }
                result.forEach { row -> row.exact?.let { selections[row.line.number] = it } }
                reviews = result
            } finally {
                search = null
            }
        }
    }

    val searching = search != null
    val resolved = reviews
    val distinctSelections = resolved.orEmpty().mapNotNull { selections[it.line.number] }.distinctBy { it.id }

    Column(Modifier.fillMaxSize().padding(padding).imePadding().padding(horizontal = 14.dp)) {
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth().hazeSource(state = LocalHazeState.current, zIndex = 1f),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(vertical = 8.dp),
        ) {
            if (resolved == null) {
                item {
                    GlassSurface(Modifier.fillMaxWidth(), RoundedCornerShape(20.dp)) {
                        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("One song per line", style = MaterialTheme.typography.titleMedium)
                            Text("Title | Artist | Album", style = MaterialTheme.typography.bodyMedium)
                            OutlinedTextField(
                                value = input,
                                onValueChange = { value ->
                                    if (value.length <= SpotizerListImport.MAX_CHARACTERS) {
                                        onInput(value)
                                        message = null
                                    } else message = "This list is too long. Split it into smaller lists."
                                },
                                label = { Text("Paste track list") },
                                modifier = Modifier.fillMaxWidth(),
                                enabled = !searching && !readInProgress,
                                minLines = 6,
                                maxLines = 12,
                            )
                            OutlinedButton(
                                enabled = !searching && !readInProgress,
                                onClick = { filePicker.launch(arrayOf("text/plain")) },
                            ) { Text("Open .txt file") }
                            if (readInProgress) Text("Reading file…")
                            message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                        }
                    }
                }
            } else if (queued != null) {
                item {
                    GlassSurface(Modifier.fillMaxWidth(), RoundedCornerShape(20.dp)) {
                        Column(Modifier.fillMaxWidth().padding(16.dp)) {
                            Text("${queued ?: 0} added to downloads", style = MaterialTheme.typography.titleLarge)
                            if (skipped > 0) Text("$skipped already queued")
                        }
                    }
                }
            } else {
                val matched = resolved.count { it.exact != null }
                val needsReview = resolved.count { it.exact == null && it.choices.isNotEmpty() }
                val missing = resolved.count { it.line.track != null && !it.searchFailed && it.choices.isEmpty() }
                val invalid = resolved.count { it.line.track == null }
                val failed = resolved.count { it.searchFailed }
                item {
                    GlassSurface(Modifier.fillMaxWidth(), RoundedCornerShape(20.dp)) {
                        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("Review matches", style = MaterialTheme.typography.titleLarge)
                            Text("$matched matched · $needsReview need review · $missing not found")
                            if (invalid > 0) Text("$invalid lines need editing")
                            if (failed > 0) Text("$failed searches failed. Edit or search again.")
                            message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                        }
                    }
                }
                items(resolved.sortedBy { it.exact != null }, key = { it.line.number }) { row ->
                    val selected = selections[row.line.number]
                    TrackReviewCard(row, selected) { track ->
                        if (selected == track) selections.remove(row.line.number)
                        else selections[row.line.number] = track
                    }
                }
            }
        }
        GlassSurface(Modifier.fillMaxWidth().padding(bottom = 8.dp), RoundedCornerShape(24.dp)) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
                if (searching) {
                    LinearProgressIndicator(progress = { done.toFloat() / total.coerceAtLeast(1) }, modifier = Modifier.fillMaxWidth())
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    when {
                        searching -> {
                            Text("Searching $done of $total", Modifier.padding(vertical = 12.dp))
                            TextButton(onClick = { search?.cancel() }) { Text("Cancel") }
                        }
                        queued != null -> Button(onClick = {
                            context.navController.popBackStack()
                            context.navController.navigate(SpotizerDownloadsViewRoute) { launchSingleTop = true }
                        }) { Text("Open downloads") }
                        resolved != null -> {
                            TextButton(onClick = { reviews = null; message = null }) { Text("Edit list") }
                            Button(
                                enabled = distinctSelections.isNotEmpty(),
                                onClick = {
                                    if (spotizer.settings.serverBaseUrl.value != server) {
                                        message = "Spotizer server changed. Search again."
                                    } else {
                                        val count = distinctSelections.count { spotizer.downloads.enqueueTrack(it, server) }
                                        skipped = distinctSelections.size - count
                                        queued = count
                                    }
                                },
                            ) { Text("Add ${distinctSelections.size} to downloads") }
                        }
                        else -> Button(enabled = input.isNotBlank() && !readInProgress, onClick = ::findTracks) { Text("Find tracks") }
                    }
                }
            }
        }
    }
}

@Composable
private fun TrackReviewCard(row: TrackReview, selected: SpotizerTrack?, onSelect: (SpotizerTrack) -> Unit) {
    GlassSurface(Modifier.fillMaxWidth(), RoundedCornerShape(18.dp)) {
        val exact = row.exact
        if (exact != null) {
            Row(
                Modifier.fillMaxWidth().toggleable(selected != null, role = Role.Checkbox, onValueChange = { onSelect(exact) }).padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Checkbox(checked = selected != null, onCheckedChange = null)
                Column(Modifier.weight(1f)) {
                    Text(exact.title.orEmpty(), style = MaterialTheme.typography.bodyLarge)
                    TrackMetadata(exact.artist, exact.album)
                }
            }
        } else {
            Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                val track = row.line.track
                Text(track?.title ?: row.line.text, style = MaterialTheme.typography.titleMedium)
                if (track != null) TrackMetadata(track.artist, track.album)
                val label = when {
                    track == null -> "Line ${row.line.number}: use Title | Artist | Album"
                    row.searchFailed -> "Couldn't search this track"
                    row.choices.isEmpty() -> "Not found"
                    else -> "Check the version"
                }
                Text(label, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
                row.choices.forEach { choice ->
                    Row(
                        Modifier.fillMaxWidth()
                            .selectable(selected?.id == choice.id, role = Role.RadioButton, onClick = { onSelect(choice) })
                            .padding(vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = selected?.id == choice.id, onClick = null)
                        Column {
                            Text(choice.title.orEmpty())
                            TrackMetadata(choice.artist, choice.album)
                            choice.duration?.let { duration ->
                                Text("%d:%02d".format(duration / 60, duration % 60), style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TrackMetadata(artist: String?, album: String?) {
    Text(
        listOfNotNull(artist, album).joinToString(" · "),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

private fun readTrackList(reader: java.io.Reader): String {
    val text = StringBuilder()
    val buffer = CharArray(4096)
    while (true) {
        val count = reader.read(buffer)
        if (count < 0) break
        require(text.length + count <= SpotizerListImport.MAX_CHARACTERS) {
            "This file is too long. Split it into smaller lists."
        }
        text.append(buffer, 0, count)
    }
    return text.toString()
}
