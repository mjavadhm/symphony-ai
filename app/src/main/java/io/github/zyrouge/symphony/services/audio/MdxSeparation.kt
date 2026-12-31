package io.github.zyrouge.symphony.services.audio

import io.github.zyrouge.symphony.services.audio.MdxSpectrum.Companion.BINS
import io.github.zyrouge.symphony.services.audio.MdxSpectrum.Companion.LENGTH
import io.github.zyrouge.symphony.services.audio.MdxSpectrum.Companion.OVERLAP
import io.github.zyrouge.symphony.services.audio.MdxSpectrum.Companion.STEP
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal class MdxFiles(cache: File) {
    val original = File.createTempFile("hq3-", ".pcm", cache)
    val music = File(cache, original.name + ".music")
    fun delete() {
        original.delete()
        music.delete()
    }
}

internal suspend fun separateWindows(
    files: MdxFiles,
    input: FloatBuffer,
    output: FloatBuffer,
    status: (String) -> Unit,
    infer: () -> Unit,
) {
    val spectrum = MdxSpectrum()
    val pcm = ByteBuffer.allocate(LENGTH * 4).order(ByteOrder.LITTLE_ENDIAN)
    val samples = FloatArray(LENGTH * 2)
    val music = FloatArray(samples.size)
    val tail = FloatArray(OVERLAP * 2)
    RandomAccessFile(files.original, "r").use { source ->
        val total = source.length() / 4
        files.music.outputStream().use { dest ->
            var offset = -BINS.toLong()
            while (offset < total) {
                currentCoroutineContext().ensureActive()
                val start = maxOf(0L, -offset).toInt()
                val end = minOf(LENGTH.toLong(), total - offset).toInt()
                val last = offset + LENGTH >= total
                status("Separating… ${offset.coerceAtLeast(0) * 100 / total}%")
                source.seek((offset + start) * 4)
                source.readFully(pcm.array(), 0, (end - start) * 4)
                pcm.clear()
                samples.fill(0f)
                for (i in start * 2 until end * 2) samples[i] = pcm.short / 32768f
                spectrum.encode(samples, input)
                currentCoroutineContext().ensureActive()
                infer()
                currentCoroutineContext().ensureActive()
                spectrum.decode(output, music)
                // Crossfade adjacent estimates before applying HQ3's instrumental gain.
                if (offset > 0) {
                    for (i in tail.indices) {
                        val t = (i / 2).toFloat() / OVERLAP
                        val weight = t * t * (3f - 2f * t)
                        music[i] = tail[i] + weight * (music[i] - tail[i])
                    }
                }
                pcm.clear()
                val stop = if (last) end else STEP
                for (i in start * 2 until stop * 2) {
                    check(music[i].isFinite()) { "Invalid model output." }
                    pcm.putShort((music[i] * 1.022f * 32768f).toPcm())
                }
                dest.write(pcm.array(), 0, pcm.position())
                if (last) break
                music.copyInto(tail, startIndex = STEP * 2)
                offset += STEP
            }
        }
        check(files.music.length() == total * 4) { "Incomplete separation." }
    }
}
