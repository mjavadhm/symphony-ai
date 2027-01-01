package io.github.zyrouge.symphony.services.audio

import io.github.zyrouge.symphony.services.database.entities.DjTrack
import kotlin.math.*

internal enum class MixStyle(val label: String, val hint: String) {
    CARRY("Vocal Carryover", "A keeps singing over B’s backing until the next vocal phrase."),
    ACAPELLA("Acapella Intro", "B’s voice enters first over A’s backing track."),
    DRUMS("Drum Transition", "A’s drums bridge the change of melody."),
    BASS("Bass Swap", "The low end changes hands on the middle beat."),
    LOOP("Loop Mixing", "A short drum pattern from A repeats under B."),
    ECHO("Echo Out", "A fades into repeating echoes as B enters."),
}

internal data class Deck(val track: DjTrack, val analysis: DjAnalysis, val stems: List<java.io.File>, val bass: FloatArray = analysis.energy)

internal data class MixPlan(
    val a: Float, val b: Float, val duration: Float, val speed: Float,
    val bpmA: Float, val bpmB: Float, val synced: Boolean, val quick: Boolean = false,
    val style: MixStyle = MixStyle.DRUMS,
) {
    val measuredBars get() = if (bpmA > 0) duration * bpmA / 240f else 0f
    val loopSeconds get() = min(duration / 2, 240f / (if (bpmA > 0) bpmA else 120f))
    val endB get() = b + duration * speed
    val lead get() = min(10f, a)
}

internal val DjTrack.exitStart get() = seconds * 0.75f
internal val DjTrack.exitLimit get() = max(exitStart, seconds - 2f)

internal object DjPlanner {
    private data class Cue(val at: Float, val bpm: Float, val strength: Float, val grid: Boolean? = null)

    // A zero radius pins an exact manual cue. A negative radius searches the whole track.
    private fun cues(deck: Deck, center: Float, radius: Int, incoming: Boolean, style: MixStyle?): List<Cue> {
        val x = deck.analysis
        val first = if (!incoming && style != null) deck.track.exitStart else 0f
        val last = max(first, deck.track.seconds - 2f)
        val pin = center.coerceIn(first, last)
        val from = if (radius < 0) first else max(first, pin - radius)
        val to = if (radius < 0) last else min(last, pin + radius)
        val times = mutableListOf<Cue>()
        val tempos = mutableMapOf<Int, Float>()
        fun at(t: Float): Cue {
            val tick = (t * TICKS).roundToInt().coerceIn(0, x.attack.lastIndex)
            val group = tick / (4 * TICKS)
            val bpm = tempos.getOrPut(group) {
                val mid = group * 4 * TICKS + 2 * TICKS
                x.tempo(max(0, mid - 5 * TICKS), min(x.attack.size, mid + 11 * TICKS), deck.track.bpm)
            }
            val before = x.level(x.voice, t - 0.8f, 0.8f)
            val after = x.level(x.voice, t, 0.55f)
            val energyChange = x.level(x.energy, t, 0.6f) - x.level(x.energy, t - 0.6f, 0.6f)
            // Prefer a vocal release on A, or the end of a breath before B's next phrase.
            val boundary = if (style == MixStyle.CARRY && !incoming) {
                after + before * 0.6f
            } else if (style == MixStyle.ECHO && !incoming) {
                before * 2f - after
            } else if (incoming) {
                (after - before) * 1.4f + energyChange - before
            } else {
                (before - after) * 1.6f - after - energyChange * 0.5f
            }
            val distance = abs(t - pin) / max(1f, to - from)
            return Cue(t, bpm, 0.55f * x.attack[tick] + boundary - distance * 0.6f)
        }
        if (radius == 0) return listOf(at(pin))
        var i = ceil(from * TICKS).toInt()
        val limit = min(x.attack.lastIndex, (to * TICKS).toInt())
        // Local peaks, including weak downbeats that precede a louder snare.
        while (i <= limit) {
            val hit = x.attack[i]
            val vocalEdge = abs(x.voice[i] - (x.voice.getOrNull(i - 1) ?: 0f)) > 0.12f
            if (vocalEdge || (hit > 0.08f && hit >= (x.attack.getOrNull(i - 1) ?: 0f) &&
                    hit > (x.attack.getOrNull(i + 1) ?: 0f)) || i % (TICKS / 2) == 0) {
                times += at(i.toFloat() / TICKS)
            }
            i++
        }
        times += at(pin)
        return times
    }

    private data class Region(
        val cue: Cue, val length: Float, val energy: Float, val score: Float,
        val reliable: Boolean, val clean: Boolean,
    )

