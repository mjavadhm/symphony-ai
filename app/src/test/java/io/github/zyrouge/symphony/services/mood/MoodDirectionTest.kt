package io.github.zyrouge.symphony.services.mood

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class MoodDirectionTest {
    private val run = MoodRun(profileId = "profile")
    private val profile = MoodProfile(id = "profile", seeds = emptyList())
    private fun skip(id: String): MoodVisit {
        val track = MoodTrackRef(id, "uri:$id", id, id, emptyList(), durationMs = 180_000)
        return MoodVisit(id, profile.id, run.id, track, 800, 800, "next", -0.09f, generated = true)
    }
    private val skips = (1..3).map { skip(it.toString()) }
    private fun result(visits: List<MoodVisit>, reaction: Pair<MoodTrackRef, Int>? = null, session: MoodRun = run): MoodDirection {
        val reactions = reaction?.let { mapOf(it.first.key to MoodReaction(it.first, it.second)) }.orEmpty()
        return MoodDirection.evaluate(session, profile.copy(reactions = reactions), visits)
    }

    @Test fun `third early next requests exactly one experiment and late like cancels it`() {
        assertNull(result(skips.take(2)).request)
        assertEquals("3", result(skips).request)
        assertNull(result(skips, skips[0].track to 1).request)
        assertNull(result(skips, session = run.copy(unavailableTrialRequest = "3")).request)
    }

    @Test fun `other runs seeds jumps errors and completed tracks cannot trigger a trial`() {
        for (middle in listOf(skips[1].copy(generated = false), skips[1].copy(reason = "jump"),
            skips[1].copy(reason = "error"), skips[1].copy(reason = "end"), skips[1].copy(runId = "old"))) {
            assertNull(result(listOf(skips.first(), middle, skips.last())).request)
        }
    }

    @Test fun `a played trial consumes its request and response determines the new direction`() {
        val trial = skip("trial").copy(trial = true)
        val visits = skips + trial
        assertEquals(trial.id, result(visits).request)
        assertEquals(trial.track, result(visits, trial.track to 1).anchor)
        val heard = skips + trial.copy(listenedMs = 30_000, signal = 0.1f)
        assertEquals(trial.track, result(heard).anchor)
        assertNull(result(heard, trial.track to -1).anchor)
        assertNotNull(result(heard, trial.track to -1).request)
    }

    @Test fun `current experiment survives serialization and does not request another track while listening`() {
        val track = skip("trial").track.copy(durationMs = 20_000)
        assertFalse(MoodDirection.heard(track, 9_999))
        assertTrue(MoodDirection.heard(track, 10_000))
        val current = run.copy(queue = listOf(MoodQueueEntry(track = track, trial = true)), heardTrials = setOf(track.key))
        val restored = MoodJson.run(MoodJson.row(current))
        assertEquals(MoodDirection(track, null), result(skips, session = restored))
    }

    @Test fun `retrieval covers different seed neighborhoods even after first five seeds`() {
        val seeds = (0 until 30).map { n ->
            MoodPoint(n.toString(), FloatArray(512) { if (it == n / 6) 1f else 0f }, 0.6f)
        }
        val vectors = MoodRecommender.diverse(seeds)
        assertEquals(5, vectors.size)
        assertEquals((0..4).toSet(), vectors.map { vector -> vector.indexOfFirst { it == 1f } }.toSet())
    }
}
