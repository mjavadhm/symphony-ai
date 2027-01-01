package io.github.zyrouge.symphony.services.audio

import io.github.zyrouge.symphony.services.database.entities.DjTrack
import kotlinx.coroutines.runBlocking
import java.io.File
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class SmartDjTest {
    private val n = 50 * 60
    private val deck = Deck(DjTrack("t", "test", 60L * DJ_RATE, 120f, "C"),
        DjAnalysis(FloatArray(n) { 0.6f }, FloatArray(n), FloatArray(n)), emptyList())

    private fun grid(note: Int = 0): DjFeatures = DjFeatures(n).apply {
        for (i in beats.indices step 25) beats[i] = 4f
        for (i in downbeats.indices step 100) downbeats[i] = 2f
        for (i in chroma.indices step 24) {
            chroma[i + note] = 1f
            chroma[i + 12] = 1f
        }
    }

    @Test fun exactCuesOnlyReturnDistinctStyles() {
        val map = PhraseMap(deck, grid())
        val picks = SmartDj(map, map).shortlist(deck, deck, 48f, 20f, 0, 4)
        assertEquals(5, picks.size)
        assertTrue(picks.none { it.mix.style == MixStyle.ECHO })
        assertEquals(5, picks.map { it.mix.style }.distinct().size)
        assertTrue(picks.all { it.mix.a == 48f && it.mix.b == 20f && it.aligned })
    }

    @Test fun tenRenderedPicksCanRepeatStyles(@TempDir dir: File) = runBlocking {
        val file = File(dir, "silence.pcm")
        java.io.RandomAccessFile(file, "rw").use { it.setLength(deck.track.frames * 4) }
        val test = deck.copy(stems = List(4) { file })
        val map = PhraseMap(test, grid())
        val ranked = SmartDj(map, map).rank(test, test, 1f, 20f, -1, 2, List(8) { 1f }) { _, _ -> }
        val picks = ranked.top
        assertEquals(5, ranked.byStyle.map { it.mix.style }.distinct().size)
        assertTrue(ranked.byStyle.none { it.mix.style == MixStyle.ECHO })
        assertEquals(10, picks.size)
        assertEquals(10, picks.map { Triple(it.mix.style, it.mix.a, it.mix.b) }.distinct().size)
        assertTrue(picks.all { it.mix.a >= 45f && it.score in 0f..100f && it.audioScore == 0f })
        assertTrue(picks.zipWithNext().all { it.first.score >= it.second.score })
    }

    @Test fun autoReviewsEveryFittingLengthAtTheSameCues() {
        val ticks = 300 * TICKS
        val track = deck.copy(track = deck.track.copy(frames = 300L * DJ_RATE),
            analysis = DjAnalysis(FloatArray(ticks) { 0.6f }, FloatArray(ticks), FloatArray(ticks)),
            bass = FloatArray(ticks))
        val grid = DjFeatures(ticks)
        for (i in 0 until ticks step 25) grid.beats[i] = 4f
        for (i in 0 until ticks step 100) grid.downbeats[i] = 2f
        val map = PhraseMap(track, grid)
        val choices = SmartDj(map, map).shortlist(track, track, 226f, 20f, 0, 0)
        val groups = choices.groupBy { it.mix.style }
        assertEquals(5, groups.size)
        groups.values.forEach { options ->
            assertEquals(setOf(2, 4, 8, 16, 32), options.map { it.mix.measuredBars.toInt() }.toSet())
            assertTrue(options.all { it.mix.synced && it.mix.a == 226f && it.mix.b == 20f })
        }
    }

    @Test fun manualEchoStillAvailable() {
        val p = DjPlanner.plan(deck, deck, 48f, 20f, 0, 0, MixStyle.ECHO)
        assertEquals(MixStyle.ECHO, p.style)
        assertEquals(2f, p.duration)
    }

    @Test fun noGridStillRespectsFinalQuarter() {
        val map = PhraseMap(deck, DjFeatures(n))
        for (radius in listOf(-1, 8, 0)) {
            assertTrue(map.markers(1f, radius, 2, true).all { it.time >= 45f })
        }
    }

    @Test fun scoringPenalizesClippingAndDropouts() {
        fun score(value: Short): Float {
            val review = DjMixReview(1f)
            for (i in -5..9) {
                val block = ShortArray(2 * DJ_RATE / 5) { if (i == 2) value else 4096 }
                review.accept(block, DJ_RATE / 5, i.toLong() * DJ_RATE / 5)
            }
            return review.quality()
        }
        assertTrue(score(4096) > score(Short.MAX_VALUE))
        assertTrue(score(4096) > score(0))
    }

    @Test fun missingBeatPreventsFalseSync() {
        val grid = grid()
        grid.beats[25] = 0f
        assertFalse(PhraseMap(deck, grid).markers(0f, 0, 2).single().trusted)
    }

    @Test fun carryChecksOutgoingVoiceAgainstIncomingBacking() {
        val a = PhraseMap(deck, grid())
        val b = PhraseMap(deck, grid(1))
        val mix = MixPlan(10f, 20f, 8f, 1f, 120f, 120f, true, style = MixStyle.CARRY)
        assertTrue(SmartDj(a, a).harmony(mix)!! > SmartDj(a, b).harmony(mix)!!)
        assertEquals(1f, SmartDj(a, b).harmony(mix.copy(style = MixStyle.ACAPELLA))!!)
    }

    @Test fun silenceProducesZeroMelFeatures() {
        val bins = FloatArray(128)
        BeatMel().frame(FloatArray(22050), 0, bins, 0)
        assertTrue(bins.all { it == 0f })
    }
}
