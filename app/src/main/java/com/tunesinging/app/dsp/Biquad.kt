package com.tunesinging.app.dsp

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Second order IIR filter (transposed direct form II).
 * Coefficients follow Robert Bristow-Johnson's "Audio EQ Cookbook".
 */
class Biquad {
    private var b0 = 1.0
    private var b1 = 0.0
    private var b2 = 0.0
    private var a1 = 0.0
    private var a2 = 0.0
    private var z1 = 0.0
    private var z2 = 0.0

    fun process(x: Float): Float {
        val xd = x.toDouble()
        val y = b0 * xd + z1
        z1 = b1 * xd - a1 * y + z2
        z2 = b2 * xd - a2 * y
        return y.toFloat()
    }

    fun processInPlace(buf: FloatArray) {
        for (i in buf.indices) buf[i] = process(buf[i])
    }

    fun reset() {
        z1 = 0.0; z2 = 0.0
    }

    private fun set(nb0: Double, nb1: Double, nb2: Double, na0: Double, na1: Double, na2: Double): Biquad {
        b0 = nb0 / na0; b1 = nb1 / na0; b2 = nb2 / na0
        a1 = na1 / na0; a2 = na2 / na0
        return this
    }

    fun lowPass(sr: Int, f: Double, q: Double = 0.7071): Biquad {
        val w0 = 2 * PI * clampF(f, sr) / sr
        val c = cos(w0); val alpha = sin(w0) / (2 * q)
        return set((1 - c) / 2, 1 - c, (1 - c) / 2, 1 + alpha, -2 * c, 1 - alpha)
    }

    fun highPass(sr: Int, f: Double, q: Double = 0.7071): Biquad {
        val w0 = 2 * PI * clampF(f, sr) / sr
        val c = cos(w0); val alpha = sin(w0) / (2 * q)
        return set((1 + c) / 2, -(1 + c), (1 + c) / 2, 1 + alpha, -2 * c, 1 - alpha)
    }

    /** Band pass with 0 dB peak gain. */
    fun bandPass(sr: Int, f: Double, q: Double): Biquad {
        val w0 = 2 * PI * clampF(f, sr) / sr
        val c = cos(w0); val alpha = sin(w0) / (2 * q)
        return set(alpha, 0.0, -alpha, 1 + alpha, -2 * c, 1 - alpha)
    }

    fun peaking(sr: Int, f: Double, q: Double, gainDb: Double): Biquad {
        val a = 10.0.pow(gainDb / 40)
        val w0 = 2 * PI * clampF(f, sr) / sr
        val c = cos(w0); val alpha = sin(w0) / (2 * q)
        return set(1 + alpha * a, -2 * c, 1 - alpha * a, 1 + alpha / a, -2 * c, 1 - alpha / a)
    }

    fun lowShelf(sr: Int, f: Double, gainDb: Double): Biquad {
        val a = 10.0.pow(gainDb / 40)
        val w0 = 2 * PI * clampF(f, sr) / sr
        val c = cos(w0); val alpha = sin(w0) / 2 * sqrt(2.0)
        val sa = 2 * sqrt(a) * alpha
        return set(
            a * ((a + 1) - (a - 1) * c + sa),
            2 * a * ((a - 1) - (a + 1) * c),
            a * ((a + 1) - (a - 1) * c - sa),
            (a + 1) + (a - 1) * c + sa,
            -2 * ((a - 1) + (a + 1) * c),
            (a + 1) + (a - 1) * c - sa
        )
    }

    fun highShelf(sr: Int, f: Double, gainDb: Double): Biquad {
        val a = 10.0.pow(gainDb / 40)
        val w0 = 2 * PI * clampF(f, sr) / sr
        val c = cos(w0); val alpha = sin(w0) / 2 * sqrt(2.0)
        val sa = 2 * sqrt(a) * alpha
        return set(
            a * ((a + 1) + (a - 1) * c + sa),
            -2 * a * ((a - 1) + (a + 1) * c),
            a * ((a + 1) + (a - 1) * c - sa),
            (a + 1) - (a - 1) * c + sa,
            2 * ((a - 1) - (a + 1) * c),
            (a + 1) - (a - 1) * c - sa
        )
    }

    private fun clampF(f: Double, sr: Int): Double = f.coerceIn(10.0, sr * 0.49)
}
