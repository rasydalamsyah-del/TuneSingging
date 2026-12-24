package com.tunesinging.app.dsp

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

/**
 * Stereo reverb based on Jezar's public-domain "Freeverb"
 * (8 parallel lowpass-feedback comb filters + 4 series allpass filters per side).
 */
class Reverb(private val sr: Int) {
    private class Comb(size: Int) {
        val buf = FloatArray(size); var idx = 0; var store = 0f
        fun process(x: Float, feedback: Float, damp1: Float, damp2: Float): Float {
            val out = buf[idx]
            store = out * damp2 + store * damp1
            buf[idx] = x + store * feedback
            if (++idx >= buf.size) idx = 0
            return out
        }
        fun clear() { buf.fill(0f); store = 0f }
    }
    private class AllPass(size: Int) {
        val buf = FloatArray(size); var idx = 0
        fun process(x: Float): Float {
            val bo = buf[idx]
            val out = -x + bo
            buf[idx] = x + bo * 0.5f
            if (++idx >= buf.size) idx = 0
            return out
        }
        fun clear() = buf.fill(0f)
    }

    private val scale = sr / 44100.0
    private fun s(n: Int) = max(1, (n * scale).toInt())
    private val combL = intArrayOf(1116, 1188, 1277, 1356, 1422, 1491, 1557, 1617).map { Comb(s(it)) }
    private val combR = intArrayOf(1116, 1188, 1277, 1356, 1422, 1491, 1557, 1617).map { Comb(s(it + 23)) }
    private val apL = intArrayOf(556, 441, 341, 225).map { AllPass(s(it)) }
    private val apR = intArrayOf(556, 441, 341, 225).map { AllPass(s(it + 23)) }
    private val preDelay = FloatArray(max(1, (0.025 * sr).toInt()))
    private var pdIdx = 0
    private val inHp = Biquad().highPass(sr, 180.0)
    private val inLp = Biquad().lowPass(sr, 9000.0)

    var roomSize = 0.5f
    var damping = 0.5f
    var width = 1f

    fun clear() {
        combL.forEach { it.clear() }; combR.forEach { it.clear() }
        apL.forEach { it.clear() }; apR.forEach { it.clear() }
        preDelay.fill(0f); inHp.reset(); inLp.reset()
    }

    /** Processes a mono input sample, writes the wet stereo signal into [out] (out[0]=L, out[1]=R). */
    fun process(x: Float, out: FloatArray) {
        val fb = roomSize * 0.28f + 0.7f
        val d1 = damping * 0.4f
        val d2 = 1f - d1
        val delayed = preDelay[pdIdx]
        preDelay[pdIdx] = inLp.process(inHp.process(x))
        if (++pdIdx >= preDelay.size) pdIdx = 0
        val input = delayed * 0.015f * 2f
        var l = 0f; var r = 0f
        for (c in combL) l += c.process(input, fb, d1, d2)
        for (c in combR) r += c.process(input, fb, d1, d2)
        for (a in apL) l = a.process(l)
        for (a in apR) r = a.process(r)
        val w1 = width / 2f + 0.5f
        val w2 = (1f - width) / 2f
        out[0] = l * w1 + r * w2
        out[1] = r * w1 + l * w2
    }
}

/** Ping-pong echo with a darkening filter in the feedback path. */
class Echo(private val sr: Int) {
    private val bufL = FloatArray(sr * 2)
    private val bufR = FloatArray(sr * 2)
    private var idx = 0
    private val lpL = Biquad().lowPass(sr, 5000.0)
    private val lpR = Biquad().lowPass(sr, 5000.0)
    var delayMs = 300f
    var feedback = 0.3f

    fun clear() { bufL.fill(0f); bufR.fill(0f); lpL.reset(); lpR.reset() }

    fun process(x: Float, out: FloatArray) {
        val d = (delayMs / 1000f * sr).toInt().coerceIn(1, bufL.size - 1)
        var r = idx - d
        if (r < 0) r += bufL.size
        val dl = bufL[r]; val dr = bufR[r]
        bufL[idx] = x + lpR.process(dr) * feedback
        bufR[idx] = lpL.process(dl) * feedback
        if (++idx >= bufL.size) idx = 0
        out[0] = dl; out[1] = dr
    }
}

