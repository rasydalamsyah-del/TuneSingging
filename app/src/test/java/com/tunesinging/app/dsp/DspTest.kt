package com.tunesinging.app.dsp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt

class DspTest {
    private val sr = 48000

    private fun sine(hz: Double, seconds: Double, amp: Double = 0.5, rate: Int = sr) =
        FloatArray((seconds * rate).toInt()) { (amp * sin(2 * PI * hz * it / rate)).toFloat() }

    private fun saw(hz: Double, seconds: Double, amp: Double = 0.4) =
        FloatArray((seconds * sr).toInt()) { val ph = (hz * it / sr) % 1.0; (amp * (2 * ph - 1)).toFloat() }

    private fun rms(x: FloatArray, from: Int = 0, to: Int = x.size): Double {
        var s = 0.0
        for (i in from until to) s += x[i] * x[i].toDouble()
        return sqrt(s / maxOf(1, to - from))
    }

    private fun db(v: Double) = 20 * log10(maxOf(v, 1e-12))

    private fun assertFinite(x: FloatArray) = x.forEach { assertTrue("non finite sample", it.isFinite()) }

    /** median f0 of the middle part of a signal */
    private fun medianPitch(x: FloatArray): Double {
        val f0 = PitchDetector.track(x, sr)
        val v = f0.filter { it > 0f }.sorted()
        assertTrue("no voiced frames", v.isNotEmpty())
        return v[v.size / 2].toDouble()
    }

    @Test fun highPassRemovesRumbleKeepsVoice() {
        val low = sine(30.0, 1.0); val mid = sine(1000.0, 1.0)
        val f1 = Biquad().highPass(sr, 100.0, 0.541); val f2 = Biquad().highPass(sr, 100.0, 1.307)
        val g1 = Biquad().highPass(sr, 100.0, 0.541); val g2 = Biquad().highPass(sr, 100.0, 1.307)
        val lo = FloatArray(low.size) { f2.process(f1.process(low[it])) }
        val hi = FloatArray(mid.size) { g2.process(g1.process(mid[it])) }
        assertTrue(db(rms(lo, sr / 2) / rms(low, sr / 2)) < -35)
        assertEquals(0.0, db(rms(hi, sr / 2) / rms(mid, sr / 2)), 0.5)
    }

    @Test fun shelvesAndPeakingHaveExpectedGain() {
        val x = sine(100.0, 1.0)
        val y = FloatArray(x.size).also { val f = Biquad().lowShelf(sr, 300.0, 6.0); for (i in x.indices) it[i] = f.process(x[i]) }
        assertEquals(6.0, db(rms(y, sr / 2) / rms(x, sr / 2)), 0.7)
        val h = sine(15000.0, 1.0)
        val hy = FloatArray(h.size).also { val f = Biquad().highShelf(sr, 8000.0, -6.0); for (i in h.indices) it[i] = f.process(h[i]) }
        assertEquals(-6.0, db(rms(hy, sr / 2) / rms(h, sr / 2)), 0.7)
        val p = sine(3500.0, 1.0)
        val py = FloatArray(p.size).also { val f = Biquad().peaking(sr, 3500.0, 1.0, 4.0); for (i in p.indices) it[i] = f.process(p[i]) }
        assertEquals(4.0, db(rms(py, sr / 2) / rms(p, sr / 2)), 0.3)
    }

    @Test fun fftRoundTripAndPeak() {
        val n = 1024
        val fft = Fft(n)
        val re = DoubleArray(n) { sin(2 * PI * 37 * it / n) }
        val orig = re.copyOf()
        val im = DoubleArray(n)
        fft.transform(re, im)
        var best = 0
        for (k in 1 until n / 2) if (re[k] * re[k] + im[k] * im[k] > re[best] * re[best] + im[best] * im[best]) best = k
        assertEquals(37, best)
        fft.transform(re, im, inverse = true)
        for (i in 0 until n) assertEquals(orig[i], re[i], 1e-9)
    }

