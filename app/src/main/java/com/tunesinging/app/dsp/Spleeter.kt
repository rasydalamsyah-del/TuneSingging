package com.tunesinging.app.dsp

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sqrt

/** One inference call of the Spleeter 2-stems network: magnitude spectrogram in, stem magnitudes out. */
interface StemModel {
    /**
     * @param mag stereo magnitudes laid out as [channel][frame 0..511][bin 0..1023]
     * @return (vocals, accompaniment) in the same layout
     */
    fun run(mag: FloatArray): Pair<FloatArray, FloatArray>
}

/**
 * Streaming signal processing around the Spleeter 2-stems model (Deezer, MIT):
 * 44.1 kHz stereo, STFT 4096 / hop 1024 / Hann, 512-frame blocks of the lowest
 * 1024 bins. The network's estimates become soft (Wiener-style) masks that are
 * applied to the full complex spectrum, so the accompaniment keeps the original
 * phase and the bins above 11 kHz (cymbals) follow the mask of the top band.
 */
class SpleeterSeparator(private val model: StemModel) {
    companion object {
        const val SAMPLE_RATE = 44100
        const val N = 4096
        const val HOP = 1024
        const val BINS = 1024
        const val T = 512
    }

    private val fft = Fft(N)
    private val win = FloatArray(N) { (0.5 - 0.5 * cos(2 * PI * it / N)).toFloat() } // periodic Hann

    /**
     * @param read reads [count] stereo frames starting at sample [start] (zero outside the song) into dst
     * @param totalFrames song length in frames at 44.1 kHz
     * @param write receives the separated accompaniment, interleaved stereo, in order
     */
    fun separate(
        totalFrames: Long,
        read: (start: Long, dst: FloatArray, count: Int) -> Unit,
        write: (FloatArray, Int) -> Unit,
        vocalsOut: ((FloatArray, Int) -> Unit)? = null,
        progress: (Float) -> Unit = {}
    ) {
        val pad = N / 2
        val frames = ((totalFrames + pad + N) / HOP + 1).toInt()
        val splits = (frames + T - 1) / T
        val span = T * HOP + N
        // overlap-add accumulators for the current block, in samples relative to blockStart
        var accA = FloatArray(span * 2); var accV = FloatArray(span * 2); var wsum = FloatArray(span)
        val input = FloatArray(span * 2)
        val mag = FloatArray(2 * T * BINS)
        val specRe = Array(2) { FloatArray(T * (N / 2 + 1)) }
        val specIm = Array(2) { FloatArray(T * (N / 2 + 1)) }
        val re = DoubleArray(N); val im = DoubleArray(N)
        var written = 0L // samples (frames) of output already emitted, relative to the song start
        for (s in 0 until splits) {
            val blockStart = s.toLong() * T * HOP - pad // song sample of block frame 0's first sample
            read(blockStart, input, span)
            for (c in 0 until 2) for (t in 0 until T) {
                val o = t * HOP
                for (i in 0 until N) { re[i] = (input[2 * (o + i) + c] * win[i]).toDouble(); im[i] = 0.0 }
                fft.transform(re, im)
                val sb = t * (N / 2 + 1)
                for (k in 0..N / 2) { specRe[c][sb + k] = re[k].toFloat(); specIm[c][sb + k] = im[k].toFloat() }
                val mb = (c * T + t) * BINS
                for (k in 0 until BINS) mag[mb + k] = sqrt(re[k] * re[k] + im[k] * im[k]).toFloat()
            }
            val (v, a) = model.run(mag)
            for (c in 0 until 2) for (t in 0 until T) {
                val mb = (c * T + t) * BINS
                val sb = t * (N / 2 + 1)
                var topA = 0f; var topV = 0f
                for (k in 0..N / 2) {
                    val ma: Float; val mv: Float
                    if (k < BINS) {
                        val vv = v[mb + k] * v[mb + k]; val aa = a[mb + k] * a[mb + k]
                        val den = vv + aa + 1e-10f
                        ma = (aa + 5e-11f) / den; mv = (vv + 5e-11f) / den
                        if (k >= BINS - 128) { topA += ma / 128f; topV += mv / 128f }
                    } else { ma = topA; mv = topV }
                    re[k] = (specRe[c][sb + k] * ma).toDouble(); im[k] = (specIm[c][sb + k] * ma).toDouble()
                    if (k in 1 until N / 2) { re[N - k] = re[k]; im[N - k] = -im[k] }
                }
                fft.transform(re, im, inverse = true)
                val o = t * HOP
                for (i in 0 until N) accA[2 * (o + i) + c] += (re[i] * win[i]).toFloat()
                if (vocalsOut != null) {
                    for (k in 0..N / 2) {
                        val vv: Float = if (k < BINS) {
                            val x = v[mb + k] * v[mb + k]; val y = a[mb + k] * a[mb + k]; (x + 5e-11f) / (x + y + 1e-10f)
                        } else topV
                        re[k] = (specRe[c][sb + k] * vv).toDouble(); im[k] = (specIm[c][sb + k] * vv).toDouble()
                        if (k in 1 until N / 2) { re[N - k] = re[k]; im[N - k] = -im[k] }
                    }
                    fft.transform(re, im, inverse = true)
                    for (i in 0 until N) accV[2 * (o + i) + c] += (re[i] * win[i]).toFloat()
                }
                if (c == 0) for (i in 0 until N) wsum[o + i] += win[i] * win[i]
            }
            // samples before the next block's start are complete
            val done = if (s == splits - 1) span else T * HOP
            val outBuf = FloatArray(done * 2)
            val vocBuf = if (vocalsOut != null) FloatArray(done * 2) else null
            var n = 0
            for (i in 0 until done) {
                val song = blockStart + i
                if (song < 0 || song >= totalFrames) continue
                val w = if (wsum[i] > 1e-6f) wsum[i] else 1f
                outBuf[2 * n] = accA[2 * i] / w; outBuf[2 * n + 1] = accA[2 * i + 1] / w
                if (vocBuf != null) { vocBuf[2 * n] = accV[2 * i] / w; vocBuf[2 * n + 1] = accV[2 * i + 1] / w }
                n++
            }
            if (n > 0) { write(outBuf, n); vocBuf?.let { vocalsOut?.invoke(it, n) }; written += n }
            // shift the overlap tail to the front of the accumulators
            val keep = span - T * HOP
            val nA = FloatArray(span * 2); val nV = FloatArray(span * 2); val nW = FloatArray(span)
            System.arraycopy(accA, T * HOP * 2, nA, 0, keep * 2)
            System.arraycopy(accV, T * HOP * 2, nV, 0, keep * 2)
            System.arraycopy(wsum, T * HOP, nW, 0, keep)
            accA = nA; accV = nV; wsum = nW
            progress((s + 1).toFloat() / splits)
            if (written >= totalFrames) break
        }
    }
}
