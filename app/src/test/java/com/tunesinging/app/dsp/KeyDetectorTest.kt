package com.tunesinging.app.dsp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.abs
import kotlin.math.sin

class KeyDetectorTest {
    private val sr = 48000

    /** Simple "song": chords made of harmonic tones, each lasting [beat] seconds, with a bass note. */
    private fun song(chords: List<IntArray>, beat: Double = 1.0, a4: Double = 440.0, repeats: Int = 3): StereoSource {
        val per = (beat * sr).toInt()
        val total = per * chords.size * repeats
        val data = FloatArray(total * 2)
        var t0 = 0
        repeat(repeats) {
            for (ch in chords) {
                for ((idx, midi) in ch.withIndex()) {
                    val hz = a4 * 2.0.pow((midi - 69) / 12.0)
                    val amp = if (idx == 0) 0.12 else 0.08
                    for (i in 0 until per) {
                        val env = minOf(1.0, i / 2000.0) * minOf(1.0, (per - i) / 2000.0)
                        var v = 0.0
                        for (h in 1..4) v += sin(2 * PI * hz * h * i / sr) / h
                        val s = (amp * env * v).toFloat()
                        data[2 * (t0 + i)] += s; data[2 * (t0 + i) + 1] += s
                    }
                }
                t0 += per
            }
        }
        return object : StereoSource {
            override val frames = total.toLong()
            override fun read(start: Long, dst: FloatArray, count: Int) {
                for (i in 0 until count) {
                    val f = start + i
                    if (f in 0 until frames) { dst[2 * i] = data[(2 * f).toInt()]; dst[2 * i + 1] = data[(2 * f + 1).toInt()] }
                    else { dst[2 * i] = 0f; dst[2 * i + 1] = 0f }
                }
            }
        }
    }

    // MIDI helpers: C4 = 60
    private val cMajorSong = listOf(
        intArrayOf(48, 60, 64, 67),   // C
        intArrayOf(53, 65, 69, 72),   // F
        intArrayOf(55, 67, 71, 74),   // G
        intArrayOf(48, 60, 64, 67),   // C
        intArrayOf(45, 57, 60, 64),   // Am
        intArrayOf(55, 67, 71, 74),   // G
        intArrayOf(48, 60, 64, 67)    // C
    )
    private val eMinorSong = listOf(
        intArrayOf(40, 52, 55, 59),   // Em
        intArrayOf(45, 57, 60, 64),   // Am
        intArrayOf(47, 59, 63, 66),   // B (harmonic minor V)
        intArrayOf(40, 52, 55, 59),   // Em
        intArrayOf(48, 60, 64, 67),   // C
        intArrayOf(47, 59, 63, 66),   // B
        intArrayOf(40, 52, 55, 59)    // Em
    )

    @Test fun detectsCMajor() {
        val k = KeyDetector.analyze(song(cMajorSong), sr)
        assertEquals("got ${k.name}", 0, k.tonic)
        assertEquals(false, k.minor)
        assertEquals(0.0, k.tuningCents.toDouble(), 6.0)
    }

    /** Chords of "Yang Lain Boleh Hilang Asal Kau Jangan" (C, F, Am, G, Dm) as listed on chord sites. */
    @Test fun detectsUsersSongKeyCMajor() {
        val prog = listOf(
            intArrayOf(48, 60, 64, 67), intArrayOf(53, 65, 69, 72), intArrayOf(45, 57, 60, 64),
            intArrayOf(55, 67, 71, 74), intArrayOf(50, 62, 65, 69), intArrayOf(55, 67, 71, 74),
            intArrayOf(48, 60, 64, 67)
        )
        val k = KeyDetector.analyze(song(prog), sr)
        assertEquals("got ${k.name}", 0, k.tonic)
        assertEquals(false, k.minor)
    }

    @Test fun lowMaleVoiceOctaveBelowIsJudgedByPitchClass() {
        // C major song; singer an octave below a female line, 13 cents sharp, singing C3 E3 G3
        val k = KeyDetector.analyze(song(cMajorSong), sr)
        val notes = doubleArrayOf(48.13, 52.13, 55.13)
        val x = FloatArray(sr * 3) { i ->
            val hz = 440.0 * 2.0.pow((notes[i / sr] - 69) / 12)
            (0.3 * sin(2 * PI * hz * i / sr)).toFloat()
        }
        val r = PitchAnalyzer.analyze(x, sr, 0, ScaleType.MAJOR, k.tuningCents, k, 0)!!
        assertTrue("in tune ${r.inTunePercent}", r.inTunePercent > 90f)
        assertEquals(13.0, r.meanAbsCents.toDouble(), 5.0)
    }

