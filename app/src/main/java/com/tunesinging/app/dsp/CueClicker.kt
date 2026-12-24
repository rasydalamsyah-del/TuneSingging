package com.tunesinging.app.dsp

import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

/**
 * Adds a short "tick" to the headphone mix 3, 2 and 1 seconds before each cue
 * line, so the singer hears the count-in. It is only mixed into what the
 * singer hears, never into the recording or the exported song.
 */
class CueClicker(private val sr: Int) {
    /** Music frames at which cue lines start, sorted. */
    @Volatile var cues: LongArray = LongArray(0)
    @Volatile var enabled: Boolean = false
    private val len = (0.03 * sr).toInt()
    private val tickLow = FloatArray(len) { (sin(2 * PI * 1000.0 * it / sr) * exp(-it / (0.006 * sr))).toFloat() }
    private val tickHigh = FloatArray(len) { (sin(2 * PI * 1500.0 * it / sr) * exp(-it / (0.006 * sr))).toFloat() }

    /** Mixes ticks for music frames [start, start + n) into interleaved stereo [buf]. */
    fun mix(start: Long, buf: FloatArray, n: Int, gain: Float = 0.35f) {
        if (!enabled) return
        val c = cues
        if (c.isEmpty()) return
        val end = start + n
        // cues whose ticks can fall inside this block: cue in [start, end + 3 s + len)
        var lo = 0; var hi = c.size
        while (lo < hi) { val m = (lo + hi) ushr 1; if (c[m] < start) lo = m + 1 else hi = m }
        var i = lo
        while (i < c.size && c[i] < end + 3L * sr + len) {
            for (k in 1..3) {
                val tickStart = c[i] - k.toLong() * sr
                if (tickStart >= end || tickStart + len <= start) continue
                val tick = if (k == 1) tickHigh else tickLow
                val from = maxOf(start, tickStart); val to = minOf(end, tickStart + len)
                for (t in from until to) {
                    val v = tick[(t - tickStart).toInt()] * gain
                    val o = (t - start).toInt() * 2
                    buf[o] += v; buf[o + 1] += v
                }
            }
            i++
        }
    }
}