/**
 * Removes centre-panned lead vocals from a stereo song (karaoke trick). Only the
 * vocal range (about 140 Hz - 8 kHz) of the centre is cancelled, so the bass,
 * kick and the cymbals, which usually also sit in the centre, stay in the mix.
 */
class VocalRemover(sr: Int) {
    private val lp1 = Biquad().lowPass(sr, 140.0)
    private val lp2 = Biquad().lowPass(sr, 140.0)
    private val hp1 = Biquad().highPass(sr, 8000.0)
    private val hp2 = Biquad().highPass(sr, 8000.0)
    fun clear() { lp1.reset(); lp2.reset(); hp1.reset(); hp2.reset() }
    fun process(l: Float, r: Float, amount: Float, out: FloatArray) {
        val mid = (l + r) * 0.5f
        val side = (l - r) * 0.5f
        val low = lp2.process(lp1.process(mid))
        val high = hp2.process(hp1.process(mid))
        val keptMid = low + high + (mid - low - high) * (1f - amount)
        out[0] = keptMid + side
        out[1] = keptMid - side
    }
}

/** Brick-wall style peak limiter with short look-ahead. */
class Limiter(private val sr: Int, private val ceiling: Float = 0.97f) {
    private val la = max(1, (0.0015 * sr).toInt())
    private val dl = FloatArray(la)
    private val dr = FloatArray(la)
    private var idx = 0
    private var gain = 1f
    private val att = (1 - exp(-1.0 / (0.0015 * sr))).toFloat()
    private val rel = (1 - exp(-1.0 / (0.12 * sr))).toFloat()
    private var hold = 0
    private var holdTarget = 1f

    fun clear() { dl.fill(0f); dr.fill(0f); gain = 1f; hold = 0; holdTarget = 1f }

    fun process(io: FloatArray) {
        val l = io[0]; val r = io[1]
        val pk = max(abs(l), abs(r))
        val target = if (pk > ceiling) ceiling / pk else 1f
        if (target <= holdTarget) { holdTarget = target; hold = la } else if (hold > 0) hold-- else holdTarget = target
        gain += (holdTarget - gain) * (if (holdTarget < gain) att * 4 else rel)
        val ol = dl[idx]; val or = dr[idx]
        dl[idx] = l; dr[idx] = r
        if (++idx >= la) idx = 0
        io[0] = (ol * gain).coerceIn(-ceiling, ceiling)
        io[1] = (or * gain).coerceIn(-ceiling, ceiling)
    }
}

internal fun dbToLin(db: Float): Float = if (db <= -60f) 0f else Math.pow(10.0, db / 20.0).toFloat()

internal fun clamp01(v: Float) = min(1f, max(0f, v))

/**
 * Double-tracking effect: two short, slowly modulated delayed copies of the
 * voice panned left and right make it sound thicker, like a stacked take.
 */
class Doubler(private val sr: Int) {
    private val buf = FloatArray((0.06 * sr).toInt() + 4)
    private var idx = 0
    private var phase1 = 0.0
    private var phase2 = 1.3
    private val inc1 = 2 * Math.PI * 0.31 / sr
    private val inc2 = 2 * Math.PI * 0.43 / sr

    fun clear() { buf.fill(0f); idx = 0 }

    fun push(x: Float) {
        buf[idx] = x
        if (++idx >= buf.size) idx = 0
    }

    private fun tap(delaySamples: Double): Float {
        var pos = idx - 1 - delaySamples
        while (pos < 0) pos += buf.size
        val i0 = pos.toInt() % buf.size
        val i1 = (i0 + 1) % buf.size
        val frac = (pos - kotlin.math.floor(pos)).toFloat()
        return buf[i0] * (1 - frac) + buf[i1] * frac
    }

    fun process(x: Float, out: FloatArray) {
        push(x)
        phase1 += inc1; phase2 += inc2
        val d1 = (0.019 + 0.003 * kotlin.math.sin(phase1)) * sr
        val d2 = (0.026 + 0.003 * kotlin.math.sin(phase2)) * sr
        out[0] = tap(d1)
        out[1] = tap(d2)
    }
}
