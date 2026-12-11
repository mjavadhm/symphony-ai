package io.github.zyrouge.symphony.services.llm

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

    @Test fun `local search remains supported while playback commands are not actions`() {
        assertTrue(parseChatAction("""{"action":"search","prompts":["soft piano"]}""") is DiscoverChatAction.Search)
        assertTrue(parseChatAction("""{"action":"play_playlist","playlist":"Test"}""") is DiscoverChatAction.Ask)
    }
}
