package io.github.zyrouge.symphony.services.audio

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal const val DJ_RATE = 44100
internal const val TICKS = 50
internal val stemNames = listOf("Drums", "Bass", "Other", "Vocals")

// 20 ms RMS envelopes and drum attacks. The arrays live on disk alongside stems.
internal class DjAnalysis(val energy: FloatArray, val voice: FloatArray, val attack: FloatArray) {
    fun level(data: FloatArray, start: Float, length: Float): Float {
        val from = (start * TICKS).toInt().coerceIn(0, data.size)
        val stop = ((start + length) * TICKS).toInt().coerceIn(from, data.size)
        var sum = 0f
        for (i in from until stop) sum += data[i]
        return sum / max(1, stop - from)
    }

    // Score beat periods on the local drum track. Refine the winning period
    // using the adjacent samples of the autocorrelation peak.
    fun tempo(from: Int = 0, end: Int = attack.size, fallback: Float = 0f): Float {
        val score = DoubleArray(46)
        for (lag in 15..45) {
            var sum = 0.0
            for (i in from + lag until end) sum += attack[i] * attack[i - lag]
            score[lag] = sum
        }
        val peak = (16..44).maxBy { lag ->
            val doubleBeat = if (lag * 2 <= 45) score[lag * 2] else 0.0
            (score[lag] + 0.28 * doubleBeat) * (1 - 0.009 * abs(lag - 26))
        }
        if (score[peak] < 0.01) return fallback
        val curvature = 2 * score[peak] - score[peak - 1] - score[peak + 1]
        val shift = if (curvature > 0) 0.5 * (score[peak + 1] - score[peak - 1]) / curvature else 0.0
        return (60 * TICKS / (peak + shift.coerceIn(-0.5, 0.5))).toFloat()
    }

    fun save(file: File) {
        file.outputStream().buffered().use { out ->
            for (row in listOf(energy, voice, attack)) {
                out.write(ByteArray(row.size) { (row[it] * 255).roundToInt().coerceIn(0, 255).toByte() })
            }
        }
    }

    companion object {
        fun read(file: File): DjAnalysis {
            val bytes = file.readBytes()
            val n = bytes.size / 3
            fun row(i: Int) = FloatArray(n) { (bytes[i * n + it].toInt() and 255) / 255f }
            return DjAnalysis(row(0), row(1), row(2))
        }
    }
}

internal suspend fun analyzeStems(files: List<File>, frames: Long): Pair<DjAnalysis, String> {
    val hop = DJ_RATE / TICKS
    val count = ((frames + hop - 1) / hop).toInt()
    val energy = FloatArray(count)
    val vocal = FloatArray(count)
    val drums = FloatArray(count)
    val block = ByteBuffer.allocate(hop * 4).order(ByteOrder.LITTLE_ENDIAN)
    val pitches = PitchProfile()
    files.forEachIndexed { stem, file ->
        file.inputStream().buffered(65536).use { input ->
            val stream = java.io.DataInputStream(input)
            for (i in 0 until count) {
                if (i % 50 == 0) currentCoroutineContext().ensureActive()
                val n = min(hop.toLong(), frames - i.toLong() * hop).toInt()
                stream.readFully(block.array(), 0, n * 4)
                block.clear()
                var power = 0f
                for (j in 0 until n) {
                    val l = block.short / 32768f
                    val r = block.short / 32768f
                    power += l * l + r * r
                    if ((stem == 1 || stem == 2) && i % TICKS < 7) pitches.add(l + r)
                }
                val rms = sqrt(power / (2 * n))
                energy[i] += rms
                if (stem == 3) vocal[i] = rms
                if (stem == 0) drums[i] = rms
                if (i % TICKS == 6) pitches.finishWindow()
            }
        }
        pitches.reset()
    }
    for (i in drums.lastIndex downTo 1) drums[i] = max(0f, drums[i] - drums[i - 1])
    drums[0] = 0f
    for (row in listOf(energy, vocal, drums)) {
        val scale = max(0.002f, row.sortedArray()[(count * 0.98).toInt()])
        for (i in row.indices) row[i] = (row[i] / scale).coerceAtMost(1f)
    }
    return DjAnalysis(energy, vocal, drums) to pitches.key()
}

private class PitchProfile {
    private val fft = TonalFft()
    private val re = FloatArray(6144)
    private val im = FloatArray(re.size)
    private val hann = FloatArray(re.size) { (0.5 - 0.5 * cos(2 * PI * it / re.size)).toFloat() }
    private val chroma = DoubleArray(12)
    private var cursor = 0
    fun reset() { cursor = 0 }
    fun add(v: Float) {
        if (cursor < re.size) {
            re[cursor] = v * hann[cursor]
            cursor++
        }
    }
    fun finishWindow() {
        if (cursor == re.size) {
            im.fill(0f)
            fft.transform(re, im)
            for (k in 9..210) {
                val note = (69 + 12 * log2(k * DJ_RATE.toDouble() / re.size / 440)).roundToInt()
                chroma[note % 12] += hypot(re[k], im[k]).toDouble()
            }
        }
        reset()
    }
    fun key(): String {
        if (chroma.sum() < 1e-6) return "?"
        val names = "C C♯ D E♭ E F F♯ G A♭ A B♭ B".split(" ")
        val scales = listOf(
            doubleArrayOf(6.35,2.23,3.48,2.33,4.38,4.09,2.52,5.19,2.39,3.66,2.29,2.88),
            doubleArrayOf(6.33,2.68,3.52,5.38,2.60,3.53,2.54,4.75,3.98,2.69,3.34,3.17),
        )
        val best = (0 until 24).maxBy { key ->
            val profile = scales[key / 12]
            val mean = profile.average()
            profile.indices.sumOf { (profile[it] - mean) * chroma[(it + key) % 12] } /
                sqrt(profile.sumOf { (it - mean).pow(2) })
        }
        return names[best % 12] + if (best >= 12) "m" else ""
    }
}
