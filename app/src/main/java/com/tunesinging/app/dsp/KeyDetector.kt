package com.tunesinging.app.dsp

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** Key, tuning and per-moment harmony (chroma) of a song. */
data class SongKey(
    val tonic: Int,            // 0 = C .. 11 = B
    val minor: Boolean,
    val confidence: Float,     // 0..1 (correlation margin)
    val tuningCents: Float,    // deviation of the song from A = 440 Hz, -50..50
    val chromaHop: Int,        // frames (samples) between chroma vectors
    val chroma: FloatArray     // 12 values per hop, normalised 0..1
) {
    val scale: ScaleType get() = if (minor) ScaleType.MINOR else ScaleType.MAJOR
    val name: String get() = MusicScale.NOTE_NAMES[tonic] + if (minor) " minor" else " mayor"
    val chromaFrames: Int get() = chroma.size / 12

    /** Pitch classes that sound strongest in the music around [frame]. */
    fun strongNotes(frame: Long, count: Int = 3): IntArray {
        if (chromaFrames == 0) return IntArray(0)
        val i = (frame / chromaHop).toInt().coerceIn(0, chromaFrames - 1)
        return (0 until 12).sortedByDescending { chroma[i * 12 + it] }.take(count).toIntArray()
    }
}

/**
 * Estimates the key of a song with the Krumhansl–Schmuckler key-finding
 * algorithm on a tuning-corrected chromagram, and the song's tuning reference
 * (how far its notes sit from A = 440 Hz) from the spectral peaks.
 */
object KeyDetector {
    private val MAJOR = doubleArrayOf(6.35, 2.23, 3.48, 2.33, 4.38, 4.09, 2.52, 5.19, 2.39, 3.66, 2.29, 2.88)
    private val MINOR = doubleArrayOf(6.33, 2.68, 3.52, 5.38, 2.60, 3.53, 2.54, 4.75, 3.98, 2.69, 3.34, 3.17)

    private const val N = 8192
    private const val HOP = 4096

    fun analyze(src: StereoSource, sr: Int, maxSeconds: Int = 12 * 60, progress: (Float) -> Unit = {}): SongKey {
        val fft = Fft(N)
        val win = DoubleArray(N) { 0.5 - 0.5 * cos(2 * PI * it / N) }
        val total = minOf(src.frames, maxSeconds.toLong() * sr)
        val frames = maxOf(1, (total / HOP).toInt())
        val stereo = FloatArray(N * 2)
        val re = DoubleArray(N)
        val im = DoubleArray(N)
        val mag = DoubleArray(N / 2)
        val kMin = (60.0 * N / sr).toInt().coerceAtLeast(2)
        val kMax = (2100.0 * N / sr).toInt().coerceAtMost(N / 2 - 2)

        // Pass 1: tuning from interpolated spectral peaks (circular mean of semitone fractions).
        var tx = 0.0; var ty = 0.0
        val peaksPerFrame = ArrayList<DoubleArray>(frames) // midi(float), weight pairs flattened
        for (f in 0 until frames) {
            src.read(f.toLong() * HOP, stereo, N)
            for (i in 0 until N) { re[i] = (stereo[2 * i] + stereo[2 * i + 1]) * 0.5 * win[i]; im[i] = 0.0 }
            fft.transform(re, im)
            var maxMag = 0.0
            for (k in kMin..kMax) { mag[k] = sqrt(re[k] * re[k] + im[k] * im[k]); if (mag[k] > maxMag) maxMag = mag[k] }
            val pHz = ArrayList<Double>(); val pW = ArrayList<Double>()
            if (maxMag > 1e-6) {
                for (k in kMin + 1 until kMax) {
                    val m = mag[k]
                    if (m > mag[k - 1] && m >= mag[k + 1] && m > maxMag * 0.05) {
                        val a = ln(mag[k - 1] + 1e-12); val b = ln(m + 1e-12); val c = ln(mag[k + 1] + 1e-12)
                        val d = a - 2 * b + c
                        val off = if (abs(d) > 1e-12) (0.5 * (a - c) / d).coerceIn(-0.5, 0.5) else 0.0
                        pHz.add((k + off) * sr / N); pW.add(m / maxMag)
                    }
                }
            }
            // Overtones (2x, 3x, 4x, 5x, 6x of a lower note) would push the chroma towards the fifth
            // and third above the real notes, so they are discounted.
            val w = pW.toDoubleArray()
            for (i in pHz.indices) for (j in 0 until i) {
                val ratio = pHz[i] / pHz[j]
                val h = ratio.roundToInt()
                if (h in 2..6 && abs(1200 * ln(ratio / h) / ln(2.0)) < 30 && pW[j] >= pW[i] * 0.3) { w[i] *= 0.25; break }
            }
            val list = DoubleArray(pHz.size * 2)
            for (i in pHz.indices) {
                val midi = MusicScale.hzToMidi(pHz[i])
                // the bass line says most about the key's tonic
                val bass = if (pHz[i] < 260.0) 1.6 else 1.0
                list[2 * i] = midi; list[2 * i + 1] = w[i] * bass
                val frac = midi - midi.roundToInt()
                tx += pW[i] * cos(2 * PI * frac); ty += pW[i] * sin(2 * PI * frac)
            }
            peaksPerFrame.add(list)
            if (f % 50 == 0) progress(0.8f * f / frames)
        }
        val tuning = if (tx == 0.0 && ty == 0.0) 0.0 else atan2(ty, tx) / (2 * PI) // in semitones, -0.5..0.5

        // Pass 2: chroma per frame, folding tuning-corrected peaks into pitch classes.
        val chroma = FloatArray(frames * 12)
        val total12 = DoubleArray(12)
        for (f in 0 until frames) {
            val p = peaksPerFrame[f]
            var i = 0
            while (i < p.size) {
                val pc = (((p[i] - tuning).roundToInt() % 12) + 12) % 12
                val w = sqrt(p[i + 1])
                chroma[f * 12 + pc] += w.toFloat()
                total12[pc] += w
                i += 2
            }
            var mx = 0f
            for (c in 0 until 12) if (chroma[f * 12 + c] > mx) mx = chroma[f * 12 + c]
            if (mx > 0f) for (c in 0 until 12) chroma[f * 12 + c] /= mx
        }
        progress(0.9f)

        // Krumhansl–Schmuckler: correlate the overall pitch-class profile with 24 rotated key profiles.
        val scores = DoubleArray(24)
        for (key in 0 until 12) {
            scores[key] = correlate(total12, MAJOR, key)
            scores[12 + key] = correlate(total12, MINOR, key)
        }
        val order = scores.indices.sortedByDescending { scores[it] }
        val best = order[0]
        val second = scores[order[1]]
        val conf = ((scores[best] - second) * 4 + scores[best].coerceAtLeast(0.0) * 0.5).coerceIn(0.0, 1.0)
        progress(1f)
        return SongKey(
            tonic = best % 12, minor = best >= 12, confidence = conf.toFloat(),
            tuningCents = (tuning * 100).toFloat(), chromaHop = HOP, chroma = chroma
        )
    }

