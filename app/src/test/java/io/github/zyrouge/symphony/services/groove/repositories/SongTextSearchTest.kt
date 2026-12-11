package io.github.zyrouge.symphony.services.groove.repositories

import io.github.zyrouge.symphony.services.groove.repositories.SongTextSearch.Track
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SongTextSearchTest {
    private val somewhere = Track(
        "linkin-park", "Somewhere I Belong",
        filename = "03 Somewhere I Belong.flac", artists = listOf("Linkin Park"), album = "Meteora",
    )

    @Test fun `the exact title outranks more than seven partial matches`() {
        val longer = (1..25).map { Track("partial-$it", "Time Is Running Out $it") }
        val library = (longer + Track("exact", "Time")).asSequence()

        assertEquals("exact", SongTextSearch.search("time", library, limit = 7).first().entity)
        assertEquals(26, SongTextSearch.search("time", library).size)
    }

    @Test fun `missing letters and adjacent swaps still find the song`() {
        val library = sequenceOf(
            Track("similar", "Somewhere I Belong To"),
            Track("other", "Where I Belong"),
            somewhere,
        )
        for (misspelling in listOf("somwhere i belong", "somehwere i belong", "somwhere i belong linkin park")) {
            assertEquals("linkin-park", SongTextSearch.search(misspelling, library).first().entity)
        }
    }

    @Test fun `a mistyped word or prefix can match without typing the full title`() {
        val library = sequenceOf(
            Track("unrelated", "Everybody Is Here"),
            somewhere,
        )
        for (query in listOf("somwhere", "somwhe", "belnog", "somwhere belong", "somwhere linkin park")) {
            assertEquals(listOf("linkin-park"), SongTextSearch.search(query, library).map { it.entity }, query)
        }
        assertTrue(SongTextSearch.search("zom", library).isEmpty())
        assertTrue(SongTextSearch.search("somaazzz", library).isEmpty())
    }

    @Test fun `literal prefix results stay above approximate word matches`() {
        val library = sequenceOf(somewhere, Track("literal", "Somwhere Remix"))
        assertEquals(listOf("literal", "linkin-park"), SongTextSearch.search("somwhere", library).map { it.entity })
    }

    @Test fun `title and artist identify the intended recording`() {
        val cover = Track("cover", "Somewhere I Belong", artists = listOf("Tribute Band"))
        val library = sequenceOf(cover, somewhere)
        assertEquals("linkin-park", SongTextSearch.search("Linkin Park - Somewhere I Belong", library).first().entity)
        assertEquals("linkin-park", SongTextSearch.search("somewhere i belong meteora", library).first().entity)
    }

    @Test fun `punctuation and Persian spelling variants are normalized`() {
        val library = sequenceOf(Track("hyphen", "In-Pieces"), Track("persian", "يک نيم‌فاصله"))
        assertEquals("hyphen", SongTextSearch.search("In Pieces", library).first().entity)
        assertEquals("persian", SongTextSearch.search("یک نیم فاصله", library).first().entity)
        assertEquals("persian", SongTextSearch.search("یک نیمفاصله", library).first().entity)
    }

    @Test fun `filename is searchable and unrelated results are excluded`() {
        val library = sequenceOf(Track("local", "Track 03", filename = "Somewhere_I_Belong.flac"))
        assertEquals("local", SongTextSearch.search("somewhere i belong", library).first().entity)
        assertTrue(SongTextSearch.search("qqzjxv", library).isEmpty())
    }
}
