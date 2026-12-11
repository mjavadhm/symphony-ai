package io.github.zyrouge.symphony.ui.components

import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.ThumbUp
import androidx.compose.material.icons.filled.ThumbDown
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import io.github.zyrouge.symphony.services.groove.Song
import io.github.zyrouge.symphony.ui.helpers.ViewContext
import io.github.zyrouge.symphony.ui.view.AlbumArtistViewRoute
import io.github.zyrouge.symphony.ui.view.AlbumViewRoute
import io.github.zyrouge.symphony.ui.view.ArtistViewRoute
import io.github.zyrouge.symphony.utils.Logger
import kotlinx.coroutines.launch

@Composable
fun SongCard(
    context: ViewContext,
    song: Song,
    highlighted: Boolean = false,
    autoHighlight: Boolean = true,
    disableHeartIcon: Boolean = false,
    leading: @Composable () -> Unit = {},
    thumbnailLabel: (@Composable () -> Unit)? = null,
    thumbnailLabelStyle: SongCardThumbnailLabelStyle = SongCardThumbnailLabelStyle.Default,
    trailingOptionsContent: (@Composable ColumnScope.(() -> Unit) -> Unit)? = null,
    showOptions: Boolean = true,
    onClick: (() -> Unit)? = null,
) {
    val queue by context.symphony.radio.observatory.queue.collectAsState()
    val queueIndex by context.symphony.radio.observatory.queueIndex.collectAsState()
    val isCurrentPlaying by remember(autoHighlight, song, queue) {
        derivedStateOf { autoHighlight && song.id == queue.getOrNull(queueIndex) }
    }
    val favoriteSongIds by context.symphony.groove.playlist.favorites.collectAsState()
    val isFavorite by remember(favoriteSongIds, song) {
        derivedStateOf { favoriteSongIds.contains(song.id) }
    }

    val isSemanticSearchEnabled by context.symphony.settings.isSemanticSearchEnabled.flow.collectAsState()
    val isSemanticSearchReady by context.symphony.semanticSearch.isReady.collectAsState()
    val showAiOption = isSemanticSearchEnabled && isSemanticSearchReady

    val isEmbedded = remember(song, showAiOption, showOptions) {
        if (showAiOption && showOptions) {
            context.symphony.semanticSearch.repository?.isTrackEmbedded(
                title = song.title,
                artist = song.artists.joinToString(),
                durationMs = song.duration
            ) ?: false
        } else false
    }

    val content: @Composable () -> Unit = {
        Box(modifier = Modifier.padding(12.dp, 12.dp, 4.dp, 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                leading()
                Box {
                    AsyncImage(
                        song.createArtworkImageRequest(context.symphony).build(),
                        null,
                        modifier = Modifier
                            .size(45.dp)
                            .clip(RoundedCornerShape(10.dp)),
                    )
                    thumbnailLabel?.let { it ->
                        val backgroundColor =
                            thumbnailLabelStyle.backgroundColor(MaterialTheme.colorScheme)
                        val contentColor =
                            thumbnailLabelStyle.contentColor(MaterialTheme.colorScheme)

                        Box(
                            modifier = Modifier
                                .offset(y = 8.dp)
                                .align(Alignment.BottomCenter)
                        ) {
                            Box(
                                modifier = Modifier
                                    .background(
                                        backgroundColor,
                                        RoundedCornerShape(4.dp)
                                    )
                                    .padding(3.dp, 0.dp)
                            ) {
                                ProvideTextStyle(
                                    MaterialTheme.typography.labelSmall.copy(
                                        color = contentColor
                                    )
                                ) { it() }
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.width(16.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        song.title,
                        style = MaterialTheme.typography.bodyMedium.copy(
                            color = when {
                                highlighted || isCurrentPlaying -> MaterialTheme.colorScheme.primary
                                else -> LocalTextStyle.current.color
                            }
                        ),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val artistText = buildString {
                        if (song.artists.isNotEmpty()) {
                            append(song.artists.joinToString())
                        }
                        if (isEmbedded) {
                            if (isNotEmpty()) append(" • ")
                            append("✨")
                        }
                    }

                    if (artistText.isNotEmpty()) {
                        Text(
                            artistText,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (showOptions || (!disableHeartIcon && isFavorite)) Spacer(modifier = Modifier.width(15.dp))

                Row {
                    if (!disableHeartIcon && isFavorite) {
                        IconButton(
                            modifier = Modifier.offset(4.dp, 0.dp),
                            onClick = {
                                context.symphony.groove.playlist.unfavorite(song.id)
                            }
                        ) {
                            Icon(
                                Icons.Filled.Favorite,
                                null,
                                modifier = Modifier.size(24.dp),
                                tint = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }

                    if (showOptions) {
                        var showOptionsMenu by remember { mutableStateOf(false) }
                        IconButton(
                            onClick = { showOptionsMenu = !showOptionsMenu }
                        ) {
                            Icon(
                                Icons.Filled.MoreVert,
                                null,
                                modifier = Modifier.size(24.dp),
                            )
                            SongDropdownMenu(
                                context,
                                song,
                                isFavorite = isFavorite,
                                isEmbedded = isEmbedded,
                                trailingContent = trailingOptionsContent,
                                expanded = showOptionsMenu,
                                onDismissRequest = {
                                    showOptionsMenu = false
                                }
                            )
                        }
                    }
                }
            }
        }
    }
    val colors = CardDefaults.cardColors(containerColor = Color.Transparent)
    if (onClick == null) {
        Card(modifier = Modifier.fillMaxWidth(), colors = colors) { content() }
    } else {
        Card(modifier = Modifier.fillMaxWidth(), colors = colors, onClick = onClick) { content() }
    }
}

@Composable
fun SongDropdownMenu(
    context: ViewContext,
    song: Song,
    isFavorite: Boolean,
    isEmbedded: Boolean = false,
    trailingContent: (@Composable ColumnScope.(() -> Unit) -> Unit)? = null,
    expanded: Boolean,
    onDismissRequest: () -> Unit,
) {
    val coroutineScope = rememberCoroutineScope()
    var showInfoDialog by remember { mutableStateOf(false) }
    var showAddToPlaylistDialog by remember { mutableStateOf(false) }
    var showDeleteFromDeviceDialog by remember { mutableStateOf(false) }
    var isCreatingAiPlaylist by remember { mutableStateOf(false) }

    val isSemanticSearchEnabled by context.symphony.settings.isSemanticSearchEnabled.flow.collectAsState()
    val isSemanticSearchReady by context.symphony.semanticSearch.isReady.collectAsState()
    val showAiOption = isSemanticSearchEnabled && isSemanticSearchReady

    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismissRequest
    ) {
        DropdownMenuItem(
            text = { Text("Find missing lyrics") },
            onClick = {
                onDismissRequest()
                context.navController.navigate(io.github.zyrouge.symphony.ui.view.settings.LyricsSettingsViewRoute(songId = song.id))
            },
        )
        DropdownMenuItem(
            leadingIcon = {
                Icon(Icons.Filled.Favorite, null)
            },
            text = {
                Text(
                    if (isFavorite) context.symphony.t.Unfavorite
                    else context.symphony.t.Favorite
                )
            },
            onClick = {
                onDismissRequest()
                context.symphony.groove.playlist.run {
                    when {
                        isFavorite -> unfavorite(song.id)
                        else -> favorite(song.id)
                    }
                }
            }
        )
        DropdownMenuItem(
            leadingIcon = {
                Icon(Icons.AutoMirrored.Filled.PlaylistPlay, null)
            },
            text = {
                Text(context.symphony.t.PlayNext)
            },
            onClick = {
                onDismissRequest()
                context.symphony.radio.queue.add(
                    song.id,
                    context.symphony.radio.queue.currentSongIndex + 1
                )
            }
        )
        DropdownMenuItem(
            leadingIcon = {
                Icon(Icons.AutoMirrored.Filled.PlaylistPlay, null)
            },
            text = {
                Text(context.symphony.t.AddToQueue)
            },
            onClick = {
                onDismissRequest()
                context.symphony.radio.queue.add(song.id)
            }
        )
        DropdownMenuItem(
            leadingIcon = {
                Icon(Icons.AutoMirrored.Filled.PlaylistAdd, null)
            },
            text = {
                Text(context.symphony.t.AddToPlaylist)
            },
            onClick = {
                onDismissRequest()
                showAddToPlaylistDialog = true
            }
        )
        if (showAiOption) {
            DropdownMenuItem(
                leadingIcon = { Icon(Icons.Filled.Radio, null) },
                text = { Text("Start Radio") },
                onClick = {
                    onDismissRequest()
                    context.symphony.radio.shorty.startRadio(song.id)
                    Toast.makeText(
                        context.activity,
                        "Radio started — similar songs will keep coming 📻",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            )
            DropdownMenuItem(
                leadingIcon = { Icon(Icons.Filled.ThumbUp, null) },
                text = { Text("More like this") },
                onClick = {
                    onDismissRequest()
                    coroutineScope.launch {
                        context.symphony.recommendation.setFeedback(song, true)
                        Toast.makeText(context.activity, "Got it 👍 — your mixes will lean into this", Toast.LENGTH_SHORT).show()
                    }
                }
            )
            DropdownMenuItem(
                leadingIcon = { Icon(Icons.Filled.ThumbDown, null) },
                text = { Text("Less like this") },
                onClick = {
                    onDismissRequest()
                    coroutineScope.launch {
                        context.symphony.recommendation.setFeedback(song, false)
                        Toast.makeText(context.activity, "Got it 👎 — this won't show up in your mixes", Toast.LENGTH_SHORT).show()
                    }
                }
            )
            if (!isEmbedded) {
                var isEmbedding by remember { mutableStateOf(false) }
                DropdownMenuItem(
                    leadingIcon = {
                        Icon(Icons.Filled.AutoAwesome, null)
                    },
                    text = {
                        Text(if (isEmbedding) "Indexing..." else "Index with AI")
                    },
                    enabled = !isEmbedding,
                    onClick = {
                        isEmbedding = true
                        coroutineScope.launch {
                            try {
                                Toast.makeText(context.activity, "Embedding ${song.title}...", Toast.LENGTH_SHORT).show()
                                val result = context.symphony.semanticSearch.embedSongLocal(song)
                                if (result.isSuccess) {
                                    Toast.makeText(context.activity, "Embedded successfully!", Toast.LENGTH_SHORT).show()
                                } else {
                                    Toast.makeText(context.activity, "Failed: ${result.exceptionOrNull()?.message}", Toast.LENGTH_LONG).show()
                                }
                            } finally {
                                isEmbedding = false
                                onDismissRequest()
                            }
                        }
                    }
                )
            }
            DropdownMenuItem(
                leadingIcon = {
                    Icon(Icons.Filled.AutoAwesome, null)
                },
                text = {
                    Text(if (isCreatingAiPlaylist) "Creating..." else "Make a playlist by AI")
                },
                enabled = !isCreatingAiPlaylist,
                onClick = {
                    onDismissRequest()
                    isCreatingAiPlaylist = true
                    coroutineScope.launch {
                        try {
                            val similarResults = context.symphony.semanticSearch.findSimilarSongs(
                                title = song.title,
                                artist = song.artists.firstOrNull() ?: "",
                                durationSeconds = (song.duration / 1000).toInt()
                            )
                            val allSongs = context.symphony.groove.song.values()
                            val matchedSongIds = mutableListOf(song.id)
                            
                            for (result in similarResults) {
                                val track = result.track
                                val matched = allSongs.find { s ->
                                    val titleMatch = track.title?.equals(s.title, ignoreCase = true) == true
                                    val artistMatch = if (!track.artist.isNullOrEmpty() && s.artists.isNotEmpty()) {
                                        val sArtist = s.artists.joinToString(", ")
                                        track.artist!!.contains(sArtist, ignoreCase = true) || sArtist.contains(track.artist!!, ignoreCase = true)
                                    } else true
                                    val durationMatch = kotlin.math.abs(track.durationSeconds - (s.duration / 1000).toInt()) <= 2
                                    
                                    titleMatch && artistMatch && durationMatch
                                }
                                
                                if (matched != null && !matchedSongIds.contains(matched.id)) {
                                    matchedSongIds.add(matched.id)
                                }
                            }
                            
                            if (matchedSongIds.size <= 1) {
                                Toast.makeText(
                                    context.activity,
                                    "This song isn't indexed yet, or no similar songs were found.",
                                    Toast.LENGTH_LONG
                                ).show()
                                return@launch
                            }
                            
                            val playlistTitle = "AI Mix: ${song.title}"
                            val playlist = context.symphony.groove.playlist.create(playlistTitle, matchedSongIds)
                            context.symphony.groove.playlist.add(playlist)
                            Toast.makeText(
                                context.activity,
                                "Created \"$playlistTitle\" with ${matchedSongIds.size} songs",
                                Toast.LENGTH_SHORT
                            ).show()
                        } catch (e: Exception) {
                            e.printStackTrace()
                            Toast.makeText(
                                context.activity,
                                "Couldn't create the AI playlist",
                                Toast.LENGTH_SHORT
                            ).show()
                        } finally {
                            isCreatingAiPlaylist = false
                        }
                    }
                }
            )
        }
        song.artists.forEach { artistName ->
            DropdownMenuItem(
                leadingIcon = {
                    Icon(Icons.Filled.Person, null)
                },
                text = {
                    Text("${context.symphony.t.ViewArtist}: $artistName")
                },
                onClick = {
                    onDismissRequest()
                    context.navController.navigate(ArtistViewRoute(artistName))
                }
            )
        }
        song.albumArtists.forEach { albumArtist ->
            DropdownMenuItem(
                leadingIcon = {
                    Icon(Icons.Filled.Person, null)
                },
                text = {
                    Text("${context.symphony.t.ViewAlbumArtist}: $albumArtist")
                },
                onClick = {
                    onDismissRequest()
                    context.navController.navigate(AlbumArtistViewRoute(albumArtist))
                }
            )
        }
        context.symphony.groove.album.getIdFromSong(song)?.let { albumId ->
            DropdownMenuItem(
                leadingIcon = {
                    Icon(Icons.Filled.Album, null)
                },
                text = {
                    Text(context.symphony.t.ViewAlbum)
                },
                onClick = {
                    onDismissRequest()
                    context.navController.navigate(AlbumViewRoute(albumId))
                }
            )
        }
        DropdownMenuItem(
            leadingIcon = {
                Icon(Icons.Filled.Share, null)
            },
            text = {
                Text(context.symphony.t.ShareSong)
            },
            onClick = {
                onDismissRequest()
                try {
                    val intent = Intent(Intent.ACTION_SEND).apply {
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        putExtra(Intent.EXTRA_STREAM, song.uri)
                        type = context.activity.contentResolver.getType(song.uri)
                    }
                    context.activity.startActivity(intent)
                } catch (err: Exception) {
                    Logger.error("SongCard", "share failed", err)
                    Toast.makeText(
                        context.activity,
                        context.symphony.t.ShareFailedX(err.localizedMessage ?: err.toString()),
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            }
        )
        DropdownMenuItem(
            leadingIcon = {
                Icon(Icons.Filled.Info, null)
            },
            text = {
                Text(context.symphony.t.Details)
            },
            onClick = {
                onDismissRequest()
                showInfoDialog = true
            }
        )
        DropdownMenuItem(
            leadingIcon = {
                Icon(
                    Icons.Filled.DeleteForever,
                    null,
                    tint = MaterialTheme.colorScheme.error,
                )
            },
            text = {
                Text(
                    "Delete from device",
                    color = MaterialTheme.colorScheme.error,
                )
            },
            onClick = {
                onDismissRequest()
                showDeleteFromDeviceDialog = true
            }
        )
        trailingContent?.invoke(this, onDismissRequest)
    }

    if (showInfoDialog) {
        SongInformationDialog(
            context,
            song = song,
            onDismissRequest = {
                showInfoDialog = false
            }
        )
    }

    if (showAddToPlaylistDialog) {
        AddToPlaylistDialog(
            context,
            songIds = listOf(song.id),
            onDismissRequest = {
                showAddToPlaylistDialog = false
            }
        )
    }

    if (showDeleteFromDeviceDialog) {
        DeleteSongFromDeviceDialog(
            context,
            song = song,
            onDismissRequest = {
                showDeleteFromDeviceDialog = false
            }
        )
    }
}

enum class SongCardThumbnailLabelStyle {
    Default,
    Subtle,
}

private fun SongCardThumbnailLabelStyle.backgroundColor(colorScheme: ColorScheme) = when (this) {
    SongCardThumbnailLabelStyle.Default -> colorScheme.surfaceVariant
    SongCardThumbnailLabelStyle.Subtle -> colorScheme.surfaceVariant
}

private fun SongCardThumbnailLabelStyle.contentColor(colorScheme: ColorScheme) = when (this) {
    SongCardThumbnailLabelStyle.Default -> colorScheme.primary
    SongCardThumbnailLabelStyle.Subtle -> colorScheme.onSurfaceVariant
}
