package com.tunesinging.app.dsp

/** Random access source of stereo music frames (interleaved L/R floats in -1..1). */
interface StereoSource {
    val frames: Long
    /** Reads [count] frames starting at [start] into [dst] (interleaved). Frames outside the source are zero. */
    fun read(start: Long, dst: FloatArray, count: Int)
}

/**
 * Real-time mix stage: places the processed voice on top of the music, adds
 * reverb/echo, applies the karaoke filter and a final limiter.
 */
class MixEngine(
    private val sr: Int,
    private val voice: FloatArray?,
    private val music: StereoSource?,
    /** recorded voice frame that lines up with music frame 0 (measured latency). */
    private val baseOffsetFrames: Long
) {
    @Volatile var params = MixParams()
    /** Count-in ticks, only for the backing-track preview (never set for the mix or export). */
    var clicker: CueClicker? = null

    private val reverb = Reverb(sr)
    private val echo = Echo(sr)
    private val remover = VocalRemover(sr)
    private val limiter = Limiter(sr)
    private val doubler = Doubler(sr)
    private val tmp = FloatArray(2)
    private val tmp2 = FloatArray(2)
    private val io = FloatArray(2)
    private var musicBuf = FloatArray(0)

    val totalFrames: Long
        get() {
            val m = music?.frames ?: 0L
            val v = (voice?.size ?: 0).toLong() - voiceShift() + (sr * 2L)
            return maxOf(m, v, 0L)
        }

    private fun voiceShift(): Long = baseOffsetFrames + (params.offsetMs / 1000f * sr).toLong()

    fun reset() { reverb.clear(); echo.clear(); remover.clear(); limiter.clear(); doubler.clear() }

    /** Renders [count] frames starting at timeline frame [start] into interleaved [out]. */
    fun render(start: Long, out: FloatArray, count: Int) {
        val p = params
        reverb.roomSize = p.reverbSize; reverb.damping = p.reverbDamp
        echo.delayMs = p.echoMs; echo.feedback = p.echoFeedback
        val vg = dbToLin(p.voiceDb)
        val mg = dbToLin(p.musicDb)
        val shift = voiceShift()
        if (music != null) {
            if (musicBuf.size < count * 2) musicBuf = FloatArray(count * 2)
            music.read(start, musicBuf, count)
        }
        val dry = 1f - p.reverbMix * 0.5f
        for (i in 0 until count) {
            val t = start + i
            val vi = t + shift
            val v = if (voice != null && vi >= 0 && vi < voice.size) voice[vi.toInt()] * vg else 0f
            reverb.process(v, tmp)
            echo.process(v, tmp2)
            var l = v * dry + tmp[0] * p.reverbMix * 3f + tmp2[0] * p.echoMix
            var r = v * dry + tmp[1] * p.reverbMix * 3f + tmp2[1] * p.echoMix
            if (p.doubler > 0.001f) {
                doubler.process(v, tmp)
                l += tmp[0] * p.doubler * 0.7f; r += tmp[1] * p.doubler * 0.7f
            } else doubler.push(v)
            if (music != null) {
                var ml = musicBuf[2 * i]; var mr = musicBuf[2 * i + 1]
                if (p.vocalRemoval > 0.001f) { remover.process(ml, mr, p.vocalRemoval, io); ml = io[0]; mr = io[1] }
                l += ml * mg; r += mr * mg
            }
            io[0] = l; io[1] = r
            limiter.process(io)
            out[2 * i] = io[0]; out[2 * i + 1] = io[1]
        }
        clicker?.mix(start, out, count)
    }
}
