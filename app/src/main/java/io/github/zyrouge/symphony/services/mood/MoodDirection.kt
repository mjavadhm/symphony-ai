package io.github.zyrouge.symphony.services.mood

/** Replaying evidence lets a direct reaction from history correct an outstanding request. */
internal data class MoodDirection(val anchor: MoodTrackRef?, val request: String?) {
    companion object {
        fun heard(track: MoodTrackRef, listenedMs: Long) =
            track.durationMs > 0 && listenedMs >= minOf(30_000L, (track.durationMs + 1) / 2)

        fun evaluate(run: MoodRun, profile: MoodProfile, visits: List<MoodVisit>): MoodDirection {
            var anchor: MoodTrackRef? = null
            var request: String? = null
            var skips = 0
            fun trial(track: MoodTrackRef, listened: Boolean, skipped: Boolean, token: String) {
                val reaction = profile.reactions[track.key]?.value
                skips = 0
                request = when {
                    reaction == -1 -> track.key
                    reaction == 1 || listened || track.key in run.heardTrials -> {
                        anchor = track
                        null
                    }
                    skipped -> token
                    else -> null
                }
            }
            for (visit in visits) {
                if (visit.runId != run.id) continue
                val early = visit.reason == "next" && visit.signal < 0
                if (visit.trial) {
                    trial(visit.track, heard(visit.track, visit.listenedMs), early, visit.id)
                } else if (visit.generated) {
                    if (early && profile.reactions[visit.track.key]?.value != 1) {
                        if (++skips == 3) request = visit.id
                    } else if (visit.reason in setOf("next", "end", "jump") ||
                        heard(visit.track, visit.listenedMs) || profile.reactions[visit.track.key]?.value == 1) {
                        skips = 0
                        request = null
                    }
                }
            }
            val current = run.queue.getOrNull(run.index)
            if (current?.trial == true && visits.lastOrNull { it.runId == run.id }?.track?.key != current.track.key) {
                trial(current.track, false, false, current.id)
            } else if (current?.trial != true && current != null && profile.reactions[current.track.key]?.value == 1) {
                request = null
            }
            return MoodDirection(anchor, request?.takeUnless { it == run.unavailableTrialRequest })
        }
    }
}