    @Test fun detectsEMinor() {
        val k = KeyDetector.analyze(song(eMinorSong), sr)
        assertEquals("got ${k.name}", 4, k.tonic)
        assertEquals(true, k.minor)
        assertEquals(ScaleType.MINOR, k.scale)
    }

    @Test fun detectsTransposedKeyAndDetunedReference() {
        // C major progression played 2 semitones up (D major) on an instrument tuned to A = 446 Hz (+23.5 cents)
        val dMajor = cMajorSong.map { c -> IntArray(c.size) { c[it] + 2 } }
        val k = KeyDetector.analyze(song(dMajor, a4 = 446.0), sr)
        assertEquals("got ${k.name}", 2, k.tonic)
        assertEquals(false, k.minor)
        assertEquals(23.5, k.tuningCents.toDouble(), 6.0)
        assertTrue(k.chromaFrames > 10)
    }

    @Test fun strongNotesFollowTheChords() {
        val k = KeyDetector.analyze(song(cMajorSong), sr)
        // second chord (F major: F A C) sits between 1 s and 2 s
        val notes = k.strongNotes((1.5 * sr).toLong()).toSet()
        assertTrue("strong notes $notes", notes.containsAll(setOf(5, 9)) || notes.containsAll(setOf(5, 0)))
    }

    @Test fun autoTuneFollowsSongTuning() {
        // song tuned +30 cents; singer at 225 Hz should be pulled to A3 of the song (220 Hz * 2^(30/1200) = 223.9 Hz)
        val x = FloatArray(sr * 2) { val ph = (225.0 * it / sr) % 1.0; (0.4 * (2 * ph - 1)).toFloat() }
        val y = PitchCorrector.process(x, sr, 0, ScaleType.MAJOR, 1.0, 0.0, refCents = 30.0)
        val f0 = PitchDetector.track(y, sr).filter { it > 0f }.sorted()
        assertEquals(223.85, f0[f0.size / 2].toDouble(), 2.0)
    }

    @Test fun pitchReportMeasuresAccuracyAndMatch() {
        val k = KeyDetector.analyze(song(cMajorSong), sr)
        // singer holds E4 (in key, part of C chord) for 1 s, then sings 25+ cents flat for 1 s
        val e4 = 329.63
        val x = FloatArray(sr * 2) { i ->
            val hz = if (i < sr) e4 else e4 * 2.0.pow(-0.4 / 12)
            (0.3 * sin(2 * PI * hz * i / sr)).toFloat()
        }
        val r = PitchAnalyzer.analyze(x, sr, k.tonic, k.scale, k.tuningCents, k, 0)
        assertNotNull(r)
        r!!
        assertEquals(64, r.commonMidi)
        assertTrue("in tune ${r.inTunePercent}", r.inTunePercent in 35f..65f)
        assertTrue("mean cents ${r.meanAbsCents}", r.meanAbsCents in 12f..30f)
        // first second matches the C chord (E is a chord tone); second second is over F chord (E not in it)
        assertTrue("match ${r.matchSongPercent}", r.matchSongPercent in 30f..70f)
        assertEquals("E4", PitchAnalyzer.noteName(64))
    }

    @Test fun suaraRudiPresetIsFirstAndShapedForTheVoice() {
        val p = Presets.all.first()
        assertEquals("Suara Rudi", p.name)
        assertEquals(100f, p.vocal.lowCutHz)
        assertTrue(p.vocal.gateEnabled && p.vocal.gateThresholdDb == -35f)
        assertTrue(p.vocal.presenceDb > 2f)
        assertEquals(0, p.vocal.tuneKey); assertEquals(ScaleType.MAJOR, p.vocal.tuneScale)
        assertTrue("natural, not robotic", p.vocal.tuneStrength <= 0.6f && p.vocal.tuneSpeedMs >= 60f)
    }
}

class MelodyAndSeparatorTest {
    private val sr = 48000

    private fun melody(notes: List<Double>, secEach: Double, octave: Int = 0, cents: Double = 0.0): FloatArray {
        val per = (secEach * sr).toInt()
        val x = FloatArray(per * notes.size)
        var ph = 0.0
        for ((n, m) in notes.withIndex()) {
            val hz = 440.0 * Math.pow(2.0, (m + 12 * octave + cents / 100 - 69) / 12)
            for (i in 0 until per) { ph += hz / sr; x[n * per + i] = (0.3 * Math.sin(2 * Math.PI * ph)).toFloat() }
        }
        return x
    }

