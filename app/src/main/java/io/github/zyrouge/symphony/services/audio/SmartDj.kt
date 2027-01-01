package io.github.zyrouge.symphony.services.audio

import kotlin.math.*
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal data class Suggestion(val mix: MixPlan, val score: Float, val harmony: Float?, val aligned: Boolean, val audioScore: Float = 0f)

internal class PhraseMap(private val deck: Deck, val data: DjFeatures) {
    data class Marker(val time: Float, val tempo: Float, val strength: Float, val trusted: Boolean)

    // The exported model returns logits. Snap a downbeat to its associated beat peak.
    private fun peaks(row: FloatArray, gap: Int): List<Int> {
        val result = mutableListOf<Int>()
        for (i in row.indices) {
            if (row[i] <= 0f || row[i] < (row.getOrNull(i - 1) ?: -1f) ||
                row[i] <= (row.getOrNull(i + 1) ?: -1f)) continue
            if (result.isEmpty() || i - result.last() >= gap) result.add(i)
            else if (row[i] > row[result.last()]) result[result.lastIndex] = i
        }
        return result
    }

    private val beats = peaks(data.beats, 12)
    private val bars = peaks(data.downbeats, 35).map {
        val p = beats.binarySearch(it)
        if (p >= 0) it else {
            val near = listOfNotNull(beats.getOrNull(-p-1), beats.getOrNull(-p-2)).minByOrNull { b -> abs(b - it) }
            near?.takeIf { b -> abs(b - it) <= 4 } ?: it
        }
    }

    // Structural novelty at each bar, reinforced by recurring four/eight-bar changes.
    private fun change(at: Float, span: Float): Float {
        val x = deck.analysis
        fun delta(row: FloatArray) = abs(x.level(row, at - span, span) - x.level(row, at, span))
        return (delta(x.energy) + delta(x.voice) + delta(deck.bass) * 0.6f + delta(x.attack) * 2f).coerceAtMost(1f)
    }

    private val changes = bars.mapIndexed { i, t ->
        val span = ((bars.getOrNull(i+1) ?: (t + 100)) - t) / 50f
        change(t / 50f, span) * 0.65f + change(t / 50f, span * 2) * 0.35f
    }

    fun markers(center: Float, radius: Int, count: Int, outgoing: Boolean = false): List<Marker> {
        val first = if (outgoing) deck.track.exitStart else 0f
        val last = max(first, deck.track.seconds - 2f)
        val pin = center.coerceIn(first, last)
        fun allowed(t: Float) = t in first..last && (radius < 0 || abs(t - pin) <= radius)
        val points = mutableListOf<Marker>()
        for ((i, tick) in bars.withIndex()) {
            val at = tick / 50f
            if (!allowed(at)) continue
            val end = bars.getOrNull(i + count)
            val bar = if (end != null) (end - tick).toFloat() / count else
                ((bars.getOrNull(i+1) ?: (tick + 100)) - tick).toFloat()
            val bpm = 12000f / bar
            var trusted = end != null && bpm in 60f..210f
            // The player uses a constant ratio in the blend. Reject drift, missed
            // measures and non-4/4 grids instead of claiming a reliable sync.
            if (trusted) {
                val pos = beats.binarySearch(tick)
                trusted = pos >= 0 && (1..count * 4).all { k ->
                    val hit = beats.getOrNull(pos + k)
                    hit != null && abs(hit - tick - k * bar / 4) <= 4 &&
                        (k % 4 != 0 || abs(hit - bars[i + k / 4]) <= 3)
                }
            }
            val pattern = listOf(-8,-4,4,8).mapNotNull { changes.getOrNull(i + it) }
            val strength = changes[i] * 1.6f + (pattern.average().takeIf { it.isFinite() } ?: 0.0).toFloat() +
                (changes.getOrNull(i + count) ?: 0f) * 0.5f
            points += Marker(at, bpm.coerceIn(60f, 210f), strength, trusted)
        }
        if (points.size >= 2 || (radius == 0 && points.isNotEmpty())) return points
        fun addFree(t: Float) {
            if (allowed(t) && points.none { abs(it.time - t) < 0.3f }) {
                points.add(Marker(t, deck.track.bpm, change(t, 1f), false))
            }
        }
        if (radius != 0) {
            // Unmetered passages can still have useful vocal and energy boundaries.
            // Do not report these as beat-matched.
            for (beat in beats) addFree(beat / 50f)
            if (points.size < 2) {
                val from = if (radius < 0) first else max(first, pin - radius)
                val to = if (radius < 0) last else min(last, pin + radius)
                var t = from
                while (t <= to) {
                    addFree(t)
                    t += 0.5f
                }
            }
        }
        if (points.isEmpty()) addFree(pin)
        return points
    }
}

internal data class RankedMixes(val top: List<Suggestion>, val byStyle: List<Suggestion>)

internal class SmartDj(private val a: PhraseMap, private val b: PhraseMap) {
    fun markers(incoming: Boolean, center: Float, radius: Int, count: Int) =
        (if (incoming) b else a).markers(center, radius, count, outgoing = !incoming)