    private fun region(deck: Deck, c: Cue, bars: Int, incoming: Boolean, style: MixStyle?): Region {
        val x = deck.analysis
        val beat = 60f / c.bpm.estimatedTempo()
        val requested = bars * 4 * beat
        val length = min(requested, deck.track.seconds - c.at)
        // The melodic handoff happens one quarter into the transition.
        val handoff = c.at + length / 4
        val energy = x.level(x.energy, if (incoming) handoff else c.at - 1f, 1f)
        val breath = if (incoming) x.level(x.voice, handoff - 0.5f, 0.5f)
            else x.level(x.voice, c.at, min(0.65f, length / 4))
        val nextLine = x.level(x.voice, handoff, min(2f, length / 2))
        fun level(row: FloatArray, start: Float, span: Float) =
            x.level(row, c.at + start * length, span * length)
        val phrase = when (style) {
            MixStyle.CARRY -> if (incoming) {
                level(x.voice, 0.68f, 0.3f) * 4 - level(x.voice, 0.45f, 0.2f) * 3 +
                    level(x.energy, 0.2f, 0.4f)
            } else level(x.voice, 0f, 0.55f) * 5 - level(x.voice, 0.6f, 0.2f) * 4
            MixStyle.ACAPELLA -> if (incoming) {
                level(x.voice, 0.15f, 0.45f) * 5 - level(x.voice, 0f, 0.12f) * 3
            } else level(x.energy, 0f, 0.55f) - level(x.voice, 0f, 0.5f) * 4
            MixStyle.BASS -> if (incoming) {
                level(deck.bass, 0.5f, 0.35f) * 3 - level(deck.bass, 0.25f, 0.25f) + nextLine
            } else level(deck.bass, 0.15f, 0.35f) * 3 - level(x.voice, 0.2f, 0.35f) * 2
            MixStyle.LOOP -> if (incoming) nextLine * 2 - breath else
                x.level(x.attack, c.at, beat * 4) * 10 - breath * 3
            MixStyle.ECHO -> if (incoming) level(x.energy, 0.25f, 0.5f) * 2 + nextLine
                else x.level(x.voice, c.at - 0.45f, 0.5f) * 3 - level(x.voice, 0.2f, 0.3f) * 3
            else -> if (incoming) nextLine * 2.8f - breath * 4f else -breath * 4f
        }
        val room = if (incoming) deck.track.seconds - c.at - length else c.at
        var hits = 0
        var accents = 0f
        var endHits = 0
        var handoffHit = false
        val beats = 4 * bars
        for (i in 0 until beats) {
            val tick = ((c.at + i * beat) * TICKS).roundToInt()
            val peak = (-2..2).maxOf { x.attack.getOrNull(tick + it) ?: 0f }
            if (peak >= 0.16f) {
                hits++
                if (i == (if (style == MixStyle.BASS) bars * 2 else bars * 3) && peak >= 0.22f) handoffHit = true
                if (i >= beats / 2) endHits++
            }
            if (i % 4 == 0) accents += peak
        }
        val reliable = handoffHit && c.bpm > 0 && length >= requested - 0.02f &&
            hits >= beats * 0.5f && endHits >= beats * 0.20f && accents >= bars * 0.20f
        val score = c.strength + phrase + accents / bars + min(1f, room / 8) -
            (if (energy < 0.12f) 2f else 0f)
        return Region(c, length, energy, score, c.grid ?: reliable, breath < 0.18f)
    }

    private fun Float.estimatedTempo() = if (this > 0) this else 120f

