package com.tunesinging.app.dsp

import kotlin.math.abs
import kotlin.math.roundToInt

/** One note of the original singer and how the user sang it (octave ignored). */
data class NoteDiff(val timeSec: Float, val durSec: Float, val refMidi: Int, val sungMidi: Float?, val cents: Float?)

data class MelodyReport(val notes: List<NoteDiff>, val withinHalfSemitonePct: Float, val sungPct: Float) {
    /** Notes where the user was more than [cents] away from the original singer, biggest first. */
    fun misses(cents: Float = 60f, max: Int = 8) =
        notes.filter { it.cents != null && abs(it.cents) > cents }.sortedByDescending { abs(it.cents!!) }.take(max).sortedBy { it.timeSec }
}

/**
 * Compares the user's take with the original singer's vocal (from the AI
 * separation), note by note. Both are already on the music's timeline, so the
 * comparison is time-aligned; octaves are ignored because a man singing a
 * woman's song an octave lower is singing the right notes.
 */
object MelodyCompare {
    fun compare(
        take: FloatArray, refVocal: FloatArray, sr: Int,
        /** take sample index that lines up with music sample 0 */
        takeShift: Long,
        progress: (Float) -> Unit = {}
    ): MelodyReport {
        val hop = PitchDetector.HOP
        val fr = PitchDetector.track(refVocal, sr, minHz = 70.0, maxHz = 1100.0) { progress(it * 0.5f) }
        val ft = PitchDetector.track(take, sr, minHz = 70.0, maxHz = 1100.0) { progress(0.5f + it * 0.5f) }
        val shiftFrames = (takeShift / hop).toInt()
        // segment the reference into notes: runs of frames that stay within 0.6 semitone of the run's start
        val notes = ArrayList<NoteDiff>()
        var i = 0
        val minFrames = (0.18 * sr / hop).toInt().coerceAtLeast(3)
        while (i < fr.size) {
            if (fr[i] <= 0f) { i++; continue }
            val m0 = MusicScale.hzToMidi(fr[i].toDouble())
            var j = i + 1
            while (j < fr.size && fr[j] > 0f && abs(MusicScale.hzToMidi(fr[j].toDouble()) - m0) < 0.6) j++
            if (j - i >= minFrames) {
                val refMidi = (i until j).map { MusicScale.hzToMidi(fr[it].toDouble()) }.sorted()[(j - i) / 2]
                val sung = (i until j).mapNotNull { k ->
                    val t = k + shiftFrames
                    if (t in ft.indices && ft[t] > 0f) MusicScale.hzToMidi(ft[t].toDouble()) else null
                }
                val (sungMidi, cents) = if (sung.size >= (j - i) / 3) {
                    val s = sung.sorted()[sung.size / 2]
                    var d = (s - refMidi) % 12.0
                    if (d > 6) d -= 12.0
                    if (d < -6) d += 12.0
                    s.toFloat() to (d * 100).toFloat()
                } else null to null
                notes.add(NoteDiff(i * hop.toFloat() / sr, (j - i) * hop.toFloat() / sr, refMidi.roundToInt(), sungMidi, cents))
            }
            i = j
        }
        val sungNotes = notes.filter { it.cents != null }
        val within = if (sungNotes.isEmpty()) 0f else sungNotes.count { abs(it.cents!!) <= 50f } * 100f / sungNotes.size
        return MelodyReport(notes, within, if (notes.isEmpty()) 0f else sungNotes.size * 100f / notes.size)
    }
}