    @Test fun noiseReductionCleansHissButKeepsVoice() {
        val rnd = Random(7)
        val len = sr * 4
        val clean = FloatArray(len)
        // "phrases": harmonic tone from 1.0-2.0 s and 2.6-3.6 s
        for (i in 0 until len) {
            val t = i.toDouble() / sr
            if (t in 1.0..2.0 || t in 2.6..3.6) clean[i] = (0.3 * sin(2 * PI * 220 * t) + 0.15 * sin(2 * PI * 440 * t) + 0.08 * sin(2 * PI * 660 * t)).toFloat()
        }
        val noisy = FloatArray(len) { clean[it] + (rnd.nextGaussian() * 0.02).toFloat() }
        val out = NoiseReducer.process(noisy, 0.8f)
        assertFinite(out)
        assertEquals(noisy.size, out.size)
        val noiseBefore = rms(noisy, sr / 4, sr * 3 / 4)
        val noiseAfter = rms(out, sr / 4, sr * 3 / 4)
        assertTrue("noise reduced by ${db(noiseAfter / noiseBefore)} dB", db(noiseAfter / noiseBefore) < -12)
        val voiceBefore = rms(clean, (1.2 * sr).toInt(), (1.8 * sr).toInt())
        val voiceAfter = rms(out, (1.2 * sr).toInt(), (1.8 * sr).toInt())
        assertEquals(0.0, db(voiceAfter / voiceBefore), 1.5)
    }

    @Test fun yinDetectsPitchOfSineAndSaw() {
        assertEquals(220.0, medianPitch(sine(220.0, 1.0)), 2.0)
        assertEquals(150.0, medianPitch(saw(150.0, 1.0)), 2.0)
        assertEquals(523.25, medianPitch(saw(523.25, 1.0)), 5.0)
    }

    @Test fun scaleSnapping() {
        // 61.5 is between C#4 and D4; C major -> D (62) or C (60)? nearest member is 62
        assertEquals(62.0, MusicScale.nearestInScale(61.6, 0, ScaleType.MAJOR), 0.0)
        assertEquals(60.0, MusicScale.nearestInScale(60.4, 0, ScaleType.MAJOR), 0.0)
        assertEquals(61.0, MusicScale.nearestInScale(60.6, 0, ScaleType.CHROMATIC), 0.0)
        assertEquals(69.0, MusicScale.hzToMidi(440.0), 1e-9)
    }

    @Test fun autoTunePullsOffKeyNoteToScale() {
        // 228 Hz is ~ +0.62 semitones above A3 (220 Hz); A belongs to C major.
        val x = saw(228.0, 1.5)
        val y = PitchCorrector.process(x, sr, key = 0, scale = ScaleType.MAJOR, strength = 1.0, retuneMs = 0.0)
        assertFinite(y)
        assertEquals(x.size, y.size)
        assertEquals(220.0, medianPitch(y), 2.5)
        // level preserved
        assertEquals(0.0, db(rms(y, sr / 4, sr) / rms(x, sr / 4, sr)), 2.0)
    }

    @Test fun transposeOctaveUp() {
        val y = PitchCorrector.process(saw(200.0, 1.5), sr, 0, ScaleType.CHROMATIC, 0.0, 0.0, transposeSemis = 12.0)
        assertEquals(400.0, medianPitch(y), 6.0)
    }

    @Test fun reverbTailDecaysAndIsFinite() {
        val rv = Reverb(sr).apply { roomSize = 0.8f; damping = 0.5f }
        val out = FloatArray(2)
        var early = 0.0; var late = 0.0
        for (i in 0 until sr * 6) {
            rv.process(if (i == 0) 1f else 0f, out)
            assertTrue(out[0].isFinite() && out[1].isFinite())
            val e = out[0] * out[0].toDouble() + out[1] * out[1]
            if (i in sr / 10 until sr / 2) early += e
            if (i >= sr * 5) late += e
        }
        assertTrue("reverb produced no tail", early > 1e-6)
        assertTrue("reverb does not decay", late < early * 1e-3)
    }

    @Test fun resamplerKeepsFrequencyAndLength() {
        val inRate = 44100
        val x = FloatArray(inRate * 2) { (0.5 * sin(2 * PI * 1000.0 * it / inRate)).toFloat() }
        val rs = Resampler(inRate, sr, 1)
        val parts = ArrayList<FloatArray>()
        var i = 0
        while (i < x.size) { val n = minOf(3000, x.size - i); parts.add(rs.process(x.copyOfRange(i, i + n), n)); i += n }
        parts.add(rs.flush())
        val y = FloatArray(parts.sumOf { it.size }).also { var o = 0; for (p in parts) { p.copyInto(it, o); o += p.size } }
        assertEquals(sr * 2.0, y.size.toDouble(), 40.0)
        // count zero crossings in 1 s -> 2000 for 1 kHz
        var zc = 0
        for (k in sr / 2 + 1 until sr / 2 + sr) if ((y[k - 1] < 0) != (y[k] < 0)) zc++
        assertEquals(2000.0, zc.toDouble(), 3.0)
        assertEquals(0.5 / sqrt(2.0), rms(y, sr / 2, sr), 0.01)
    }

