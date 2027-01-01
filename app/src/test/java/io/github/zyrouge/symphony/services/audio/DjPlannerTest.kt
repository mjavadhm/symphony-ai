package io.github.zyrouge.symphony.services.audio

import io.github.zyrouge.symphony.services.database.entities.DjTrack
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DjPlannerTest {
    private fun deck(seconds: Int, beatTicks: Int = 25): Deck {
        val n = seconds * TICKS
        val levels = DjAnalysis(FloatArray(n) { 0.6f }, FloatArray(n),
            FloatArray(n) { if (it % beatTicks == 0) 1f else 0f })
        return Deck(DjTrack("id", "sample", seconds.toLong() * DJ_RATE, levels.tempo(), "C"), levels, emptyList())
    }

    @Test fun exactCuesRemainFixedAndNeverRunPastEnd() {
        val a = deck(90)
        val b = deck(40)
        val plan = DjPlanner.plan(a, b, 86.25f, 38f, 0, 32)
        assertEquals(86.25f, plan.a)
        assertEquals(38f, plan.b)
        assertTrue(plan.a + plan.duration <= a.track.seconds)
        assertTrue(plan.endB <= b.track.seconds)
        assertTrue(plan.duration > 0)
    }

    @Test fun dynamicSelectionRespectsBothSearchWindows() {
        val a = deck(165)
        val b = deck(110, 26)
        val plan = DjPlanner.plan(a, b, 90f, 23f, 8, 8)
        assertTrue(plan.a in 82f..98f)
        assertTrue(plan.b in 15f..31f)
        assertTrue(plan.synced)
        assertEquals(1.04f, plan.speed, 0.001f)
        assertEquals(16f, plan.duration, 0.01f)
        val timeline = DjTimeline(plan, b.track, true)
        assertEquals(b.track.seconds, plan.b + timeline.bOffset(timeline.duration - timeline.lead), 0.001f)
    }

    @Test fun incomingVocalArrivesOverOutgoingDrums() {
        assertEquals(0f, transitionGain(3, 0.4f))
        assertEquals(1f, transitionGain(7, 0.4f))
        assertEquals(1f, transitionGain(0, 0.4f))
        assertEquals(0f, transitionGain(4, 0.4f))
    }

    @Test fun matchingBpmAloneDoesNotJustifyLayering() {
        val a = deck(60)
        val b = deck(60)
        b.analysis.attack.fill(0f)
        val plan = DjPlanner.plan(a, b, 20f, 10f, 8, 0)
        assertTrue(plan.quick)
        assertTrue(plan.duration < 0.3f)
    }

    @Test fun autoAvoidsCuttingThroughContinuousSinging() {
        val a = deck(60)
        a.analysis.voice.fill(0.9f)
        assertTrue(DjPlanner.plan(a, deck(60), 30f, 10f, 8, 0).quick)
    }

    @Test fun noSustainedMelodyOverlapDuringDrumBridge() {
        val plan = DjPlanner.plan(deck(90), deck(90), 30f, 10f, 8, 0)
        assertTrue(plan.synced)
        for (stem in listOf(1, 2, 3)) {
            assertEquals(0f, transitionGain(stem, 0.4f, plan.duration))
            assertEquals(1f, transitionGain(stem + 4, 0.4f, plan.duration))
        }
    }

    @Test fun allStylesKeepPinnedTimesEvenWithoutBeatMatch() {
        val a = deck(60)
        val b = deck(60, 35)
        for (style in MixStyle.values()) {
            val p = DjPlanner.plan(a, b, 48.25f, 20.5f, 0, 0, style)
            assertEquals(style, p.style)
            assertEquals(48.25f, p.a)
            assertEquals(20.5f, p.b)
            assertTrue(!p.quick && !p.synced)
            for (i in 0..7) {
                assertEquals(if (i < 4) 1f else 0f, transitionGain(i, 0f, p.duration, style = style))
                assertEquals(if (i < 4) 0f else 1f, transitionGain(i, 1f, p.duration, style = style))
            }
        }
    }

    @Test fun vocalStylesChooseOppositeLeadSingers() {
        for (stem in 0..7) {
            val carry = stem == 3 || stem in 4..6
            assertEquals(if (carry) 1f else 0f, transitionGain(stem, 0.35f, style = MixStyle.CARRY))
            assertEquals(if (carry) 0f else 1f, transitionGain(stem, 0.35f, style = MixStyle.ACAPELLA))
        }
    }

    @Test fun wholeTrackSearchCanFindLateVocal() {
        val a = deck(180)
        a.analysis.voice.fill(1f, 150 * TICKS, 155 * TICKS)
        val p = DjPlanner.plan(a, deck(90), 10f, 12f, -1, 4, MixStyle.CARRY)
        assertTrue(p.a in 149f..151f)
    }

    @Test fun stereoDelayRepeatsWithoutCrossTalk() {
        val echo = StereoEcho(2)
        assertEquals(0f, echo.sample(1f))
        repeat(3) { assertEquals(0f, echo.sample(0f)) }
        assertEquals(0.47f, echo.sample(0f))
        repeat(3) { assertEquals(0f, echo.sample(0f)) }
        assertEquals(0.47f * 0.52f, echo.sample(0f))
    }
}
