package io.github.zyrouge.symphony.services.llm

import io.github.zyrouge.symphony.services.groove.repositories.SongTextSearch
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class DiscoverChatActionTest {
    @Test fun `online searches accept named candidates and bound the requested count`() {
        val action = parseChatAction("""
            {"action":"search_online","reply":"Looking in Spotizer","count":99,
             "tracks":[{"title":"Teardrop","artist":"Massive Attack","album":null},{"title":"Missing artist"}]}
        """.trimIndent()) as DiscoverChatAction.SearchOnline
        assertEquals(12, action.count)
        assertEquals("Teardrop", action.candidates.single().title)
        assertNull(action.candidates.single().album)
    }

    @Test fun `online selection requires explicit all or valid numbered choices`() {
        assertEquals(listOf(3, 1), (parseChatAction(
            """{"action":"select_online","numbers":[3,1,3]}"""
        ) as DiscoverChatAction.SelectOnline).numbers)
        assertNull((parseChatAction("""{"action":"select_online","all":true}""") as DiscoverChatAction.SelectOnline).numbers)
        assertTrue(parseChatAction("""{"action":"select_online","numbers":[1,0]}""") is DiscoverChatAction.Failed)
        assertTrue(parseChatAction("""{"action":"select_online","all":true,"numbers":[2]}""") is DiscoverChatAction.Failed)
    }

    @Test fun `semantic search stays available and unsupported playback actions cannot execute`() {
        assertTrue(parseChatAction("""{"action":"search","prompts":["soft piano"]}""") is DiscoverChatAction.Search)
        assertTrue(parseChatAction("""{"action":"play_playlist","playlist":"Test"}""") is DiscoverChatAction.Ask)
    }

    @Test fun `local lookup keeps the user spelling for the shared search`() {
        val request = (parseChatAction(
            """{"action":"library","tracks":[{"query":"somwhere","artist":"Linkin Park"}]}"""
        ) as DiscoverChatAction.Library).request
        assertTrue(request.isLookup)
        assertEquals(listOf(LibraryTrackReference.Query("somwhere", "Linkin Park", null)), request.tracks)
    }

    @Test fun `a local command can queue verified references and update a playlist together`() {
        val request = (parseChatAction("""
            {"action":"library","tracks":[{"number":2},{"current":true}],"queue":"next","playlist":"Late Night"}
        """.trimIndent()) as DiscoverChatAction.Library).request
        assertFalse(request.isLookup)
        assertEquals(LibraryQueuePosition.NEXT, request.queue)
        assertEquals("Late Night", request.playlist)
        assertEquals(listOf(LibraryTrackReference.Numbered(2), LibraryTrackReference.Current), request.tracks)
    }

    @Test fun `unsupported or partly invalid commands fail as a whole`() {
        listOf(
            """{"tracks":[{"id":"made-up"}],"play":true}""",
            """{"tracks":[{"query":"Track"},{"number":0}],"queue":"end"}""",
            """{"tracks":[{"number":"2"}],"play":true}""",
            """{"tracks":[{"number":2,"current":true}],"play":true}""",
            """{"tracks":[{"query":"Track"}],"queue":"later"}""",
            """{"tracks":[{"query":"Track"}],"playlist":""}""",
            """{"tracks":[{"query":"Track"}],"play":true,"queue":"end"}""",
            """{"tracks":[{"query":"Track"}],"delete_playlist":true}""",
        ).forEach { fields ->
            val text = """{"action":"library",${fields.removePrefix("{")}"""
            assertTrue(parseChatAction(text) is DiscoverChatAction.Failed, text)
        }
    }

    @Test fun `exact duplicates stay selectable and a typo still produces local candidates`() {
        val library = listOf(
            SongTextSearch.Track("album", "Somewhere I Belong", artists = listOf("Linkin Park"), album = "Meteora"),
            SongTextSearch.Track("live", "Somewhere I Belong", artists = listOf("Linkin Park"), album = "Live in Texas"),
            SongTextSearch.Track("unrelated", "Somewhere Only We Know", artists = listOf("Keane")),
        )
        val exact = SongTextSearch.search("Somewhere I Belong", library.asSequence())
        assertEquals(listOf("album", "live"), libraryWriteMatches(exact))
        assertTrue(exact.all(SongTextSearch::isExactMatch))
        val typo = SongTextSearch.search("somwhere i belong", library.asSequence())
        assertEquals(listOf("album", "live"), libraryWriteMatches(typo))
        assertFalse(typo.any(SongTextSearch::isExactMatch))
    }

    @Test fun `an option changes only its own target in a pending command`() {
        val request = LibraryChatRequest(
            listOf(LibraryTrackReference.Numbered(1), LibraryTrackReference.Query("Home", null, null)),
            play = false,
            queue = LibraryQueuePosition.NEXT,
            playlist = "Late Night",
        )
        val draft = LibraryChatDraft(request, listOf("original"), "current", mapOf(0 to "original"))
        val choice = LibraryChatResolution.Choice("Choose", draft, listOf("acoustic", "live"), trackIndex = 1)
        assertNull(choice.select(3))
        val selected = requireNotNull(choice.select(2))
        assertEquals(mapOf(0 to "original", 1 to "live"), selected.chosenSongs)
        val destination = LibraryChatResolution.Choice("Choose", selected, listOf("playlist-a", "playlist-b"))
        assertEquals(selected.copy(chosenPlaylist = "playlist-b"), destination.select(2))
    }
}
