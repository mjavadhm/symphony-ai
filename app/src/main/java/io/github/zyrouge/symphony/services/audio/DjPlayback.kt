package io.github.zyrouge.symphony.services.audio

import io.github.zyrouge.symphony.services.database.entities.DjTrack
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

private const val HOP = 1024
private const val BLEND = 512
private const val SEARCH = 240

// Piecewise time map. B follows A during the blend, then returns to native tempo
// over six seconds without jumping to another position in the recording.
internal class DjTimeline(val plan: MixPlan, b: DjTrack, full: Boolean) {
    val lead = if (full) plan.a else plan.lead
    val startA = plan.a - lead
    fun bOffset(t: Float): Float {
        if (t <= plan.duration) return t * plan.speed
        val after = t - plan.duration
        val ramp = min(after, 6f)
        return plan.duration * plan.speed + after + (plan.speed - 1) * (ramp - ramp * ramp / 12)
    }
    val duration: Float
    init {
        var lo = 0f
        var hi = b.seconds * 1.2f + 2f
        repeat(24) {
            val t = (lo + hi) / 2
            if (plan.b + bOffset(t) < b.seconds) lo = t else hi = t
        }
        duration = lead + if (full) lo else min(lo, plan.duration + 12)
    }
}

// One shared WSOLA alignment for all four stereo stems keeps the kit and vocals
// together even when their individual volume sliders move during playback.
private class StemReader(files: List<File>) : AutoCloseable {
    private val streams = mutableListOf<RandomAccessFile>()
    private val scratch = ByteBuffer.allocate((HOP + BLEND + 2 * SEARCH) * 4).order(ByteOrder.LITTLE_ENDIAN)
    private val raw = Array(4) { ShortArray(scratch.capacity() / 2) }
    private val tail = Array(4) { ShortArray(BLEND * 2) }
    val audio = Array(4) { FloatArray(HOP * 2) }
    private var primed = false
    init {
        try {
            files.forEach { streams.add(RandomAccessFile(it, "r")) }
        } catch (e: Exception) {
            close()
            throw e
        }
    }

    private fun alignment(): Int {
        var best = SEARCH
        var score = Double.NEGATIVE_INFINITY
        // Search the combined stereo mix, ignoring fader state. Coarse pass then refine.
        fun evaluate(offset: Int) {
            var xy = 0.0
            var yy = 1.0
            for (i in 0 until BLEND * 2 step 8) {
                val j = i + offset * 2
                var x = 0
                var y = 0
                for (s in 0..3) {
                    x += tail[s][i]
                    y += raw[s][j]
                }
                xy += x.toDouble() * y
                yy += y.toDouble() * y
            }
            val similarity = xy / sqrt(yy) - abs(SEARCH - offset) * 0.01
            if (similarity > score) {
                score = similarity
                best = offset
            }
        }
        for (k in 0..2 * SEARCH step 4) evaluate(k)
        for (k in max(0, best - 3)..min(2 * SEARCH, best + 3)) evaluate(k)
        return best
    }

    fun read(frame: Long, length: Int, stretch: Boolean) {
        val search = if (stretch && primed && frame >= SEARCH) SEARCH else 0
        val base = frame - search
        val count = length + (if (stretch) BLEND else 0) + search * 2
        for (s in 0..3) {
            val stream = streams[s]
            val bytes = min(count * 4L, max(0L, stream.length() - base * 4)).toInt()
            stream.seek(4 * base)
            stream.readFully(scratch.array(), 0, bytes)
            scratch.clear()
            scratch.asShortBuffer().get(raw[s], 0, bytes / 2)
            raw[s].fill(0, bytes / 2, count * 2)
        }
        val offset = if (search == 0) 0 else alignment() * 2
        for (s in 0..3) {
            val src = raw[s]
            val dst = audio[s]
            for (i in 0 until length * 2) {
                val sample = src[i + offset].toFloat()
                dst[i] = if (primed && stretch && i < BLEND * 2) {
                    val w = (i / 2).toFloat() / BLEND
                    tail[s][i] * (1 - w) + sample * w
                } else sample
            }
            if (stretch) src.copyInto(tail[s], 0, offset + length * 2, offset + (length + BLEND) * 2)
        }
        primed = true
    }

