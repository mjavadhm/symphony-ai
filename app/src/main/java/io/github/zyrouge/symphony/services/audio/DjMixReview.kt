package io.github.zyrouge.symphony.services.audio

import kotlin.math.*

// Measure the actual stereo render in 200 ms windows. Hold only envelopes,
// never another song or a collection of rendered mixes.
internal class DjMixReview(duration: Float) {
    private val exit = (duration * DJ_RATE).roundToLong()
    private val before = mutableListOf<Float>()
    private val after = mutableListOf<Float>()
    private val blend = mutableListOf<Float>()
    private val bass = mutableListOf<Float>()
    private val low = FloatArray(2)
    private var power = 0.0
    private var lowPower = 0.0
    private var count = 0
    private var clipped = 0
    private var samples = 0

    fun accept(pcm: ShortArray, frames: Int, offset: Long) {
        for (i in 0 until frames) {
            val t = offset + i
            for (channel in 0..1) {
                val raw = pcm[2*i+channel]
                val v = raw / 32768f
                low[channel] += 0.0211f * (v - low[channel]) // ~150 Hz
                power += v * v
                lowPower += low[channel] * low[channel]
                if (t in 0 until exit) {
                    samples++
                    if (raw == Short.MAX_VALUE || raw == Short.MIN_VALUE) clipped++
                }
            }
            count++
            if (count == DJ_RATE / 5 || t == -1L || t == exit - 1) {
                if (count >= DJ_RATE / 20) {
                    val db = (10 * log10(power / (2 * count) + 1e-9)).toFloat()
                    when {
                        t < 0 -> before.add(db)
                        t >= exit -> after.add(db)
                        else -> {
                            blend.add(db)
                            bass.add((10 * log10(lowPower / (2 * count) + 1e-9)).toFloat())
                        }
                    }
                }
                count = 0
                power = 0.0
                lowPower = 0.0
            }
        }
    }

    fun quality(): Float {
        if (blend.isEmpty()) return 0f
        fun median(values: List<Float>) = values.sorted()[values.size / 2]
        val center = median(blend)
        val a = if (before.isEmpty()) center else median(before)
        val b = if (after.isEmpty()) center else median(after)
        val reference = (a + b) / 2
        val jumps = (listOf(a) + blend + b).zipWithNext { x, y -> abs(y - x) }
        val peakJump = jumps.maxOrNull() ?: 0f
        val dip = (reference - blend.min() - 8f).coerceAtLeast(0f)
        val surge = (blend.max() - reference - 5f).coerceAtLeast(0f)
        val lowSurge = (bass.max() - reference - 2f).coerceAtLeast(0f)
        val clipping = min(40f, 950f * sqrt(clipped.toFloat() / max(1, samples)))
        val quiet = (-38f - center).coerceAtLeast(0f)
        return (100f - clipping - quiet * 2 - abs(a-b) * 1.4f - abs(center-reference) * 2 -
            dip * 1.3f - surge * 2 - lowSurge * 1.5f - max(0f, peakJump - 6f) * 1.4f).coerceIn(0f, 100f)
    }
}

internal suspend fun reviewMix(a: Deck, b: Deck, p: MixPlan, gains: List<Float>): Float {
    val timeline = DjTimeline(p, b.track, false)
    val review = DjMixReview(p.duration)
    renderDjMix(a, b, timeline, max(0f, timeline.lead - 1.2f),
        timeline.lead + p.duration + 1.2f, { gains }) { pcm, count, offset ->
        review.accept(pcm, count, offset)
    }
    return review.quality()
}
