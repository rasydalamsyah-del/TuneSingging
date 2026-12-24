package com.tunesinging.app.dsp

/** Parameters of the offline voice processing chain. */
data class VocalParams(
    val lowCutHz: Float = 85f,
    val highCutHz: Float = 20000f,      // >= 18000 = off
    val noiseReduction: Float = 0.4f,   // 0..1
    val gateEnabled: Boolean = false,
    val gateThresholdDb: Float = -45f,
    val tuneEnabled: Boolean = false,
    val tuneKey: Int = 0,               // 0 = C .. 11 = B
    val tuneScale: ScaleType = ScaleType.MAJOR,
    val tuneStrength: Float = 0.6f,     // 0..1
    val tuneSpeedMs: Float = 60f,       // 0 = robotic
    val tuneRefCents: Float = 0f,       // song tuning relative to A=440 (from the key detector)
    val transpose: Float = 0f,          // semitones
    val warmthDb: Float = 1.5f,         // low shelf ~200 Hz
    val mudCutDb: Float = -2f,          // peaking ~350 Hz
    val presenceDb: Float = 1f,         // peaking ~3.5 kHz
    val airDb: Float = 2f,              // high shelf ~11 kHz
    val deEss: Float = 0.4f,            // 0..1
    val compression: Float = 0.4f,      // 0..1
    val saturation: Float = 0.1f        // 0..1
)

/** Parameters of the real-time mix stage (can be changed while listening). */
data class MixParams(
    val voiceDb: Float = 0f,
    val musicDb: Float = -4f,
    val reverbMix: Float = 0.18f,
    val reverbSize: Float = 0.55f,
    val reverbDamp: Float = 0.5f,
    val echoMix: Float = 0f,
    val echoMs: Float = 320f,
    val echoFeedback: Float = 0.3f,
    val offsetMs: Float = 0f,           // manual fine alignment of voice vs. music
    val vocalRemoval: Float = 0f,       // 0..1 karaoke filter on the music
    val doubler: Float = 0f             // 0..1 thickening (double tracking)
)

data class Preset(val name: String, val vocal: VocalParams, val mix: MixParams)

object Presets {
    /**
     * Tuned for Rudi's voice: low-mid male range (about B2-G3) with strong rumble below
     * 100 Hz, weak 3-5 kHz presence and room noise near -37 dB. Default key C major
     * ("Yang Lain Boleh Hilang Asal Kau Jangan"); a detected song key overrides it.
     */
    val suaraRudi = Preset(
        "Suara Rudi",
        VocalParams(
            lowCutHz = 100f, noiseReduction = 0.55f, gateEnabled = true, gateThresholdDb = -35f,
            tuneEnabled = true, tuneKey = 0, tuneScale = ScaleType.MAJOR, tuneStrength = 0.5f, tuneSpeedMs = 90f,
            warmthDb = 0f, mudCutDb = -2.5f, presenceDb = 3.5f, airDb = 2f, deEss = 0.45f, compression = 0.5f, saturation = 0.08f
        ),
        MixParams(reverbMix = 0.16f, reverbSize = 0.5f, reverbDamp = 0.55f)
    )

    val all = listOf(
        suaraRudi,
        Preset("Natural", VocalParams(), MixParams()),
        Preset(
            "Halus & Lembut",
            VocalParams(lowCutHz = 95f, noiseReduction = 0.55f, tuneEnabled = true, tuneStrength = 0.5f, tuneSpeedMs = 90f,
                warmthDb = 3f, mudCutDb = -2.5f, presenceDb = -1f, airDb = 2.5f, deEss = 0.65f, compression = 0.55f, saturation = 0.15f),
            MixParams(reverbMix = 0.26f, reverbSize = 0.65f, reverbDamp = 0.65f, musicDb = -5f)
        ),
        Preset(
            "Studio Bersih",
            VocalParams(lowCutHz = 100f, noiseReduction = 0.75f, gateEnabled = true, gateThresholdDb = -42f,
                warmthDb = 0.5f, mudCutDb = -3.5f, presenceDb = 2f, airDb = 3f, deEss = 0.5f, compression = 0.5f, saturation = 0.05f),
            MixParams(reverbMix = 0.1f, reverbSize = 0.4f)
        ),
        Preset(
            "Pop Modern",
            VocalParams(lowCutHz = 110f, noiseReduction = 0.6f, tuneEnabled = true, tuneStrength = 0.9f, tuneSpeedMs = 25f,
                warmthDb = 1f, mudCutDb = -3f, presenceDb = 3f, airDb = 4f, deEss = 0.55f, compression = 0.7f, saturation = 0.2f),
            MixParams(reverbMix = 0.2f, reverbSize = 0.5f, echoMix = 0.12f, echoMs = 280f, echoFeedback = 0.25f)
        ),
        Preset(
            "Aula Konser",
            VocalParams(lowCutHz = 90f, noiseReduction = 0.5f, tuneEnabled = true, tuneStrength = 0.4f, tuneSpeedMs = 110f,
                warmthDb = 2f, presenceDb = 1.5f, airDb = 2f, deEss = 0.45f, compression = 0.45f),
            MixParams(reverbMix = 0.38f, reverbSize = 0.88f, reverbDamp = 0.45f)
        ),
        Preset(
            "Auto-Tune Kuat",
            VocalParams(lowCutHz = 110f, noiseReduction = 0.6f, tuneEnabled = true, tuneStrength = 1f, tuneSpeedMs = 0f,
                presenceDb = 2.5f, airDb = 3.5f, deEss = 0.5f, compression = 0.75f, saturation = 0.2f),
            MixParams(reverbMix = 0.18f, reverbSize = 0.5f, echoMix = 0.1f)
        ),
        Preset(
            "Karaoke",
            VocalParams(lowCutHz = 100f, noiseReduction = 0.55f, tuneEnabled = true, tuneStrength = 0.55f, tuneSpeedMs = 70f,
                warmthDb = 2f, presenceDb = 1.5f, airDb = 2.5f, deEss = 0.5f, compression = 0.55f),
            MixParams(reverbMix = 0.28f, reverbSize = 0.7f, echoMix = 0.12f, echoMs = 360f, vocalRemoval = 1f, doubler = 0.25f)
        ),
        Preset(
            "Radio",
            VocalParams(lowCutHz = 280f, highCutHz = 4200f, noiseReduction = 0.6f, warmthDb = 0f, mudCutDb = 0f,
                presenceDb = 5f, airDb = 0f, deEss = 0.2f, compression = 0.9f, saturation = 0.5f),
            MixParams(reverbMix = 0.05f, reverbSize = 0.3f)
        ),
        Preset(
            "Suara Tebal",
            VocalParams(lowCutHz = 90f, noiseReduction = 0.5f, tuneEnabled = true, tuneStrength = 0.6f, tuneSpeedMs = 50f,
                warmthDb = 2.5f, presenceDb = 2f, airDb = 3f, deEss = 0.5f, compression = 0.6f, saturation = 0.15f),
            MixParams(reverbMix = 0.2f, reverbSize = 0.55f, doubler = 0.6f)
        )
    )
}

