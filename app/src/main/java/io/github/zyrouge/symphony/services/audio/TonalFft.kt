package io.github.zyrouge.symphony.services.audio

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Radix-2 FFT, with an optional final radix-3 stage for 6144-point windows. */
internal class TonalFft(private val n: Int = 6144) {
    init { require(n == 6144 || n == 1024) }
    private val parts = if (n == 6144) 3 else 1
    private val m = n / parts
    private val real = FloatArray(n)
    private val imag = FloatArray(n)
    private val wr = FloatArray(n) { cos(-2 * PI * it / n).toFloat() }
    private val wi = FloatArray(n) { sin(-2 * PI * it / n).toFloat() }
    private val reverse = IntArray(m) { Integer.reverse(it) ushr (32 - Integer.numberOfTrailingZeros(m)) }

    fun transform(re: FloatArray, im: FloatArray) {
        for (part in 0 until parts) {
            val base = part * m
            for (i in 0 until m) {
                val src = reverse[i] * parts + part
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
        if (parts == 1) {
            real.copyInto(re)
            imag.copyInto(im)
            return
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
