package com.tunesinging.app.dsp

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.sin

/**
 * Streaming band-limited (windowed-sinc, Blackman window) sample-rate converter
 * for interleaved multi-channel float audio.
 */
class Resampler(private val inRate: Int, private val outRate: Int, private val channels: Int) {
    private val half = 16
    private val step = inRate.toDouble() / outRate
    private val cutoff = min(1.0, outRate.toDouble() / inRate) * 0.94
    private val ovs = 512
    private val table = FloatArray(half * ovs + 2)
    private var buf = FloatArray(0)
    private var bufFrames = 0
    private var pos: Double
    val passthrough = inRate == outRate

    init {
        for (i in table.indices) {
            val t = i.toDouble() / ovs
            val sinc = if (t < 1e-9) 1.0 else sin(PI * cutoff * t) / (PI * cutoff * t)
            val wx = t / half
            val w = if (wx >= 1.0) 0.0 else 0.42 + 0.5 * cos(PI * wx) + 0.08 * cos(2 * PI * wx)
            table[i] = (cutoff * sinc * w).toFloat()
        }
        // history of `half` silent frames so the first output sample is centred correctly
        append(FloatArray(half * channels), half)
        pos = half.toDouble()
    }

    private fun kernel(t: Double): Float {
        val a = abs(t) * ovs
        val i = a.toInt()
        if (i >= table.size - 1) return 0f
        val f = (a - i).toFloat()
        return table[i] * (1 - f) + table[i + 1] * f
    }

    private fun append(src: FloatArray, frames: Int) {
        val need = (bufFrames + frames) * channels
        if (buf.size < need) buf = buf.copyOf(maxOf(need, buf.size * 2))
        System.arraycopy(src, 0, buf, bufFrames * channels, frames * channels)
        bufFrames += frames
    }

    /** Feeds [frames] interleaved frames; returns converted interleaved output. */
    fun process(src: FloatArray, frames: Int): FloatArray {
        if (passthrough) return src.copyOf(frames * channels)
        append(src, frames)
        return drain()
    }

    /** Flushes the internal state at end of stream. */
    fun flush(): FloatArray {
        if (passthrough) return FloatArray(0)
        append(FloatArray((half + 1) * channels), half + 1)
        return drain()
    }

    private fun drain(): FloatArray {
        val est = ((bufFrames - pos) / step).toInt() + 2
        var out = FloatArray(maxOf(0, est) * channels)
        var n = 0
        while (floor(pos).toInt() + half < bufFrames) {
            val i0 = floor(pos).toInt()
            val frac = pos - i0
            if ((n + 1) * channels > out.size) out = out.copyOf((n + 16) * channels)
            for (c in 0 until channels) {
                var acc = 0f
                for (k in -half + 1..half) {
                    acc += buf[(i0 + k) * channels + c] * kernel(frac - k)
                }
                out[n * channels + c] = acc
            }
            n++
            pos += step
        }
        // discard consumed history
        val keepFrom = floor(pos).toInt() - half
        if (keepFrom > 0) {
            System.arraycopy(buf, keepFrom * channels, buf, 0, (bufFrames - keepFrom) * channels)
            bufFrames -= keepFrom
            pos -= keepFrom
        }
        return out.copyOf(n * channels)
    }
}