    override fun close() { streams.forEach { runCatching { it.close() } } }
}

internal fun transitionGain(index: Int, progress: Float, duration: Float = 8f, quick: Boolean = false,
    style: MixStyle = MixStyle.DRUMS,
): Float {
    val stem = index % 4
    fun ramp(start: Float, end: Float) = (progress - start) / (end - start)
    val width = min(0.06f, 0.16f / duration)
    fun swap(at: Float) = ramp(at - width, at)
    val t = if (quick) progress else when (style) {
        MixStyle.CARRY -> when (index) {
            3 -> ramp(0.53f, 0.65f)
            7 -> ramp(0.66f, 0.70f)
            0, 4 -> swap(0.25f)
            1, 5 -> swap(0.20f)
            else -> ramp(0.08f, 0.20f)
        }
        MixStyle.ACAPELLA -> when (index) {
            3 -> ramp(0f, 0.11f)
            7 -> ramp(0.12f, 0.16f)
            0, 4 -> swap(0.75f)
            1, 5 -> swap(0.625f)
            else -> ramp(0.52f, 0.64f)
        }
        MixStyle.DRUMS -> when (index) {
            3 -> progress / min(0.35f / duration, 0.25f)
            7, 1, 5 -> swap(0.25f)
            0, 4 -> swap(0.75f)
            else -> ramp(0.25f - width * 2, 0.25f)
        }
        MixStyle.BASS -> when (stem) {
            0 -> ramp(0.10f, 0.25f)
            1 -> swap(0.5f)
            2 -> ramp(0.40f, 0.50f)
            else -> if (index == 3) ramp(0f, 0.15f) else ramp(0.5f, 0.55f)
        }
        MixStyle.LOOP -> when {
            stem == 0 -> swap(0.875f)
            index < 4 -> ramp(0f, min(0.1f, 0.6f / duration))
            stem == 3 -> ramp(0.20f, 0.25f)
            else -> ramp(0.1f, 0.22f)
        }
        MixStyle.ECHO -> if (index < 4) ramp(0f, 0.20f) else ramp(0.20f, 0.25f)
    }
    val u = t.coerceIn(0f, 1f)
    val weight = u * u * (3 - 2 * u)
    return sqrt(if (index < 4) 1 - weight else weight)
}

internal class StereoEcho(val frames: Int) {
    private val delay = FloatArray(frames * 2)
    private var cursor = 0
    fun sample(input: Float): Float {
        val delayed = delay[cursor]
        delay[cursor] = input + delayed * 0.52f
        if (++cursor == delay.size) cursor = 0
        return delayed * 0.47f
    }
}

