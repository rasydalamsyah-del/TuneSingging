package com.tunesinging.app.dsp

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Spectral noise reduction (STFT, Wiener-style power subtraction).
 *
 * The noise spectrum is learned automatically from the quietest frames of the
 * recording (breaths, pauses, room tone) so the user does not need to record a
 * separate noise profile. Gains are smoothed over time and frequency to avoid
 * "musical noise" artifacts.
 */
object NoiseReducer {
    private const val N = 2048
    private const val HOP = N / 4

    /**
     * @param amount 0..1. 0 = bypass, 1 = strongest (about 24 dB reduction).
     */
    fun process(x: FloatArray, amount: Float, progress: (Float) -> Unit = {}): FloatArray {
        if (amount <= 0.001f || x.size < N) return x.copyOf()
        val fft = Fft(N)
        val bins = N / 2 + 1
        val win = DoubleArray(N) { 0.5 - 0.5 * cos(2 * PI * it / N) }
        val frames = (x.size + N) / HOP + 1
        val pad = N / 2
        fun sampleAt(i: Int): Double { val j = i - pad; return if (j in x.indices) x[j].toDouble() else 0.0 }

        // ---- Pass 1: power spectra statistics to estimate the noise floor.
        val energy = DoubleArray(frames)
        val re = DoubleArray(N)
        val im = DoubleArray(N)
        for (f in 0 until frames) {
            var e = 0.0
            val base = f * HOP
            for (i in 0 until N) { val v = sampleAt(base + i) * win[i]; e += v * v }
            energy[f] = e
        }
        val order = (0 until frames).sortedBy { energy[it] }
        val activeOrder = order.filter { energy[it] > 1e-12 }.ifEmpty { order }
        val nQuiet = max(4, (activeOrder.size * 0.12).toInt()).coerceAtMost(activeOrder.size)
        val noise = DoubleArray(bins)
        for (q in 0 until nQuiet) {
            val f = activeOrder[q]
            val base = f * HOP
            for (i in 0 until N) { re[i] = sampleAt(base + i) * win[i]; im[i] = 0.0 }
            fft.transform(re, im)
            for (k in 0 until bins) noise[k] += re[k] * re[k] + im[k] * im[k]
        }
        for (k in 0 until bins) noise[k] /= nQuiet
        // Smooth the noise profile across frequency.
        val noiseS = DoubleArray(bins)
        for (k in 0 until bins) {
            var s = 0.0; var c = 0
            for (d in -3..3) { val kk = k + d; if (kk in 0 until bins) { s += noise[kk]; c++ } }
            noiseS[k] = s / c
        }
        progress(0.3f)

        // ---- Pass 2: apply suppression gain.
        val overSub = 1.0 + 2.0 * amount
        val floor = 10.0.pow(-(6.0 + 18.0 * amount) / 20.0)
        val gPrev = DoubleArray(bins) { 1.0 }
        val gRaw = DoubleArray(bins)
        val out = DoubleArray(x.size + 2 * N)
        val wsum = DoubleArray(x.size + 2 * N)
        val attack = 0.6   // how fast gain may rise (speech onset)
        val release = 0.25 // how fast gain may fall
        for (f in 0 until frames) {
            val base = f * HOP
            for (i in 0 until N) { re[i] = sampleAt(base + i) * win[i]; im[i] = 0.0 }
            fft.transform(re, im)
            for (k in 0 until bins) {
                val p = re[k] * re[k] + im[k] * im[k]
                val g = if (p <= 1e-20) floor else sqrt(max(0.0, 1.0 - overSub * noiseS[k] / p))
                gRaw[k] = max(floor, g)
            }
            for (k in 0 until bins) {
                // frequency smoothing
                val a = gRaw[max(0, k - 1)]; val b = gRaw[k]; val c = gRaw[min(bins - 1, k + 1)]
                val gs = 0.25 * a + 0.5 * b + 0.25 * c
                val coef = if (gs > gPrev[k]) attack else release
                val g = gPrev[k] + (gs - gPrev[k]) * coef
                gPrev[k] = g
                re[k] *= g; im[k] *= g
                if (k in 1 until N / 2) { re[N - k] *= g; im[N - k] *= g }
            }
            fft.transform(re, im, inverse = true)
            for (i in 0 until N) {
                val idx = base + i
                out[idx] += re[i] * win[i]
                wsum[idx] += win[i] * win[i]
            }
            if (f % 64 == 0) progress(0.3f + 0.7f * f / frames)
        }
        val y = FloatArray(x.size)
        for (j in x.indices) {
            val idx = j + pad
            val w = wsum[idx]
            y[j] = if (w > 1e-6) (out[idx] / w).toFloat() else 0f
        }
        progress(1f)
        return y
    }
}
