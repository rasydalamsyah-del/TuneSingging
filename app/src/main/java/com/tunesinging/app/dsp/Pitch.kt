package com.tunesinging.app.dsp

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

enum class ScaleType(val label: String, val steps: IntArray) {
    MAJOR("Mayor", intArrayOf(0, 2, 4, 5, 7, 9, 11)),
    MINOR("Minor", intArrayOf(0, 2, 3, 5, 7, 8, 10)),
    PENTA_MAJOR("Pentatonik Mayor", intArrayOf(0, 2, 4, 7, 9)),
    PENTA_MINOR("Pentatonik Minor", intArrayOf(0, 3, 5, 7, 10)),
    CHROMATIC("Kromatik", intArrayOf(0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11));
}

object MusicScale {
    val NOTE_NAMES = arrayOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B")

    fun hzToMidi(hz: Double): Double = 69.0 + 12.0 * ln(hz / 440.0) / ln(2.0)

    /** Nearest MIDI note (as Double) that belongs to the scale with tonic [key] (0 = C). */
    fun nearestInScale(midi: Double, key: Int, scale: ScaleType): Double {
        val base = midi.roundToInt()
        var best = base.toDouble()
        var bestDist = Double.MAX_VALUE
        for (cand in base - 2..base + 2) {
            val pc = ((cand - key) % 12 + 12) % 12
            if (scale.steps.contains(pc)) {
                val d = abs(cand - midi)
                if (d < bestDist) { bestDist = d; best = cand.toDouble() }
            }
        }
        return best
    }
}

/**
 * Fundamental frequency tracker based on the YIN algorithm
 * (de Cheveigné & Kawahara, 2002), run on a 4x decimated signal for speed.
 */
object PitchDetector {
    const val HOP = 512          // analysis hop at the original rate
    private const val DEC = 4

    /** @return f0 in Hz per hop (0 = unvoiced). */
    fun track(x: FloatArray, sr: Int, minHz: Double = 70.0, maxHz: Double = 1000.0, progress: (Float) -> Unit = {}): FloatArray {
        // anti-alias + decimate
        val lp1 = Biquad().lowPass(sr, sr / (2.0 * DEC) * 0.8, 0.541)
        val lp2 = Biquad().lowPass(sr, sr / (2.0 * DEC) * 0.8, 1.307)
        val dsr = sr / DEC
        val d = FloatArray(x.size / DEC + 1)
        var j = 0
        for (i in x.indices) {
            val v = lp2.process(lp1.process(x[i]))
            if (i % DEC == 0 && j < d.size) d[j++] = v
        }
        val w = 512
        val tauMin = max(2, (dsr / maxHz).toInt())
        val tauMax = min(w - 1, (dsr / minHz).toInt() + 1)
        val hopD = HOP / DEC
        val nFrames = x.size / HOP + 1
        val f0 = FloatArray(nFrames)
        val diff = DoubleArray(tauMax + 2)
        // global loudness reference for voicing decision
        var gPeak = 0.0
        for (v in d) gPeak = max(gPeak, abs(v.toDouble()))
        val silence = gPeak * 0.02
        for (f in 0 until nFrames) {
            val start = f * hopD - w / 2
            if (start < 0 || start + w + tauMax >= d.size) { f0[f] = 0f; continue }
            var rms = 0.0
            for (i in 0 until w) { val v = d[start + i].toDouble(); rms += v * v }
            rms = sqrt(rms / w)
            if (rms < silence) { f0[f] = 0f; continue }
            diff[0] = 1.0
            var running = 0.0
            for (tau in 1..tauMax) {
                var s = 0.0
                for (i in 0 until w) {
                    val dd = d[start + i] - d[start + i + tau]
                    s += dd * dd
                }
                running += s
                diff[tau] = if (running > 0) s * tau / running else 1.0
            }
            var tauEst = -1
            val thr = 0.15
            var tau = tauMin
            while (tau < tauMax) {
                if (diff[tau] < thr) {
                    while (tau + 1 < tauMax && diff[tau + 1] < diff[tau]) tau++
                    tauEst = tau; break
                }
                tau++
            }
            if (tauEst < 0) {
                // fall back to global minimum, accept only if clearly periodic
                var best = tauMin
                for (t in tauMin until tauMax) if (diff[t] < diff[best]) best = t
                if (diff[best] < 0.3) tauEst = best
            }
            if (tauEst <= 0) { f0[f] = 0f; continue }
            // parabolic interpolation
            val a = diff[tauEst - 1]; val b = diff[tauEst]; val c = diff[min(tauEst + 1, tauMax)]
            val denom = a - 2 * b + c
            val shift = if (abs(denom) > 1e-12) 0.5 * (a - c) / denom else 0.0
            val tauF = tauEst + shift.coerceIn(-1.0, 1.0)
            val hz = dsr / tauF
            f0[f] = if (hz in minHz..maxHz) hz.toFloat() else 0f
            if (f % 200 == 0) progress(f.toFloat() / nFrames)
        }
        return medianFilter(f0)
    }

