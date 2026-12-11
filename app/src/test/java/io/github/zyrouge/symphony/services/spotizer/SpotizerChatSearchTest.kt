package io.github.zyrouge.symphony.services.spotizer

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.io.IOException

class SpotizerChatSearchTest {
    @Test fun `verified picks respect names albums and local exclusions even with search failures`() = runBlocking {
        val result = searchSpotizerForChat(
            listOf(
                SpotizerChatCandidate("Teardrop", "Massive Attack", "Mezzanine"),
                SpotizerChatCandidate("Lucky", "Radiohead"),
                SpotizerChatCandidate("Unknown", "Missing"),
                SpotizerChatCandidate("No Surprises", "Radiohead"),
            ), count = 3, server = "https://example.test",
            lookup = { query ->
                when (query) {
                    "Teardrop Massive Attack" -> listOf(
                        SpotizerTrack(id = 1, title = "Teardrop", artist = "Cover Band", album = "Mezzanine"),
                        SpotizerTrack(id = 2, title = "Teardrop", artist = "Massive Attack", album = "Live EP"),
                    )
                    "Teardrop Massive Attack Mezzanine" ->
                        listOf(SpotizerTrack(id = 3, title = "Teardrop", artist = "Massive Attack", album = "Mezzanine"))
                    "Lucky Radiohead" -> listOf(SpotizerTrack(id = 4, title = "Lucky", artist = "Radiohead"))
                    "Unknown Missing" -> throw IOException("Unavailable")
                    else -> listOf(SpotizerTrack(id = 5, title = "No Surprises", artist = "Radiohead"))
                }
            },
            onDevice = { it.id == 4L },
        )
        assertEquals(listOf(3L, 5L), result.tracks.map { it.id })
        assertEquals(1, result.failedSearches)
    }

    @Test fun `selection can only reference positions of verified results and survives restoration`() {
        val result = SpotizerChatResult("https://example.test",
            listOf(SpotizerTrack(id = 15, title = "First"), SpotizerTrack(id = 91, title = "Second")), 2)
        val restored = Json.decodeFromString(SpotizerChatResult.serializer(), Json.encodeToString(SpotizerChatResult.serializer(), result))
        assertEquals(listOf(91L, 15L), restored.select(listOf(2, 1))?.tracks?.map { it.id })
        assertEquals(restored, restored.select(null))
        assertNull(restored.select(listOf(1, 15)))
    }
}
