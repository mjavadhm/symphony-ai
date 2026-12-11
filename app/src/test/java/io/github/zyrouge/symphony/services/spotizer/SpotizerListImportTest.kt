package io.github.zyrouge.symphony.services.spotizer

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class SpotizerListImportTest {
    private val request = SpotizerListImport.Track("Paranoid Android", "Radiohead", "OK Computer")
    private val exact = SpotizerTrack(1, request.title, request.artist, album = request.album)

    @Test fun `paste and text file share line parsing and retain invalid line numbers`() {
        val lines = SpotizerListImport.parse(
            "\uFEFF Paranoid Android | Radiohead | OK Computer\r\n\r\n" +
                "Incomplete|Radiohead\nNo Surprises\tRadiohead\tOK Computer\n" +
                "Lucky - Radiohead - OK Computer",
        )
        assertEquals(listOf(1, 3, 4, 5), lines.map { it.number })
        assertEquals(request, lines[0].track)
        assertNull(lines[1].track)
        assertEquals("No Surprises", lines[2].track?.title)
        assertEquals("Lucky", lines[3].track?.title)
    }

    @Test fun `unique title artist and album match wins over the first result`() {
        val wrongAlbum = exact.copy(id = 2, album = "Live EP")
        val normalized = exact.copy(album = " ok   Computer ")
        val match = SpotizerListImport.match(request, listOf(wrongAlbum, normalized, normalized))
        assertEquals(normalized, match.exact)
    }

    @Test fun `multiple catalog versions require a choice`() {
        val alternate = exact.copy(id = 2)
        val match = SpotizerListImport.match(request, listOf(exact, alternate))
        assertNull(match.exact)
        assertEquals(setOf(1L, 2L), match.choices.mapNotNull { it.id }.toSet())
    }

    @Test fun `other editions and covers are shown for review without selecting them`() {
        val live = exact.copy(id = 2, title = "Paranoid Android (Live)", album = "Live EP")
        val cover = exact.copy(id = 3, artist = "Another artist")
        val remaster = exact.copy(id = 4, album = "OK Computer Remastered")
        val match = SpotizerListImport.match(request, listOf(live, cover, remaster))
        assertNull(match.exact)
        assertEquals(setOf(2L, 3L, 4L), match.choices.mapNotNull { it.id }.toSet())
    }

    @Test fun `invalid IDs and unrelated results are not offered`() {
        val unrelated = exact.copy(id = 2, title = "Creep")
        val match = SpotizerListImport.match(request, listOf(unrelated, exact.copy(id = null)))
        assertNull(match.exact)
        assertTrue(match.choices.isEmpty())
    }
}