    fun plan(a: Deck, b: Deck, startA: Float, startB: Float, radius: Int, bars: Int, style: MixStyle? = null,
             smart: SmartDj? = null, onPick: (Suggestion) -> Unit = {}): MixPlan {
        val first = if (smart != null) emptyList() else cues(a, startA, radius, false, style)
        val second = if (smart != null) emptyList() else cues(b, startB, radius, true, style)
        var bestScore = Float.NEGATIVE_INFINITY
        var best: MixPlan? = null
        // Single-beat handoff for uncertain timing. Start B just before the
        // selected onset so the new attack is heard at full level.
        if (style == null && bars == 0) {
            val before = first.sortedByDescending { it.strength }.take(96).associateWith { a.analysis.level(a.analysis.energy, it.at - 1, 1f) }
            val after = second.sortedByDescending { it.strength }.take(96).associateWith { b.analysis.level(b.analysis.energy, it.at, 1f) }
            for (left in before.keys) for (right in after.keys) {
                val ea = before.getValue(left)
                val eb = after.getValue(right)
                val score = left.strength + right.strength - abs(ea - eb) -
                    (if (ea < 0.1f || eb < 0.1f) 3f else 0f) -
                    (if (left.at < 5f || b.track.seconds - right.at < 6f) 2f else 0f)
                if (score > bestScore) {
                    bestScore = score
                    val pre = if (radius == 0) 0f else minOf(0.20f, left.at, right.at,
                        if (radius < 0) 0.20f else min(left.at - startA + radius, right.at - startB + radius).coerceAtLeast(0f))
                    best = MixPlan(left.at - pre, right.at - pre, 0.24f, 1f, left.bpm, right.bpm, false, true)
                }
            }
        }
        // Rank every detected onset and phrase edge for this technique before
        // narrowing the pairwise comparison. No preselected song excerpts.
        fun regions(deck: Deck, cues: List<Cue>, n: Int, incoming: Boolean): List<Region> {
            val candidates = smart?.markers(incoming, if (incoming) startB else startA, radius, n)
                ?.map { Cue(it.time, it.tempo, it.strength, it.trusted) } ?: cues
            val ranked = candidates.map { region(deck, it, n, incoming, style) }
                .sortedByDescending { it.score + if (it.reliable) 1.5f else 0f }
            val result = mutableListOf<Region>()
            // Keep local alternatives even when a whole-song search finds many
            // stronger boundaries elsewhere. The pair score can reverse that order.
            if (smart != null && radius < 0) {
                val center = if (incoming) startB else startA
                for (window in listOf(8, 20, 45)) {
                    for (r in ranked.asSequence().filter { abs(it.cue.at - center) <= window }.take(4)) {
                        if (result.none { abs(it.cue.at - r.cue.at) < 0.3f }) result.add(r)
                    }
                }
            }
            for (r in ranked) {
                if (result.none { abs(it.cue.at - r.cue.at) < 0.3f }) result.add(r)
                if (result.size == (if (smart == null) 96 else 40)) break
            }
            return result
        }
        val lengths = when {
            style == MixStyle.ECHO -> listOf(1)
            bars != 0 -> listOf(bars)
            smart != null -> listOf(2, 4, 8, 16, 32)
            style == MixStyle.LOOP -> listOf(4, 8)
            else -> listOf(2, 4, 8)
        }
        for (n in lengths) {
            val exits = regions(a, first, n, false)
            val entries = regions(b, second, n, true)
            for (out in exits) for (into in entries) {
                val left = out.cue
                val right = into.cue
                val ratio = left.bpm / right.bpm
                val sync = style != MixStyle.ECHO && out.reliable && into.reliable && ratio in 0.94f..1.06f
                if (style == null && bars == 0 && (!sync || !out.clean || !into.clean)) continue
                val speed = if (sync) ratio else 1f
                val requested = n * 240f / left.bpm.estimatedTempo()
                val available = min(out.length, (b.track.seconds - right.at) / speed)
                val length = if (smart == null && !sync && bars == 0 && style != MixStyle.ECHO)
                    min(available, 4 * 240f / left.bpm.estimatedTempo()) else available
                // Don't relabel a truncated long transition as a full phrase.
                if (smart != null && bars == 0 && n > 2 && length + 0.05f < requested) continue
                val baseScore = out.score + into.score - abs(out.energy - into.energy) * 2 -
                    (if (sync) abs(speed - 1) * 12 else 3f) + (if (smart == null && n == 4) 0.4f else 0f) -
                    5f * (1f - length / requested) - (if (left.at < 5f) 2f else 0f) -
                    (if (b.track.seconds - right.at - length * speed < 5f) 2f else 0f)
                val mix = MixPlan(left.at, right.at, length, speed, left.bpm, right.bpm, sync, style = style ?: MixStyle.DRUMS)
                val aligned = out.reliable && into.reliable
                val harmony = smart?.harmony(mix)
                val vocal = style == MixStyle.CARRY || style == MixStyle.ACAPELLA
                val score = if (smart == null) baseScore else {
                    val tonal = ((harmony ?: 0.4f) - 0.5f) * when {
                        vocal -> 7f
                        style == MixStyle.ECHO -> 0.5f
                        else -> 2f
                    }
                    val rhythm = when {
                        style == MixStyle.ECHO -> 2.5f
                        sync -> 1f
                        else -> -2f - abs(left.bpm - right.bpm) / 15
                    }
                    val span = log2(n / 2f)
                    val smooth = when {
                        sync -> 0.42f * span
                        ratio !in 0.97f..1.03f -> -0.75f * span
                        else -> -0.1f * span
                    }
                    baseScore + tonal + rhythm + smooth + (if (aligned) 0.7f else 0f)
                }
                if (smart != null) onPick(Suggestion(mix, score, harmony, aligned))
                if (score > bestScore) {
                    bestScore = score
                    best = mix
                }
            }
        }
        return checkNotNull(best)
    }
}