    @Test fun melodyCompareFindsWrongNoteAnOctaveLower() {
        val ref = melody(listOf(64.0, 67.0, 69.0, 67.0, 64.0), 0.5)          // female line E4 G4 A4 G4 E4
        val sung = melody(listOf(64.0, 67.0, 70.0, 67.0, 64.0), 0.5, -1)     // male, octave lower, 3rd note a semitone sharp
        val delay = 2400L                                                      // take recorded 50 ms late
        val take = FloatArray(sung.size + delay.toInt()).also { sung.copyInto(it, delay.toInt()) }
        val r = MelodyCompare.compare(take, ref, sr, delay)
        assertEquals(5, r.notes.size)
        val miss = r.misses()
        assertEquals(1, miss.size)
        assertEquals(69, miss[0].refMidi)
        assertEquals(100.0, miss[0].cents!!.toDouble(), 15.0)
        assertEquals(80.0, r.withinHalfSemitonePct.toDouble(), 0.1)
    }

    @Test fun spleeterPipelineReconstructsWhenModelSaysNoVocals() {
        val n = 44100 * 3
        val x = FloatArray(n * 2) { val t = it / 2 / 44100.0; (0.4 * Math.sin(2 * Math.PI * (if (it % 2 == 0) 330.0 else 550.0) * t)).toFloat() }
        val model = object : StemModel {
            override fun run(mag: FloatArray) = FloatArray(mag.size) to mag.copyOf() // all accompaniment
        }
        val out = ArrayList<Float>()
        SpleeterSeparator(model).separate(n.toLong(), { start, dst, count ->
            for (i in 0 until count) {
                val f = start + i
                if (f in 0 until n) { dst[2 * i] = x[(2 * f).toInt()]; dst[2 * i + 1] = x[(2 * f + 1).toInt()] } else { dst[2 * i] = 0f; dst[2 * i + 1] = 0f }
            }
        }, { buf, c -> for (i in 0 until c * 2) out.add(buf[i]) })
        assertEquals(n * 2, out.size)
        var err = 0.0
        for (i in x.indices) err = maxOf(err, abs(out[i] - x[i]).toDouble())
        assertTrue("max error $err", err < 1e-3)
    }

    @Test fun spleeterPipelineRemovesWhatModelCallsVocals() {
        val n = 44100 * 2
        val x = FloatArray(n * 2) { (0.3 * Math.sin(2 * Math.PI * 440.0 * (it / 2) / 44100.0)).toFloat() }
        val model = object : StemModel {
            override fun run(mag: FloatArray) = mag.copyOf() to FloatArray(mag.size) // all vocals
        }
        var e = 0.0
        SpleeterSeparator(model).separate(n.toLong(), { start, dst, count ->
            for (i in 0 until count) { val f = start + i; val v = if (f in 0 until n) x[(2 * f).toInt()] else 0f; dst[2 * i] = v; dst[2 * i + 1] = v }
        }, { buf, c -> for (i in 0 until c * 2) e += buf[i] * buf[i].toDouble() })
        assertTrue("energy left $e", e / n < 1e-6)
    }
}

/** LRC parsing, with made-up lyrics only. */
class LrcTest {
    private val sample = """
        [ti:Lagu Contoh]
        [ar:Penyanyi Contoh]
        [offset:+200]
        [00:05.20]Baris pertama
        [00:09.5]Baris kedua
        [00:15.123][01:02.00]Reff yang diulang
        tanpa waktu
        [00:20]Baris keempat
    """.trimIndent()

    @Test fun parsesStampsRepeatsAndOffset() {
        val l = Lrc.parse(sample)
        assertTrue(l.synced)
        assertEquals(listOf(5000L, 9300L, 14923L, 19800L, 61800L), l.lines.map { it.timeMs })
        assertEquals("Reff yang diulang", l.lines[2].text)
        assertEquals("Reff yang diulang", l.lines[4].text)
    }

    @Test fun findsCurrentLine() {
        val l = Lrc.parse(sample)
        assertEquals(-1, l.indexAt(1000))
        assertEquals(0, l.indexAt(5000))
        assertEquals(1, l.indexAt(12000))
        assertEquals(3, l.indexAt(30000))
        assertEquals(4, l.indexAt(200000))
    }

    @Test fun plainLyricsAreUnsynced() {
        val l = Lrc.parse("Satu\n\nDua\nTiga")
        assertEquals(false, l.synced)
        assertEquals(3, l.lines.size)
        assertEquals(-1, l.indexAt(5000))
    }

    @Test fun guessesTitleAndArtistFromFileName() {
        assertEquals("Judul Lagu" to "Penyanyi", Lrc.guessTitleArtist("Penyanyi - Judul Lagu (Lirik Lagu).mp3"))
        assertEquals("Judul Lagu" to "Penyanyi", Lrc.guessTitleArtist("Penyanyi_-_Judul_Lagu_Karaoke.mp3".replace("_-_", " - ")))
        assertEquals("Lagu Saja" to "", Lrc.guessTitleArtist("Lagu Saja.m4a"))
    }
}

