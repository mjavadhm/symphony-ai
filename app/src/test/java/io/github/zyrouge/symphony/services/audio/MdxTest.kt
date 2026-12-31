package io.github.zyrouge.symphony.services.audio

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class MdxTest {
    @Test fun independentSwitches() {
        assertEquals(1200, StemMix().sample(1200, 900).toInt())
        assertEquals(300, StemMix(music = false).sample(1200, 900).toInt())
        assertEquals(900, StemMix(vocals = false).sample(1200, 900).toInt())
        assertEquals(0, StemMix(false, false).sample(1200, 900).toInt())
        assertEquals(32767, StemMix(music = false).sample(32000, -5000).toInt())
    }

    @Test fun shiftedImpulseHasExpectedPhase() {
        val size = MdxSpectrum.BINS * 2
        val real = FloatArray(size)
        val imaginary = FloatArray(size)
        real[17] = 1f
        MdxFft().transform(real, imaginary)
        for (k in real.indices) {
            val phase = -2 * PI * 17 * k / size
            assertEquals(cos(phase), real[k].toDouble(), 0.00001)
            assertEquals(sin(phase), imaginary[k].toDouble(), 0.00001)
        }
    }

    @Test fun identityModelPreservesStereoAcrossOverlap(@TempDir cache: File) = runBlocking {
        val files = MdxFiles(cache)
        val frames = MdxSpectrum.LENGTH + 1234
        val original = ByteBuffer.allocate(frames * 4).order(ByteOrder.LITTLE_ENDIAN)
        repeat(frames) {
            original.putShort((8000 * sin(2 * PI * it / 64)).toInt().toShort())
            original.putShort((4000 * cos(2 * PI * it / 32)).toInt().toShort())
        }
        files.original.writeBytes(original.array())
        val data = FloatBuffer.allocate(MdxSpectrum.ELEMENTS)
        var windows = 0
        separateWindows(files, data, data, {}) { windows++ }
        assertEquals(2, windows)
        assertEquals(files.original.length(), files.music.length())
        val result = ByteBuffer.wrap(files.music.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        // Ignore filter transients at the beginning and end of the input.
        for (frame in 8192 until frames - 8192 step 13) {
            for (channel in 0..1) {
                val offset = frame * 4 + channel * 2
                val expected = original.getShort(offset) * 1.022f
                assertTrue(abs(result.getShort(offset) - expected) < 4f, "Frame $frame, channel $channel")
            }
        }
    }
}