    @Test fun limiterNeverExceedsCeiling() {
        val lim = Limiter(sr, 0.97f)
        val io = FloatArray(2)
        for (i in 0 until sr) {
            val v = (1.8 * sin(2 * PI * 300 * i / sr)).toFloat()
            io[0] = v; io[1] = -v
            lim.process(io)
            assertTrue(abs(io[0]) <= 0.97f + 1e-6f && abs(io[1]) <= 0.97f + 1e-6f)
        }
    }

    @Test fun compressorReducesDynamicRange() {
        val loud = sine(440.0, 1.0, 0.9); val quiet = sine(440.0, 1.0, 0.09)
        val x = loud + quiet
        val y = Compressor.process(x, sr, -24.0, 4.0)
        val before = db(rms(x, sr / 2, sr) / rms(x, sr + sr / 2, 2 * sr))
        val after = db(rms(y, sr / 2, sr) / rms(y, sr + sr / 2, 2 * sr))
        assertTrue("range $before -> $after", after < before - 6)
    }

    @Test fun deEsserTamesSibilanceOnly() {
        val rnd = Random(3)
        val hiss = Biquad().highPass(sr, 6000.0)
        val s = FloatArray(sr) { hiss.process((rnd.nextGaussian() * 0.5).toFloat()) }
        val y = DeEsser.process(s, sr, 1.0)
        assertTrue(db(rms(y, sr / 4) / rms(s, sr / 4)) < -3)
        val tone = sine(300.0, 1.0, 0.5)
        val ty = DeEsser.process(tone, sr, 1.0)
        assertEquals(0.0, db(rms(ty, sr / 4) / rms(tone, sr / 4)), 0.5)
    }

    @Test fun vocalRemoverCancelsCentreKeepsSides() {
        val vr = VocalRemover(sr)
        val out = FloatArray(2)
        var centre = 0.0; var side = 0.0
        for (i in 0 until sr) {
            val c = (0.5 * sin(2 * PI * 1000 * i / sr)).toFloat()
            vr.process(c, c, 1f, out)
            if (i > sr / 2) centre += out[0] * out[0].toDouble()
        }
        vr.clear()
        for (i in 0 until sr) {
            val g = (0.5 * sin(2 * PI * 1000 * i / sr)).toFloat()
            vr.process(g, 0f, 1f, out)
            if (i > sr / 2) side += out[0] * out[0].toDouble()
        }
        assertTrue(db(sqrt(centre / side)) < -30)
    }

    @Test fun vocalRemoverKeepsCentredBassAndCymbals() {
        for ((hz, label) in listOf(60.0 to "bass", 12000.0 to "cymbal")) {
            val vr = VocalRemover(sr)
            val out = FloatArray(2)
            var e = 0.0; var ein = 0.0
            for (i in 0 until sr) {
                val c = (0.5 * sin(2 * PI * hz * i / sr)).toFloat()
                vr.process(c, c, 1f, out)
                if (i > sr / 2) { e += out[0] * out[0].toDouble(); ein += c * c.toDouble() }
            }
            assertTrue("$label lost ${db(sqrt(e / ein))} dB", db(sqrt(e / ein)) > -3)
        }
    }

    @Test fun fullVocalChainEveryPresetIsSafe() {
        val rnd = Random(11)
        val x = FloatArray(sr * 3) {
            val t = it.toDouble() / sr
            val env = if (t in 0.5..2.5) 1.0 else 0.0
            (env * (0.25 * sin(2 * PI * 231 * t) + 0.1 * sin(2 * PI * 462 * t)) + rnd.nextGaussian() * 0.01).toFloat()
        }
        for (preset in Presets.all) {
            var lastProgress = -1f
            val y = VocalChain.process(x, sr, preset.vocal) { p -> assertTrue("progress went backwards in ${preset.name}", p >= lastProgress - 1e-4f); lastProgress = p }
            assertEquals(x.size, y.size)
            assertFinite(y)
            assertTrue(Gain.peak(y) <= 0.8901f)
            assertTrue("${preset.name} silenced the voice", rms(y, sr, 2 * sr) > 0.05)
            assertEquals(1f, lastProgress, 1e-4f)
        }
    }