// Playback and offline scoring share the complete signal path, including
// stretching, wrap fades, delay feedback, gain smoothing and PCM saturation.
internal suspend fun renderDjMix(
    a: Deck, b: Deck, timeline: DjTimeline, from: Float, untilSeconds: Float,
    levels: () -> List<Float>, emit: suspend (ShortArray, Int, Long) -> Unit,
) {
    val plan = timeline.plan
    val end = (timeline.duration * DJ_RATE).roundToLong()
    val start = (from * DJ_RATE).roundToLong().coerceIn(0, end)
    val entry = (timeline.lead * DJ_RATE).roundToLong()
    val exit = entry + (plan.duration * DJ_RATE).roundToLong()
    val loop = if (plan.style == MixStyle.LOOP) (plan.loopSeconds * DJ_RATE).roundToLong() else 0L
    val echo = if (plan.style == MixStyle.ECHO) {
        StereoEcho((DJ_RATE * 30f / (plan.bpmA.takeIf { it > 0f } ?: 120f)).roundToInt())
    } else null
    val stop = min(end, (untilSeconds * DJ_RATE).roundToLong())
    StemReader(a.stems).use { left -> StemReader(b.stems).use { right ->
        val pcm = ShortArray(HOP * 2)
        val gains = FloatArray(8)
        val delta = FloatArray(8)
        var cursor = start
        while (cursor < stop) {
            currentCoroutineContext().ensureActive()
            val boundary = if (cursor < entry) entry else if (cursor < exit) exit else end
            val looping = loop > 0 && cursor in entry until exit
            val phase = if (looping) (cursor - entry) % loop else 0L
            val remaining = if (looping) loop - phase else Long.MAX_VALUE
            val count = minOf(HOP.toLong(), boundary - cursor, stop - cursor, remaining).toInt()
            val t = (cursor - entry).toFloat() / DJ_RATE
            val hasA = cursor < exit
            val hasB = cursor >= entry
            if (hasA) {
                val source = if (looping) (plan.a * DJ_RATE).roundToLong() + phase
                    else (timeline.startA * DJ_RATE).roundToLong() + cursor
                left.read(source, count, false)
            }
            if (hasB) right.read((plan.b * DJ_RATE).roundToLong() +
                (timeline.bOffset(t) * DJ_RATE).roundToLong(), count, plan.speed != 1f)
            val volume = levels()
            for (i in 0..7) {
                val progress = (t + count.toFloat() / DJ_RATE) / plan.duration
                val gain = transitionGain(i, progress, plan.duration, plan.quick, plan.style) * volume[i]
                delta[i] = (gain - gains[i]) / count
            }
            for (i in 0 until count) {
                for (s in 0..7) gains[s] += delta[s]
                val edge = if (looping) {
                    val head = if (cursor - entry >= loop) phase + i else loop
                    min(1f, min(head, remaining - i) / 132f)
                } else 1f
                for (c in 0..1) {
                    val j = i * 2 + c
                    var value = 0f
                    for (s in 0..3) {
                        if (hasA) value += left.audio[s][j] * gains[s] * edge
                        if (hasB) value += right.audio[s][j] * gains[s + 4]
                    }
                    if (echo != null && cursor + i >= entry - echo.frames && cursor + i < exit + 10L * echo.frames) {
                        val send = if (hasA) left.audio[3][j] * gains[3] +
                            0.4f * left.audio[2][j] * gains[2] + 0.2f * left.audio[0][j] * gains[0] else 0f
                        value += echo.sample(send)
                    }
                    val fade = min(1f, (end - cursor - i) / 2205f)
                    pcm[j] = (value * 0.82f * fade).toPcm()
                }
            }
            emit(pcm, count, cursor - entry)
            cursor += count
        }
    } }
}

internal suspend fun playDjMix(
    a: Deck, b: Deck, timeline: DjTimeline, from: Float,
    levels: () -> List<Float>, position: (Float) -> Unit,
) {
    val end = (timeline.duration * DJ_RATE).roundToLong()
    val start = (from * DJ_RATE).roundToLong().coerceIn(0, end)
    val stereo = AudioFormat.CHANNEL_OUT_STEREO
    val encoding = AudioFormat.ENCODING_PCM_16BIT
    val track = AudioTrack.Builder()
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
        .setAudioFormat(AudioFormat.Builder().setSampleRate(DJ_RATE).setEncoding(encoding)
            .setChannelMask(stereo).build())
        .setBufferSizeInBytes(max(16384, AudioTrack.getMinBufferSize(DJ_RATE, stereo, encoding)))
        .setTransferMode(AudioTrack.MODE_STREAM).build()
    try {
        var lastUpdate = -DJ_RATE.toLong()
        fun played() = start + (track.playbackHeadPosition.toLong() and 0xffffffffL)
        track.play()
        renderDjMix(a, b, timeline, from, timeline.duration, levels) { pcm, count, _ ->
            var sent = 0
            while (sent < count * 2) {
                currentCoroutineContext().ensureActive()
                val n = track.write(pcm, sent, count * 2 - sent, AudioTrack.WRITE_BLOCKING)
                check(n > 0) { "Playback error ($n)" }
                sent += n
            }
            val now = played()
            if (now - lastUpdate >= DJ_RATE / 15) {
                position(now.toFloat() / DJ_RATE)
                lastUpdate = now
            }
        }
        while (played() < end) {
            position(played().toFloat() / DJ_RATE)
            delay(25)
        }
    } finally {
        track.release()
    }
}