/** Offline processing chain applied to the raw recorded voice. */
object VocalChain {
    fun process(input: FloatArray, sr: Int, p: VocalParams, progress: (Float) -> Unit = {}): FloatArray {
        if (input.isEmpty()) return input
        val stage = { from: Float, to: Float -> { v: Float -> progress(from + (to - from) * v) } }
        // 1. Rumble / DC removal: 4th-order Butterworth high-pass.
        var x = input.copyOf()
        Biquad().highPass(sr, p.lowCutHz.toDouble(), 0.541).processInPlace(x)
        Biquad().highPass(sr, p.lowCutHz.toDouble(), 1.307).processInPlace(x)
        x = Gain.normalizePeak(x, 0.9f)
        progress(0.05f)
        // 2. Spectral noise reduction.
        x = NoiseReducer.process(x, p.noiseReduction, stage(0.05f, 0.35f))
        // 3. Gate.
        if (p.gateEnabled) x = NoiseGate.process(x, sr, p.gateThresholdDb.toDouble())
        progress(0.37f)
        // 4. Pitch correction.
        if (p.tuneEnabled || p.transpose != 0f) {
            x = PitchCorrector.process(
                x, sr, p.tuneKey, p.tuneScale,
                if (p.tuneEnabled) p.tuneStrength.toDouble() else 0.0,
                p.tuneSpeedMs.toDouble(), p.transpose.toDouble(), p.tuneRefCents.toDouble(), stage(0.37f, 0.85f)
            )
        }
        progress(0.85f)
        // 5. Tone shaping EQ.
        if (p.warmthDb != 0f) Biquad().lowShelf(sr, 200.0, p.warmthDb.toDouble()).processInPlace(x)
        if (p.mudCutDb != 0f) Biquad().peaking(sr, 350.0, 1.0, p.mudCutDb.toDouble()).processInPlace(x)
        if (p.presenceDb != 0f) Biquad().peaking(sr, 3500.0, 0.9, p.presenceDb.toDouble()).processInPlace(x)
        if (p.airDb != 0f) Biquad().highShelf(sr, 11000.0, p.airDb.toDouble()).processInPlace(x)
        if (p.highCutHz < 18000f) {
            Biquad().lowPass(sr, p.highCutHz.toDouble(), 0.541).processInPlace(x)
            Biquad().lowPass(sr, p.highCutHz.toDouble(), 1.307).processInPlace(x)
        }
        x = Gain.normalizePeak(x, 0.9f)
        progress(0.88f)
        // 6. De-esser.
        x = DeEsser.process(x, sr, p.deEss.toDouble())
        progress(0.92f)
        // 7. Compressor.
        if (p.compression > 0.001f) {
            val thr = -8.0 - 20.0 * p.compression
            val ratio = 1.5 + 4.5 * p.compression
            x = Compressor.process(x, sr, thr, ratio, makeupDb = 0.0)
        }
        // 8. Warmth saturation.
        x = Saturator.process(x, p.saturation.toDouble())
        progress(0.98f)
        // 9. Final safety limiter on the voice itself.
        x = Gain.normalizePeak(x, 0.89f)
        progress(1f)
        return x
    }
}