    @Test fun mixEngineAlignsVoiceWithOffset() {
        val voice = FloatArray(sr) ; voice[1000] = 1f
        val music = object : StereoSource {
            override val frames = sr.toLong()
            override fun read(start: Long, dst: FloatArray, count: Int) { java.util.Arrays.fill(dst, 0, count * 2, 0f) }
        }
        val eng = MixEngine(sr, voice, music, baseOffsetFrames = 400)
        eng.params = MixParams(reverbMix = 0f, echoMix = 0f, voiceDb = 0f, doubler = 0f)
        val out = FloatArray(sr * 2)
        eng.render(0, out, sr)
        var best = 0
        for (i in 0 until sr) if (abs(out[2 * i]) > abs(out[2 * best])) best = i
        // voice index = t + offset -> t = 1000 - 400, plus limiter look-ahead
        val la = (0.0015 * sr).toInt()
        assertEquals(600 + la, best)
        // manual offset moves it further
        val eng2 = MixEngine(sr, voice, music, 400)
        eng2.params = MixParams(reverbMix = 0f, echoMix = 0f, offsetMs = 10f)
        eng2.render(0, out, sr)
        best = 0
        for (i in 0 until sr) if (abs(out[2 * i]) > abs(out[2 * best])) best = i
        assertEquals(600 - 480 + la, best)
    }

    @Test fun mixEngineAllEffectsFinite() {
        val voice = saw(220.0, 2.0)
        val music = object : StereoSource {
            override val frames = sr * 3L
            override fun read(start: Long, dst: FloatArray, count: Int) {
                for (i in 0 until count) { val t = (start + i).toDouble() / sr; val v = (0.6 * sin(2 * PI * 110 * t)).toFloat(); dst[2 * i] = v; dst[2 * i + 1] = v * 0.8f }
            }
        }
        val eng = MixEngine(sr, voice, music, 0)
        eng.params = MixParams(reverbMix = 0.5f, echoMix = 0.5f, doubler = 1f, vocalRemoval = 1f, musicDb = 6f, voiceDb = 6f)
        val out = FloatArray(4096 * 2)
        var t = 0L
        while (t < eng.totalFrames) {
            eng.render(t, out, 4096)
            out.forEach { assertTrue(it.isFinite() && abs(it) <= 0.971f) }
            t += 4096
        }
    }

    @Test fun liveFxAndRingBuffer() {
        val fx = LiveVoiceFx(sr)
        val o = FloatArray(2)
        for (i in 0 until sr) { fx.process((0.5 * sin(2 * PI * 220 * i / sr)).toFloat(), o); assertTrue(o[0].isFinite()) }
        val ring = FloatRing(1024)
        ring.write(floatArrayOf(1f, 2f, 3f), 3)
        assertEquals(3, ring.available())
        assertEquals(1f, ring.read()); assertEquals(2f, ring.read()); assertEquals(3f, ring.read())
        assertEquals(0f, ring.read())
        ring.write(FloatArray(900) { it.toFloat() }, 900)
        assertTrue("latency bounded", ring.available() <= 512)
    }

    @Test fun wavRoundTrip() {
        val f = File.createTempFile("tune", ".wav")
        try {
            val x = FloatArray(2000) { (0.5 * sin(it / 10.0)).toFloat() }
            WavWriter(f, sr, 2).use { it.write(x) }
            assertEquals(44L + 4000L, f.length())
            val d = WavReader.read(f)
            assertEquals(sr, d.sampleRate); assertEquals(2, d.channels); assertEquals(2000, d.samples.size)
            for (i in x.indices) assertEquals(x[i], d.samples[i], 1e-4f)
        } finally { f.delete() }
    }

    @Test fun noiseGateClosesOnSilence() {
        val rnd = Random(5)
        val x = FloatArray(sr * 2) { if (it in sr / 2 until sr) (0.4 * sin(2 * PI * 200 * it / sr)).toFloat() else (rnd.nextGaussian() * 0.003).toFloat() }
        val y = NoiseGate.process(x, sr, -40.0)
        val closed = db(rms(y, (1.4 * sr).toInt(), 2 * sr) / rms(x, (1.4 * sr).toInt(), 2 * sr))
        assertTrue("gate attenuation $closed dB", closed < -15)
        assertEquals(0.0, db(rms(y, (0.6 * sr).toInt(), (0.9 * sr).toInt()) / rms(x, (0.6 * sr).toInt(), (0.9 * sr).toInt())), 0.5)
    }
}
