package io.github.zyrouge.symphony.services.audio

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import java.io.*
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.*
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

// Model input: 22.05 kHz mono, centered 1024-point periodic Hann, 441 hop,
// Slaney frequency scale (no area normalization), magnitude / sqrt(1024).
internal class BeatMel {
    private val fft = TonalFft(1024)
    private val re = FloatArray(1024)
    private val im = FloatArray(1024)
    private val hann = FloatArray(1024) { (0.5 - 0.5 * cos(2 * PI * it / 1024)).toFloat() }
    private val left = IntArray(513)
    private val fraction = FloatArray(513)

    init {
        val step = ln(6.4) / 27
        val edges = DoubleArray(130) {
            val mel = 0.45 + (15 + ln(11.0) / step - 0.45) * it / 129
            if (mel < 15) mel * 200 / 3 else 1000 * exp((mel - 15) * step)
        }
        for (k in left.indices) {
            val hz = k * 22050.0 / 1024
            val i = edges.indexOfLast { it <= hz }
            left[k] = i - 1
            if (i in 0..127 || i == 128) fraction[k] = ((hz - edges[i]) / (edges[i+1] - edges[i])).toFloat()
        }
    }

    fun frame(audio: FloatArray, center: Int, dest: FloatArray, offset: Int) {
        for (i in re.indices) {
            val p = center + i - 512
            val j = when {
                p < 0 -> -p
                p >= audio.size -> 2 * audio.lastIndex - p
                else -> p
            }
            re[i] = audio[j.coerceIn(0, audio.lastIndex)] * hann[i]
        }
        im.fill(0f)
        fft.transform(re, im)
        for (k in left.indices) {
            val bin = left[k]
            val mag = sqrt(re[k]*re[k] + im[k]*im[k]) / 32
            if (bin in 0..127) dest[offset + bin] += mag * (1 - fraction[k])
            if (bin in -1..126) dest[offset + bin + 1] += mag * fraction[k]
        }
        for (i in offset until offset + 128) dest[i] = ln1p(1000f * dest[i])
    }
}

// One vocal and one backing chroma vector per quarter second, independent of tempo.
internal class DjFeatures(val beats: FloatArray, val downbeats: FloatArray, val chroma: FloatArray) {
    constructor(ticks: Int) : this(FloatArray(ticks), FloatArray(ticks), FloatArray(((ticks * 4 + 49) / 50) * 24))
    fun rows() = listOf(beats, downbeats, chroma)
}

private class ChromaFrames {
    private val fft = TonalFft()
    private val re = FloatArray(6144)
    private val im = FloatArray(6144)
    private val hann = FloatArray(re.size) { (0.5 - 0.5 * cos(2 * PI * it / re.size)).toFloat() }
    private val pitch = IntArray(300) {
        if (it < 9) 0 else (69 + 12 * log2(it * DJ_RATE.toDouble() / re.size / 440)).roundToInt() % 12
    }

    fun add(audio: FloatArray, center: Int, target: FloatArray, offset: Int) {
        for (i in re.indices) re[i] = (audio.getOrNull(center + i - 3072) ?: 0f) * hann[i]
        im.fill(0f)
        fft.transform(re, im)
        for (i in 9 until pitch.size - 1) re[i] = re[i]*re[i] + im[i]*im[i]
        var norm = 0f
        for (i in 10 until pitch.size - 2) {
            if (re[i] > re[i-1] && re[i] >= re[i+1]) target[offset + pitch[i]] += sqrt(re[i])
        }
        for (i in offset until offset + 12) norm += target[i] * target[i]
        if (norm < 1f) target.fill(0f, offset, offset + 12)
        else for (i in offset until offset + 12) target[i] /= sqrt(norm)
    }
}

internal object BeatThis {
    private val lock = Mutex()
    private const val WINDOW = 1488 // 1500 frames including the six-frame context on either side

