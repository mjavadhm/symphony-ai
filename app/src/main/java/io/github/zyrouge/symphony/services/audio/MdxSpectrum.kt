package io.github.zyrouge.symphony.services.audio

import java.nio.FloatBuffer
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** HQ3 expects [left real, left imaginary, right real, right imaginary][bin][time]. */
internal class MdxSpectrum {
    companion object {
        const val RATE = 44_100
        const val BINS = 3072
        const val FRAMES = 256
        const val ELEMENTS = 4 * BINS * FRAMES
        private const val FFT = 2 * BINS
        private const val HOP = 1024
        const val LENGTH = HOP * (FRAMES - 1)
        const val STEP = LENGTH * 3 / 4
        const val OVERLAP = LENGTH - STEP
    }

    private val fft = MdxFft()
    private val re = FloatArray(FFT)
    private val im = FloatArray(FFT)
    private val window = FloatArray(FFT) { (0.5 - 0.5 * cos(2 * PI * it / FFT)).toFloat() }
    private val norm = FloatArray(LENGTH).apply {
        for (t in 0 until FRAMES) {
            val start = t * HOP - BINS
            for (j in maxOf(0, -start) until minOf(FFT, LENGTH - start)) {
                this[start + j] += window[j] * window[j]
            }
        }
    }

    fun encode(stereo: FloatArray, input: FloatBuffer) {
        for (channel in 0..1) for (t in 0 until FRAMES) {
            val start = t * HOP - BINS
            for (j in 0 until FFT) {
                val i = start + j
                // Centered STFT with reflection padding, like torch.stft.
                val index = when {
                    i < 0 -> -i
                    i >= LENGTH -> 2 * LENGTH - i - 2
                    else -> i
                }
                re[j] = stereo[2 * index + channel] * window[j]
            }
            im.fill(0f)
            fft.transform(re, im)
            val base = channel * 2 * BINS * FRAMES + t
            for (k in 0 until BINS) {
                val offset = base + k * FRAMES
                input.put(offset, if (k < 3) 0f else re[k])
                input.put(offset + BINS * FRAMES, if (k < 3) 0f else im[k])
            }
        }
    }

    fun decode(output: FloatBuffer, music: FloatArray) {
        music.fill(0f)
        for (channel in 0..1) for (t in 0 until FRAMES) {
            val base = channel * 2 * BINS * FRAMES + t
            // Restore conjugate symmetry. Conjugating before the forward FFT gives
            // the real part of the inverse after dividing by the transform length.
            for (k in 0 until BINS) {
                val offset = base + k * FRAMES
                re[k] = output.get(offset)
                im[k] = -output.get(offset + BINS * FRAMES)
                if (k > 0) {
                    re[FFT - k] = re[k]
                    im[FFT - k] = -im[k]
                }
            }
            re[BINS] = 0f
            im[BINS] = 0f
            fft.transform(re, im)
            val start = t * HOP - BINS
            for (j in maxOf(0, -start) until minOf(FFT, LENGTH - start)) {
                music[(start + j) * 2 + channel] += re[j] * window[j]
            }
        }
        for (i in music.indices) music[i] = music[i] / (FFT * norm[i / 2])
    }
}

/** Fixed 6144-point DFT: three interleaved radix-2 transforms, then one radix-3 stage. */
internal class MdxFft {
    private val n = MdxSpectrum.BINS * 2
    private val m = n / 3
    private val real = FloatArray(n)
    private val imag = FloatArray(n)
    private val wr = FloatArray(n) { cos(-2 * PI * it / n).toFloat() }
    private val wi = FloatArray(n) { sin(-2 * PI * it / n).toFloat() }
    private val reverse = IntArray(m) { Integer.reverse(it) ushr (32 - Integer.numberOfTrailingZeros(m)) }

    fun transform(re: FloatArray, im: FloatArray) {
        for (part in 0..2) {
            val base = part * m
            for (i in 0 until m) {
                val src = reverse[i] * 3 + part
                real[base + i] = re[src]
                imag[base + i] = im[src]
            }
            var size = 2
            while (size <= m) {
                val half = size / 2
                val stride = n / size
                for (block in base until base + m step size) {
                    for (j in 0 until half) {
                        val a = block + j
                        val b = a + half
                        val w = j * stride
                        val r = wr[w] * real[b] - wi[w] * imag[b]
                        val v = wr[w] * imag[b] + wi[w] * real[b]
                        real[b] = real[a] - r
                        imag[b] = imag[a] - v
                        real[a] += r
                        imag[a] += v
                    }
                }
                size *= 2
            }
        }
        for (k in 0 until n) {
            val a = k % m
            val b = a + m
            val c = b + m
            val w = (2 * k) % n
            re[k] = real[a] + wr[k] * real[b] - wi[k] * imag[b] + wr[w] * real[c] - wi[w] * imag[c]
            im[k] = imag[a] + wr[k] * imag[b] + wi[k] * real[b] + wr[w] * imag[c] + wi[w] * real[c]
        }
    }
}
