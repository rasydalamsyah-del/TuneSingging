package com.tunesinging.app.dsp

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow

/**
 * Light, sample-by-sample voice chain used for live monitoring while
 * recording (what the singer hears in the headphones). The recorded take
 * itself stays dry so the full offline chain can be applied afterwards.
 */
class LiveVoiceFx(sr: Int) {
    private val hp1 = Biquad().highPass(sr, 90.0, 0.541)
    private val hp2 = Biquad().highPass(sr, 90.0, 1.307)
    private val presence = Biquad().peaking(sr, 3200.0, 0.9, 2.0)
    private val warmth = Biquad().lowShelf(sr, 200.0, 1.5)
    private val reverb = Reverb(sr).apply { roomSize = 0.55f; damping = 0.55f }
    private val att = exp(-1.0 / (0.005 * sr))
    private val rel = exp(-1.0 / (0.1 * sr))
    private var env = 0.0
    private val wet = FloatArray(2)
    var reverbMix = 0.2f

    /** Returns the processed stereo pair in [out]. */
    fun process(x: Float, out: FloatArray) {
        var v = warmth.process(presence.process(hp2.process(hp1.process(x))))
        val a = abs(v.toDouble())
        env = if (a > env) att * env + (1 - att) * a else rel * env + (1 - rel) * a
        val lvl = 20 * log10(max(env, 1e-9))
        val thr = -24.0
        val gr = if (lvl > thr) (thr - lvl) * (1 - 1 / 3.0) else 0.0
        v = (v * 10.0.pow((gr + 6.0) / 20.0)).toFloat()
        reverb.process(v, wet)
        out[0] = v + wet[0] * reverbMix * 3f
        out[1] = v + wet[1] * reverbMix * 3f
    }
}

/** Single-producer / single-consumer float ring buffer for low-latency monitoring. */
class FloatRing(capacity: Int) {
    private val buf = FloatArray(capacity)
    @Volatile private var w = 0L
    @Volatile private var r = 0L

    fun available(): Int = (w - r).toInt()

    fun write(src: FloatArray, n: Int) {
        var wl = w
        for (i in 0 until n) { buf[(wl % buf.size).toInt()] = src[i]; wl++ }
        w = wl
        // keep latency bounded: if the reader fell behind, skip old samples
        if (w - r > buf.size / 2) r = w - buf.size / 4
    }

    fun read(): Float {
        if (r >= w) return 0f
        val v = buf[(r % buf.size).toInt()]
        r++
        return v
    }

    fun clear() { r = w }
}