class CueTest {
    private val lrc = Lrc.parse("[00:10.00]Satu\n[00:13.00]Dua\n[00:16.00]Tiga\n[00:40.00]Empat\n[00:43.00]Lima")

    @Test fun cueLinesAreFirstAndAfterPauses() {
        assertEquals(listOf(0, 3), lrc.cueLines())
    }

    @Test fun countInRunsThreeSecondsBeforeCueLines() {
        assertEquals(null, lrc.cueAt(5000))
        assertEquals(LyricCue(0, 2500), lrc.cueAt(7500))
        assertEquals(null, lrc.cueAt(11000))           // inside the phrase
        assertEquals(null, lrc.cueAt(12500))           // next line follows closely, no cue
        assertEquals(LyricCue(3, 1000), lrc.cueAt(39000))
        assertEquals(null, lrc.cueAt(40000))
    }

    @Test fun clickerTicksOnlyBeforeCues() {
        val sr = 48000
        val c = CueClicker(sr).apply { cues = longArrayOf(10L * sr); enabled = true }
        val buf = FloatArray(sr * 12 * 2)
        // render in odd-sized blocks like the audio thread does
        var pos = 0L
        val block = FloatArray(777 * 2)
        while (pos < sr * 12L) {
            java.util.Arrays.fill(block, 0f)
            val n = minOf(777L, sr * 12L - pos).toInt()
            c.mix(pos, block, n)
            System.arraycopy(block, 0, buf, (pos * 2).toInt(), n * 2)
            pos += n
        }
        fun energy(fromSec: Double, toSec: Double): Double {
            var e = 0.0
            for (i in (fromSec * sr).toInt() until (toSec * sr).toInt()) e += buf[2 * i] * buf[2 * i].toDouble()
            return e
        }
        assertTrue(energy(7.0, 7.05) > 1.0)    // tick 3
        assertTrue(energy(8.0, 8.05) > 1.0)    // tick 2
        assertTrue(energy(9.0, 9.05) > 1.0)    // tick 1
        assertEquals(0.0, energy(0.0, 6.9), 0.0)
        assertEquals(0.0, energy(9.1, 12.0), 0.0)
        c.enabled = false
        java.util.Arrays.fill(block, 0f); c.mix(7L * sr, block, 777)
        assertTrue(block.all { it == 0f })
    }
}

/** Count-in placement on realistic, made-up LRC timings. */
class CueRealisticTest {
    private fun lrc(vararg t: Pair<Double, String>) =
        Lrc.parse(t.joinToString("\n") { (sec, txt) -> "[%02d:%05.2f]%s".format((sec / 60).toInt(), sec % 60, txt) })

    @Test fun slowBalladCuesOnlySectionStarts() {
        // slow song: lines about 7-8 s apart, interlude of 22 s, chorus after a 13 s breath
        val l = lrc(
            18.0 to "verse satu a", 25.5 to "verse satu b", 33.0 to "verse satu c", 40.2 to "verse satu d",
            53.5 to "reff a", 61.0 to "reff b", 68.4 to "reff c", 76.0 to "reff d",
            98.0 to "verse dua a", 105.4 to "verse dua b", 113.0 to "verse dua c", 120.5 to "verse dua d",
            133.8 to "reff a", 141.2 to "reff b", 148.9 to "reff c", 156.3 to "reff d"
        )
        assertEquals(listOf(0, 4, 8, 12), l.cueLines())
        // no count-in in the middle of a verse
        assertEquals(null, l.cueAt(30_500))
        assertEquals(LyricCue(4, 2500), l.cueAt(51_000))
        assertEquals(LyricCue(8, 1000), l.cueAt(97_000))
    }

    @Test fun fastSongCuesAfterShortInstrumental() {
        val l = lrc(5.0 to "a", 8.0 to "b", 11.0 to "c", 14.0 to "d", 24.0 to "e", 27.0 to "f", 30.0 to "g")
        assertEquals(listOf(0, 4), l.cueLines())
    }

    @Test fun emptyLrcLinesMarkInstrumentalBreaks() {
        val l = lrc(10.0 to "a", 17.0 to "b", 24.0 to "c", 30.0 to "", 34.0 to "d", 41.0 to "e")
        assertEquals(listOf(0, 4), l.cueLines())
        assertEquals(LyricCue(4, 2000), l.cueAt(32_000))
    }

    @Test fun everyLineEvenlySpacedGetsOnlyTheFirstCue() {
        val l = lrc(*Array(20) { (10.0 + it * 7.5) to "baris $it" })
        assertEquals(listOf(0), l.cueLines())
    }
}