    suspend fun features(context: Context, deck: Deck, progress: (Int) -> Unit): DjFeatures = lock.withLock {
        val file = File(deck.stems.first().parentFile, "beat-small0-chroma-v1")
        val features = DjFeatures(deck.analysis.energy.size)
        val bytes = features.rows().sumOf { it.size * 4L }
        if (file.length() == bytes) {
            DataInputStream(file.inputStream().buffered()).use { input ->
                features.rows().forEach { row -> for (i in row.indices) row[i] = input.readFloat() }
            }
            return@withLock features
        }
        val env = OrtEnvironment.getEnvironment()
        OrtSession.SessionOptions().use { options ->
            options.setIntraOpNumThreads(3)
            val model = context.assets.open("beat-this/small0.onnx").use { it.readBytes() }
            env.createSession(model, options).use { session ->
                val mel = BeatMel()
                val chroma = ChromaFrames()
                var done = 0
                val ticks = features.beats.size
                while (done < ticks) {
                    currentCoroutineContext().ensureActive()
                    val start = min(done, max(0, ticks - WINDOW))
                    val stop = min(ticks, start + WINDOW)
                    val spect = readWindow(deck, start, stop, done, features, mel, chroma)
                    val shape = longArrayOf(1, (stop - start + 12).toLong(), 128)
                    OnnxTensor.createTensor(env, FloatBuffer.wrap(spect), shape).use { tensor ->
                        session.run(mapOf("spect" to tensor)).use { result ->
                            for ((name, row) in listOf("beat" to features.beats, "downbeat" to features.downbeats)) {
                                val buffer = (result.get(name).get() as OnnxTensor).floatBuffer
                                buffer.position(6 + done - start)
                                buffer.get(row, done, stop - done)
                            }
                        }
                    }
                    done = stop
                    progress(done * 100 / ticks)
                }
            }
        }
        currentCoroutineContext().ensureActive()
        val tmp = File(file.parentFile, file.name + ".tmp")
        try {
            DataOutputStream(tmp.outputStream().buffered()).use { out ->
                features.rows().forEach { row -> row.forEach { out.writeFloat(it) } }
            }
            tmp.renameTo(file)
        } catch (_: IOException) {
            // A full cache must not prevent auditioning the in-memory results.
        } finally { tmp.delete() }
        features
    }

    private suspend fun readWindow(deck: Deck, start: Int, stop: Int, done: Int, features: DjFeatures,
                                   mel: BeatMel, chroma: ChromaFrames): FloatArray {
        val hop = DJ_RATE / TICKS
        val base = max(0L, start.toLong() * hop - 4096)
        val n = (min(deck.track.frames, stop.toLong() * hop + 4096) - base).toInt()
        val mix = FloatArray(n)
        val bed = FloatArray(n)
        val block = ByteBuffer.allocate(65536).order(ByteOrder.LITTLE_ENDIAN)
        val job = currentCoroutineContext()
        // Sum the existing stems at unity gain, independent of preview sliders.
        deck.stems.forEachIndexed { stem, file ->
            if (stem == 3) bed.fill(0f)
            RandomAccessFile(file, "r").use { input ->
                input.seek(base * 4)
                var pos = 0
                while (pos < n) {
                    job.ensureActive()
                    val length = min(n - pos, block.capacity() / 4)
                    input.readFully(block.array(), 0, length * 4)
                    block.clear()
                    repeat(length) {
                        val sample = (block.short + block.short) / 65536f
                        mix[pos] += sample
                        if (stem != 0) bed[pos] += sample
                        pos++
                    }
                }
            }
            if (stem >= 2) {
                for (i in (done * 4 + 49) / 50 until (stop * 4 + 49) / 50) {
                    val center = (i.toLong() * DJ_RATE / 4 - base).toInt()
                    chroma.add(bed, center, features.chroma, i * 24 + (stem - 2) * 12)
                }
            }
        }
        // Symmetric half-band FIR before 2:1 decimation, with no group delay.
        val mono = FloatArray((n + 1) / 2) { i ->
            val j = i * 2
            if (j < 7 || j + 7 >= n) mix[j] else
                0.5f * mix[j] + 0.306f * (mix[j-1] + mix[j+1]) -
                0.076f * (mix[j-3] + mix[j+3]) + 0.022f * (mix[j-5] + mix[j+5]) -
                0.002f * (mix[j-7] + mix[j+7])
        }
        val spect = FloatArray((stop - start + 12) * 128)
        for (i in start - 6 until stop + 6) {
            if (i !in features.beats.indices) continue
            if (i % 50 == 0) job.ensureActive()
            mel.frame(mono, (i.toLong() * hop - base).toInt() / 2, spect, (i - start + 6) * 128)
        }
        return spect
    }
}