    private fun correlate(x: DoubleArray, profile: DoubleArray, key: Int): Double {
        val mx = x.average(); val mp = profile.average()
        var num = 0.0; var dx = 0.0; var dp = 0.0
        for (i in 0 until 12) {
            val a = x[(i + key) % 12] - mx
            val b = profile[i] - mp
            num += a * b; dx += a * a; dp += b * b
        }
        return if (dx <= 0 || dp <= 0) 0.0 else num / sqrt(dx * dp)
    }
}

/** How the recorded singing relates to the song: range, accuracy and how often it matches the music's notes. */
data class PitchReport(
    val voicedSeconds: Float,
    val lowestMidi: Int,
    val highestMidi: Int,
    val commonMidi: Int,
    val meanAbsCents: Float,     // average distance to the nearest note of the song's scale
    val inTunePercent: Float,    // share of sung time within 25 cents of a scale note
    val matchSongPercent: Float  // share of sung time whose note is among the strongest notes in the music at that moment (-1 = no song)
)

object PitchAnalyzer {
    fun noteName(midi: Int): String = MusicScale.NOTE_NAMES[((midi % 12) + 12) % 12] + (midi / 12 - 1)

    /**
     * @param musicShiftFrames voice sample index that lines up with music frame 0
     */
    fun analyze(
        voice: FloatArray, sr: Int, key: Int, scale: ScaleType, refCents: Float,
        song: SongKey?, musicShiftFrames: Long, progress: (Float) -> Unit = {}
    ): PitchReport? {
        val f0 = PitchDetector.track(voice, sr, progress = progress)
        val hop = PitchDetector.HOP
        val midis = ArrayList<Double>()
        var absSum = 0.0; var inTune = 0; var match = 0; var matchable = 0
        val hist = IntArray(128)
        for (i in f0.indices) {
            val hz = f0[i].toDouble()
            if (hz <= 0) continue
            val m = MusicScale.hzToMidi(hz) - refCents / 100.0
            midis.add(m)
            val target = MusicScale.nearestInScale(m, key, scale)
            val cents = abs(m - target) * 100
            absSum += cents
            if (cents <= 25) inTune++
            val r = m.roundToInt()
            if (r in 0..127) hist[r]++
            if (song != null) {
                val musicFrame = i.toLong() * hop - musicShiftFrames
                if (musicFrame >= 0 && musicFrame / song.chromaHop < song.chromaFrames) {
                    matchable++
                    val pc = ((r % 12) + 12) % 12
                    if (song.strongNotes(musicFrame).contains(pc)) match++
                }
            }
        }
        if (midis.size < 10) return null
        val sorted = midis.sorted()
        val lo = sorted[(sorted.size * 0.03).toInt()].roundToInt()
        val hi = sorted[(sorted.size * 0.97).toInt().coerceAtMost(sorted.size - 1)].roundToInt()
        val common = hist.indices.maxByOrNull { hist[it] } ?: lo
        return PitchReport(
            voicedSeconds = midis.size * hop.toFloat() / sr,
            lowestMidi = lo, highestMidi = hi, commonMidi = common,
            meanAbsCents = (absSum / midis.size).toFloat(),
            inTunePercent = inTune * 100f / midis.size,
            matchSongPercent = if (song == null || matchable == 0) -1f else match * 100f / matchable
        )
    }
}
