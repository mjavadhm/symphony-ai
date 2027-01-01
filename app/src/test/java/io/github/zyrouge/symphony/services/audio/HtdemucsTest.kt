package io.github.zyrouge.symphony.services.audio

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class HtdemucsTest {
    @Test fun finalWindowCanExceedStrideWithoutDroppingSamples(@TempDir cache: File) = runBlocking {
        val input = FloatBuffer.allocate(HtdemucsSpec.INPUT_ELEMENTS)
        val output = FloatBuffer.allocate(HtdemucsSpec.OUTPUT_ELEMENTS)
        val stride = HtdemucsSpec.STRIDE
        val window = HtdemucsSpec.SAMPLES
        for (frames in listOf(stride + 1, window, stride + window, 12 * stride + window)) {
            val files = HtdemucsFiles(cache)
            java.io.RandomAccessFile(files.original, "rw").use { it.setLength(frames * 4L) }
            val written = separateHtdemucsChunks(files, input, output, status = {}) {
                for (stem in 0 until 4) output.put((stem * 2 + 2) * window - 1, 0.25f)
            }
            assertEquals(frames.toLong(), written)
            files.stemFiles.forEach { file ->
                assertEquals(frames * 4L, file.length())
                if (frames >= window) java.io.RandomAccessFile(file, "r").use {
                    it.seek(file.length() - 2)
                    assertEquals(8192, it.read() or (it.read() shl 8))
                }
            }
            files.delete()
        }
    }

    @Test fun chunkOverlapCrossfadesSmoothlyAcrossTwoChunks(@TempDir cache: File) = runBlocking {
        val files = HtdemucsFiles(cache)
        val totalFrames = HtdemucsSpec.SAMPLES + 5000
        val original = ByteBuffer.allocate(totalFrames * 4).order(ByteOrder.LITTLE_ENDIAN)
        repeat(totalFrames) {
            original.putShort(4000)
            original.putShort(-2000)
        }
        files.original.writeBytes(original.array())

        val input = FloatBuffer.allocate(HtdemucsSpec.INPUT_ELEMENTS)
        val output = FloatBuffer.allocate(HtdemucsSpec.OUTPUT_ELEMENTS)
        var runs = 0
        val written = separateHtdemucsChunks(files, input, output, status = {}) {
            runs++
            val samples = HtdemucsSpec.SAMPLES
            // Distribute input evenly across all 4 stems so sum equals original.
            for (s in 0 until HtdemucsSpec.STEM_COUNT) {
                val base = s * 2 * samples
                for (i in 0 until samples) {
                    output.put(base + i, input.get(i) * 0.25f)
                    output.put(base + samples + i, input.get(samples + i) * 0.25f)
                }
            }
        }
        assertEquals(2, runs)
        assertEquals(totalFrames.toLong(), written)
        files.stemFiles.forEach { assertEquals(totalFrames * 4L, it.length()) }

        val drums = ByteBuffer.wrap(files.drums.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        // Mid-song inside overlap boundary should stay steady at ~1000 / -500.
        for (frame in listOf(1000, HtdemucsSpec.STRIDE, HtdemucsSpec.STRIDE + 40000, totalFrames - 100)) {
            assertTrue(abs(drums.getShort(frame * 4) - 1000) <= 2, "left frame=$frame")
            assertTrue(abs(drums.getShort(frame * 4 + 2) + 500) <= 2, "right frame=$frame")
        }
    }
}