    private fun medianFilter(f0: FloatArray): FloatArray {
        val out = f0.copyOf()
        val win = FloatArray(5)
        for (i in 2 until f0.size - 2) {
            if (f0[i] == 0f) continue
            var n = 0
            for (k in -2..2) if (f0[i + k] > 0f) win[n++] = f0[i + k]
            if (n >= 3) { val s = win.copyOf(n); s.sort(); out[i] = s[n / 2] }
        }
        return out
    }
}

/**
 * Pitch correction ("auto-tune") using TD-PSOLA (time-domain pitch synchronous
 * overlap-add). Each detected period is re-spaced so the voice moves towards the
 * nearest note of the chosen key/scale. [strength] 0..1 controls how far, [retuneMs]
 * how fast (0 = hard robotic snap, 100+ = natural).
 */
object PitchCorrector {
    fun process(
        x: FloatArray, sr: Int, key: Int, scale: ScaleType,
        strength: Double, retuneMs: Double, transposeSemis: Double = 0.0,
        refCents: Double = 0.0,
        progress: (Float) -> Unit = {}
    ): FloatArray {
        if (strength <= 0.001 && abs(transposeSemis) < 0.01) return x.copyOf()
        val f0 = PitchDetector.track(x, sr, progress = { progress(it * 0.6f) })
        val hop = PitchDetector.HOP
        val hopSec = hop.toDouble() / sr
        val smooth = if (retuneMs <= 0.5) 1.0 else 1.0 - exp(-hopSec / (retuneMs / 1000.0))
        val ratio = DoubleArray(f0.size)
        val period = DoubleArray(f0.size)
        var shift = 0.0
        for (i in f0.indices) {
            val hz = f0[i].toDouble()
            val target = if (hz > 0) {
                // work relative to the song's own tuning so notes land where the music is
                val m = MusicScale.hzToMidi(hz) - refCents / 100.0
                val goal = MusicScale.nearestInScale(m, key, scale)
                (goal - m) * strength + transposeSemis
            } else transposeSemis
            shift += (target - shift) * if (hz > 0) smooth else 0.3
            ratio[i] = 2.0.pow(shift / 12.0)
            period[i] = if (hz > 0) sr / hz else sr / 100.0
        }
        fun at(arr: DoubleArray, sample: Int): Double = arr[(sample / hop).coerceIn(0, arr.size - 1)]

        // analysis marks spaced one period apart
        val marks = ArrayList<Int>(x.size / 200 + 16)
        var t = 0.0
        while (t < x.size) { marks.add(t.toInt()); t += at(period, t.toInt()).coerceAtLeast(20.0) }
        val y = DoubleArray(x.size)
        val wsum = DoubleArray(x.size)
        var ts = 0.0
        var mi = 0
        var count = 0
        while (ts < x.size) {
            val tsi = ts.toInt()
            while (mi + 1 < marks.size && abs(marks[mi + 1] - tsi) <= abs(marks[mi] - tsi)) mi++
            val ma = marks[mi]
            val p = at(period, ma).roundToInt().coerceAtLeast(20)
            val r = at(ratio, ma)
            val len = 2 * p
            for (k in -p..p) {
                val src = ma + k
                val dst = tsi + k
                if (dst < 0 || dst >= x.size) continue
                val w = 0.5 + 0.5 * cos(PI * k / p)
                val s = if (src in x.indices) x[src].toDouble() else 0.0
                y[dst] += s * w
                wsum[dst] += w
            }
            ts += (len / 2.0) / r
            if (++count % 4000 == 0) progress(0.6f + 0.4f * (ts / x.size).toFloat())
        }
        progress(1f)
        return FloatArray(x.size) { if (wsum[it] > 0.05) (y[it] / wsum[it]).toFloat() else x[it] }
    }
}
