package io.github.zyrouge.symphony.services.audio

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal object HtdemucsSpec {
    const val RATE = 44_100
    const val CHANNELS = 2
    const val STEM_COUNT = 4
    const val SAMPLES = 343_980 // 7.8s @ 44100 Hz
    const val OVERLAP = SAMPLES / 4 // 85,995
    const val STRIDE = SAMPLES - OVERLAP // 257,985
    const val INPUT_NAME = "mix"
    const val OUTPUT_NAME = "stems"
    const val INPUT_ELEMENTS = CHANNELS * SAMPLES
    const val OUTPUT_ELEMENTS = STEM_COUNT * CHANNELS * SAMPLES
    val INPUT_SHAPE = longArrayOf(1, CHANNELS.toLong(), SAMPLES.toLong())
    val OUTPUT_SHAPE = longArrayOf(1, STEM_COUNT.toLong(), CHANNELS.toLong(), SAMPLES.toLong())

    // Strictly matches StemSplitio/htdemucs-onnx order: drums, bass, other, vocals.
    const val DRUMS = 0
    const val BASS = 1
    const val OTHER = 2
    const val VOCALS = 3
}

internal class HtdemucsFiles(cache: File) {
    val original = File.createTempFile("htd-", ".pcm", cache)
    val drums = File(cache, original.name + ".drums")
    val bass = File(cache, original.name + ".bass")
    val other = File(cache, original.name + ".other")
    val vocals = File(cache, original.name + ".vocals")

    val stemFiles: List<File> get() = listOf(drums, bass, other, vocals)

    fun delete() {
        original.delete()
        stemFiles.forEach { it.delete() }
    }
}

internal suspend fun separateHtdemucsChunks(
    files: HtdemucsFiles,
    input: FloatBuffer,
    output: FloatBuffer,
    maxFrames: Long? = null,
    status: (String) -> Unit,
    infer: () -> Unit,
): Long {
    val samples = HtdemucsSpec.SAMPLES
    val overlap = HtdemucsSpec.OVERLAP
    val stride = HtdemucsSpec.STRIDE
    val stems = HtdemucsSpec.STEM_COUNT
    val pcmIn = ByteBuffer.allocate(samples * 4).order(ByteOrder.LITTLE_ENDIAN)
    // Input is fully copied to the tensor before writing. Reuse its full window
    // capacity because the final write includes the overlap as well as the stride.
    val pcmOut = pcmIn
    // Tail stores previous chunk's overlap region per stem, channel-interleaved [L, R].
    val tail = Array(stems) { FloatArray(overlap * 2) }
    val invOverlap = if (overlap > 1) 1f / (overlap - 1) else 1f

    val outStreams = mutableListOf<java.io.BufferedOutputStream>()
    try {
        files.stemFiles.forEach { outStreams.add(it.outputStream().buffered(65536)) }
        RandomAccessFile(files.original, "r").use { source ->
            val fileFrames = source.length() / 4
            val total = if (maxFrames != null) minOf(fileFrames, maxFrames) else fileFrames
            check(total > 0) { "The selected song is empty." }

            val required = total * 4 * stems
            check(files.original.usableSpace >= required) {
                "Not enough space. The four stems need ${required / 1_000_000 + 1} MB."
            }
            var offset = 0L
            var chunkIndex = 0
            while (offset < total) {
                currentCoroutineContext().ensureActive()
                val chunkLen = minOf(samples.toLong(), total - offset).toInt()
                val last = offset + samples >= total
                status("Separating 4 stems… ${(offset * 100 / total).coerceIn(0, 99)}%")

                source.seek(offset * 4)
                source.readFully(pcmIn.array(), 0, chunkLen * 4)
                pcmIn.clear()

                // Pack channel-first [1, 2, SAMPLES] with zero-padding on final chunk.
                input.clear()
                for (i in 0 until chunkLen) {
                    val left = pcmIn.short / 32768f
                    val right = pcmIn.short / 32768f
                    input.put(i, left)
                    input.put(samples + i, right)
                }
                for (i in chunkLen until samples) {
                    input.put(i, 0f)
                    input.put(samples + i, 0f)
                }

                currentCoroutineContext().ensureActive()
                infer()
                currentCoroutineContext().ensureActive()

                val emitLen = if (last) chunkLen else stride
                val hasPrevOverlap = chunkIndex > 0
                val overlapEmit = if (hasPrevOverlap) minOf(overlap, emitLen) else 0

                for (s in 0 until stems) {
                    val leftBase = (s * 2) * samples
                    val rightBase = leftBase + samples
                    val prevTail = tail[s]
                    pcmOut.clear()

                    for (i in 0 until emitLen) {
                        var l = output.get(leftBase + i)
                        var r = output.get(rightBase + i)
                        check(l.isFinite() && r.isFinite()) { "Invalid model output." }
                        if (i < overlapEmit) {
                            val w = i * invOverlap
                            val prevL = prevTail[i * 2]
                            val prevR = prevTail[i * 2 + 1]
                            l = prevL + w * (l - prevL)
                            r = prevR + w * (r - prevR)
                        }
                        pcmOut.putShort((l * 32768f).toPcm())
                        pcmOut.putShort((r * 32768f).toPcm())
                    }
                    outStreams[s].write(pcmOut.array(), 0, pcmOut.position())

                    if (!last) {
                        for (i in 0 until overlap) {
                            prevTail[i * 2] = output.get(leftBase + stride + i)
                            prevTail[i * 2 + 1] = output.get(rightBase + stride + i)
                        }
                    }
                }

                if (last) break
                offset += stride
                chunkIndex++
            }
            outStreams.forEach { it.flush() }
            files.stemFiles.forEach { stemFile ->
                check(stemFile.length() == total * 4) { "Incomplete 4-stem separation (${stemFile.name})." }
            }
            return total
        }
    } finally {
        outStreams.forEach { runCatching { it.close() } }
    }
}
