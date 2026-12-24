package com.tunesinging.app.dsp

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sqrt

private fun coef(ms: Double, sr: Int): Double = if (ms <= 0.0) 0.0 else exp(-1.0 / (ms * 0.001 * sr))
private fun toDb(v: Double): Double = 20.0 * log10(max(v, 1e-9))
private fun fromDb(db: Double): Double = 10.0.pow(db / 20.0)

/** Downward expander / noise gate with hold time. */
object NoiseGate {
    fun process(x: FloatArray, sr: Int, thresholdDb: Double, rangeDb: Double = 30.0): FloatArray {
        val y = FloatArray(x.size)
        val envAtt = coef(10.0, sr); val envRel = envAtt
        val gAtt = coef(2.0, sr); val gRel = coef(120.0, sr)
        val holdSamples = (0.08 * sr).toInt()
        var env: Double; var ms = 0.0; var g = 1.0; var hold = 0
        val floorG = fromDb(-rangeDb)
        val thr = fromDb(thresholdDb)
        for (i in x.indices) {
            val a = x[i].toDouble() * x[i]
            ms = if (a > ms) envAtt * ms + (1 - envAtt) * a else envRel * ms + (1 - envRel) * a
            env = sqrt(ms)
            val target: Double = if (env >= thr) { hold = holdSamples; 1.0 } else if (hold > 0) { hold--; 1.0 } else {
                // 3:1 downward expansion below threshold, limited by range
                val below = toDb(env) - thresholdDb
                max(floorG, fromDb(below * 2.0))
            }
            g = if (target > g) gAtt * g + (1 - gAtt) * target else gRel * g + (1 - gRel) * target
            y[i] = (x[i] * g).toFloat()
        }
        return y
    }
}

/** Feed-forward RMS compressor with soft knee and makeup gain. */
object Compressor {
    fun process(
        x: FloatArray, sr: Int, thresholdDb: Double, ratio: Double,
        attackMs: Double = 6.0, releaseMs: Double = 90.0, kneeDb: Double = 6.0, makeupDb: Double = 0.0
    ): FloatArray {
        val y = FloatArray(x.size)
        val aA = coef(attackMs, sr); val aR = coef(releaseMs, sr)
        val rmsC = coef(5.0, sr)
        var ms = 0.0; var grDb = 0.0
        val makeup = fromDb(makeupDb)
        for (i in x.indices) {
            val v = x[i].toDouble()
            ms = rmsC * ms + (1 - rmsC) * v * v
            val lvl = toDb(sqrt(ms))
            val over = lvl - thresholdDb
            val target = when {
                2 * over < -kneeDb -> 0.0
                2 * abs(over) <= kneeDb -> (1.0 / ratio - 1.0) * (over + kneeDb / 2).pow(2) / (2 * kneeDb)
                else -> (1.0 / ratio - 1.0) * over
            }
            grDb = if (target < grDb) aA * grDb + (1 - aA) * target else aR * grDb + (1 - aR) * target
            y[i] = (v * fromDb(grDb) * makeup).toFloat()
        }
        return y
    }
}

/**
 * Split-band de-esser: a Linkwitz-Riley crossover at ~5 kHz splits the voice;
 * only the upper band is turned down while a sibilant ("s", "sh") is detected.
 */
object DeEsser {
    fun process(x: FloatArray, sr: Int, amount: Double): FloatArray {
        if (amount <= 0.001) return x.copyOf()
        val fc = 5000.0
        val lp1 = Biquad().lowPass(sr, fc); val lp2 = Biquad().lowPass(sr, fc)
        val hp1 = Biquad().highPass(sr, fc); val hp2 = Biquad().highPass(sr, fc)
        val side = Biquad().bandPass(sr, 7000.0, 1.2)
        val body = Biquad().lowPass(sr, 3500.0)
        val aA = coef(0.5, sr); val aR = coef(60.0, sr)
        val gRel = coef(40.0, sr)
        var envS = 0.0; var envF = 0.0; var g = 1.0
        val thresholdDb = -22.0 - 16.0 * amount
        val ratio = 3.0 + 5.0 * amount
        val y = FloatArray(x.size)
        for (i in x.indices) {
            val v = x[i]
            val lo = lp2.process(lp1.process(v)).toDouble()
            val hi = hp2.process(hp1.process(v)).toDouble()
            val s = abs(side.process(v).toDouble())
            val f = abs(body.process(v).toDouble())
            envS = if (s > envS) aA * envS + (1 - aA) * s else aR * envS + (1 - aR) * s
            envF = if (f > envF) aA * envF + (1 - aA) * f else aR * envF + (1 - aR) * f
            val sDb = toDb(envS)
            // sibilant when the hiss band is loud in absolute terms AND not just a bright vowel
            val dominance = sDb - toDb(envF)
            val over = sDb - thresholdDb
            val target = if (over > 0 && dominance > -12.0) fromDb(-over * (1 - 1 / ratio)) else 1.0
            g = if (target < g) 0.3 * g + 0.7 * target else gRel * g + (1 - gRel) * target
            y[i] = (lo + g * hi).toFloat()
        }
        return y
    }
}

/** Gentle tube-like saturation adding warmth (asymmetric tanh, level compensated). */
object Saturator {
    fun process(x: FloatArray, drive: Double): FloatArray {
        if (drive <= 0.001) return x.copyOf()
        val k = 1.0 + drive * 4.0
        val norm = 1.0 / kotlin.math.tanh(k)
        return FloatArray(x.size) {
            val v = x[it].toDouble()
            val s = kotlin.math.tanh(k * (v + 0.05 * v * v)) * norm
            (v * (1 - drive * 0.6) + s * drive * 0.6).toFloat()
        }
    }
}

object Gain {
    fun peak(x: FloatArray): Float { var p = 0f; for (v in x) { val a = abs(v); if (a > p) p = a }; return p }

    fun normalizePeak(x: FloatArray, target: Float): FloatArray {
        val p = peak(x)
        if (p < 1e-6f) return x.copyOf()
        val g = target / p
        return FloatArray(x.size) { x[it] * g }
    }
}