    // Compare the parts actually heard together. For a drum bridge or bass
    // change, compare the harmonic beds on either side of the handoff.
    fun harmony(p: MixPlan): Float? {
        val carry = p.style == MixStyle.CARRY
        val intro = p.style == MixStyle.ACAPELLA
        val mid = if (p.style == MixStyle.BASS) 0.5f else 0.25f
        val x = a.data.chroma
        val y = b.data.chroma
        var total = 0f
        var valid = 0
        for (step in 0..7) {
            val u = (step + 0.5f) / 8
            val t = when {
                carry -> 0.21f + 0.36f * u
                intro -> 0.16f + 0.38f * u
                else -> mid - 0.18f * (1 - u)
            }
            val v = if (carry || intro) t else mid + 0.18f * u
            val i = ((p.a + p.duration * t) * 4).roundToInt() * 24 + if (carry) 12 else 0
            val j = ((p.b + p.duration * p.speed * v) * 4).roundToInt() * 24 + if (intro) 12 else 0
            if (i + 11 >= x.size || j + 11 >= y.size) continue
            var dot = 0f
            var clash = 0f
            var ex = 0f
            var ey = 0f
            for (k in 0..11) {
                dot += x[i+k] * y[j+k]
                clash += x[i+k] * (y[j+(k+1)%12] + y[j+(k+11)%12])
                ex += x[i+k]
                ey += y[j+k]
            }
            if (ex > 0f && ey > 0f) {
                total += (0.25f + dot - 0.32f * clash).coerceIn(0f, 1f)
                valid++
            }
        }
        return if (valid < 2) null else total / valid
    }

    internal fun shortlist(first: Deck, second: Deck, startA: Float, startB: Float,
                           radius: Int, bars: Int): List<Suggestion> {
        val pool = mutableListOf<Suggestion>()
        val coverage = mutableListOf<Suggestion>()
        for (style in MixStyle.values().filterNot { it == MixStyle.ECHO }) {
            val candidates = mutableListOf<Suggestion>()
            DjPlanner.plan(first, second, startA, startB, radius, bars, style, this) { candidates.add(it) }
            val ranked = candidates.sortedByDescending { it.score }
            // Let the audio review compare different durations at the same cues.
            // Avoid spending every render on a single high-scoring technique.
            coverage.addAll(ranked.distinctBy { pick ->
                val mix = pick.mix
                (mix.duration * (mix.bpmA.takeIf { it > 0 } ?: 120f) / 240f).roundToInt()
            }.take(if (bars == 0) 5 else 1))
            if (radius < 0) {
                for (window in listOf(8, 20, 45)) {
                    ranked.firstOrNull {
                        abs(it.mix.a - startA) <= window && abs(it.mix.b - startB) <= window
                    }?.let { pool.add(it) }
                }
            }
            val distinct = mutableListOf<Suggestion>()
            for (pick in ranked) {
                if (distinct.none { sameCues(it.mix, pick.mix) }) distinct.add(pick)
                if (distinct.size == 16) break
            }
            pool.addAll(distinct)
        }
        val ordered = pool.sortedByDescending { it.score }
        val selected = coverage.distinct().toMutableList()
        val unique = mutableListOf<Suggestion>()
        for (pick in selected + ordered) {
            if (unique.none { sameCues(it.mix, pick.mix) }) {
                unique.add(pick)
                if (pick !in selected) selected.add(pick)
            }
            if (unique.size == 10) break
        }
        for (pick in ordered) {
            if (selected.size >= 32) break
            if (pick !in selected) selected.add(pick)
        }
        return selected
    }

    private fun sameCues(x: MixPlan, y: MixPlan) = x.style == y.style &&
        abs(x.a - y.a) < 1.5f && abs(x.b - y.b) < 1.5f

    suspend fun rank(first: Deck, second: Deck, startA: Float, startB: Float, radius: Int,
                     bars: Int, gains: List<Float>, progress: (Int, Int) -> Unit): RankedMixes {
        val candidates = shortlist(first, second, startA, startB, radius, bars)
        val results = candidates.mapIndexed { index, pick ->
            currentCoroutineContext().ensureActive()
            progress(index + 1, candidates.size)
            val audio = reviewMix(first, second, pick.mix, gains)
            // Smoothly bound the heuristic phrase/tempo score. This is a ranking,
            // not a calibrated probability of listener preference.
            val musical = 50f + 50f * tanh((pick.score - 6f) / 8f)
            pick.copy(score = 0.55f * musical + 0.45f * audio, audioScore = audio)
        }
        val sorted = results.sortedByDescending { it.score }
        val top = mutableListOf<Suggestion>()
        for (pick in sorted) {
            if (top.none { sameCues(it.mix, pick.mix) }) top.add(pick)
            if (top.size == 10) break
        }
        return RankedMixes(top, sorted.distinctBy { it.mix.style })
    }
}
