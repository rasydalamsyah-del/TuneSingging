package com.tunesinging.app

import android.Manifest
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import com.tunesinging.app.audio.AiKaraoke
import com.tunesinging.app.audio.AudioDecoder
import com.tunesinging.app.audio.ExportFormat
import com.tunesinging.app.audio.LyricsClient
import com.tunesinging.app.audio.Exporter
import com.tunesinging.app.audio.MixPlayer
import com.tunesinging.app.audio.PcmFileSource
import com.tunesinging.app.audio.RecordingSession
import com.tunesinging.app.audio.SAMPLE_RATE
import com.tunesinging.app.dsp.CueClicker
import com.tunesinging.app.dsp.KeyDetector
import com.tunesinging.app.dsp.MixEngine
import com.tunesinging.app.dsp.MixParams
import com.tunesinging.app.dsp.Presets
import com.tunesinging.app.dsp.VocalChain
import com.tunesinging.app.dsp.WavWriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt

/** Runs on a real Android (emulator) device in CI: exercises MediaCodec, AudioTrack, AudioRecord and MediaStore. */
@RunWith(AndroidJUnit4::class)
class DeviceAudioTest {
    @get:Rule val mic: GrantPermissionRule = GrantPermissionRule.grant(Manifest.permission.RECORD_AUDIO)

    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext
    private val dir = File(ctx.cacheDir, "devtest").apply { mkdirs() }

    private fun makeSongWav(rate: Int, seconds: Double, hz: Double): File {
        val f = File(dir, "song_$rate.wav")
        val n = (rate * seconds).toInt()
        val x = FloatArray(n * 2)
        for (i in 0 until n) {
            val v = (0.5 * sin(2 * PI * hz * i / rate)).toFloat()
            x[2 * i] = v; x[2 * i + 1] = v * 0.5f
        }
        WavWriter(f, rate, 2).use { it.write(x) }
        return f
    }

    private fun zeroCrossingsPerSecond(src: PcmFileSource, fromFrame: Long): Int {
        val buf = FloatArray(SAMPLE_RATE * 2)
        src.read(fromFrame, buf, SAMPLE_RATE)
        var zc = 0
        for (i in 1 until SAMPLE_RATE) if ((buf[2 * (i - 1)] < 0) != (buf[2 * i] < 0)) zc++
        return zc
    }

    @Test fun decodeWavWithResampling() {
        val wav = makeSongWav(44100, 3.0, 440.0)
        val out = File(dir, "dec.pcm")
        val r = AudioDecoder.decodeToStereoPcm(ctx, Uri.fromFile(wav), out)
        assertEquals(3.0 * SAMPLE_RATE, r.frames.toDouble(), SAMPLE_RATE * 0.05)
        PcmFileSource(out).use { assertEquals(880.0, zeroCrossingsPerSecond(it, SAMPLE_RATE / 2L).toDouble(), 4.0) }
    }

    @Test fun importedSongKeyIsDetected() {
        // C, F, Am, G, Dm, G, C, encoded to AAC and decoded back like a real imported song
        val chords = listOf(intArrayOf(48, 60, 64, 67), intArrayOf(53, 65, 69, 72), intArrayOf(45, 57, 60, 64),
            intArrayOf(55, 67, 71, 74), intArrayOf(50, 62, 65, 69), intArrayOf(55, 67, 71, 74), intArrayOf(48, 60, 64, 67))
        val rate = 44100
        val per = rate
        val x = FloatArray(per * chords.size * 2 * 2)
        for (rep in 0 until 2) for ((ci, ch) in chords.withIndex()) for (midi in ch) {
            val hz = 440.0 * Math.pow(2.0, (midi - 69) / 12.0)
            val base = (rep * chords.size + ci) * per
            for (i in 0 until per) {
                var v = 0.0
                for (h in 1..4) v += sin(2 * PI * hz * h * i / rate) / h
                val s = (0.06 * v * minOf(1.0, i / 2000.0)).toFloat()
                x[2 * (base + i)] += s; x[2 * (base + i) + 1] += s
            }
        }
        val wav = File(dir, "chords.wav")
        WavWriter(wav, rate, 2).use { it.write(x) }
        val pcm = File(dir, "chords.pcm")
        AudioDecoder.decodeToStereoPcm(ctx, Uri.fromFile(wav), pcm)
        val k = PcmFileSource(pcm).use { KeyDetector.analyze(it, SAMPLE_RATE) }
        Log.i("TuneSingingTest", "detected key ${k.name}, tuning ${k.tuningCents} cents, confidence ${k.confidence}")
        assertEquals(0, k.tonic)
        assertEquals(false, k.minor)
    }

    @Test fun aiKaraokeDownloadsModelAndSeparates() {
        AiKaraoke.ensureModel(ctx) {}
        assertTrue(AiKaraoke.isModelReady(ctx))
        val song = makeSongWav(44100, 8.0, 330.0)
        val pcm = File(dir, "ai_in.pcm")
        val r = AudioDecoder.decodeToStereoPcm(ctx, Uri.fromFile(song), pcm)
        val acc = File(dir, "ai_acc.pcm"); val voc = File(dir, "ai_voc.pcm")
        val t0 = System.nanoTime()
        AiKaraoke.separate(ctx, pcm, acc, voc) {}
        val sec = (System.nanoTime() - t0) / 1e9
        Log.i("TuneSingingTest", "AI separation of 8 s took $sec s")
        assertEquals(r.frames.toDouble(), (acc.length() / 4).toDouble(), SAMPLE_RATE * 0.02)
        assertEquals(r.frames.toDouble(), (voc.length() / 4).toDouble(), SAMPLE_RATE * 0.02)
        PcmFileSource(acc).use { src ->
            val buf = FloatArray(SAMPLE_RATE * 2)
            src.read(SAMPLE_RATE * 2L, buf, SAMPLE_RATE)
            assertTrue(buf.all { it.isFinite() })
        }
    }

    @Test fun lyricsJsonParsing() {
        val json = """[{"id":1,"trackName":"Lagu Contoh","artistName":"Penyanyi","albumName":null,"duration":201.5,
            "instrumental":false,"plainLyrics":"Satu\nDua","syncedLyrics":"[00:01.00]Satu\n[00:03.50]Dua"}]"""
        val hits = LyricsClient.parse(json)
        assertEquals(1, hits.size)
        assertTrue(hits[0].hasSynced)
        val l = hits[0].toLyrics()!!
        assertTrue(l.synced)
        assertEquals(listOf(1000L, 3500L), l.lines.map { it.timeMs })
        assertEquals(201, hits[0].durationSec)
    }

    @Test fun lyricsSearchOnLrclib() {
        // live request to lrclib.net; only counts are logged, no lyric text is printed or stored
        val hits = LyricsClient.search("Yang Lain Boleh Hilang Asal Kau Jangan", "Mitty Zasia")
        val synced = hits.count { it.hasSynced }
        val first = hits.firstOrNull()?.toLyrics()
        Log.i("TuneSingingTest", "LRCLIB: ${hits.size} results, $synced synced, first has ${first?.lines?.size ?: 0} lines (synced=${first?.synced})")
        if (hits.isNotEmpty()) assertTrue(first != null && first.lines.isNotEmpty())
        val synced = hits.firstOrNull { it.hasSynced }?.toLyrics()
        if (synced != null) {
            val gaps = synced.lines.zipWithNext { a, b -> (b.timeMs - a.timeMs) / 100 / 10.0 }
            val cues = synced.cueLines()
            Log.i("TuneSingingTest", "LRCLIB synced: ${synced.lines.size} lines, gaps s=$gaps, count-in before lines $cues")
            // count-ins only at section starts, never on most lines
            assertTrue("too many count-ins: ${cues.size} of ${synced.lines.size}", cues.size <= maxOf(2, synced.lines.size / 4))
        }
    }

    @Test fun encodeM4aAndDecodeBack() {
        val wav = makeSongWav(SAMPLE_RATE, 4.0, 330.0)
        val m4a = File(dir, "enc.m4a")
        Exporter.encodeM4a(wav, m4a) {}
        assertTrue("m4a too small: ${m4a.length()}", m4a.length() > 20_000)
        val pcm = File(dir, "enc_back.pcm")
        val r = AudioDecoder.decodeToStereoPcm(ctx, Uri.fromFile(m4a), pcm)
        assertEquals(4.0 * SAMPLE_RATE, r.frames.toDouble(), SAMPLE_RATE * 0.1)
        PcmFileSource(pcm).use { assertEquals(660.0, zeroCrossingsPerSecond(it, SAMPLE_RATE.toLong()).toDouble(), 6.0) }
    }

    @Test fun fullChainSpeedOnDevice() {
        val x = FloatArray(SAMPLE_RATE * 20) { (0.3 * sin(2 * PI * 233.0 * it / SAMPLE_RATE)).toFloat() }
        val p = Presets.all.first { it.name == "Pop Modern" }.vocal
        val t0 = System.nanoTime()
        val y = VocalChain.process(x, SAMPLE_RATE, p)
        val sec = (System.nanoTime() - t0) / 1e9
        Log.i("TuneSingingTest", "20 s of vocal processed in $sec s")
        assertEquals(x.size, y.size)
        assertTrue("processing too slow: $sec s", sec < 60)
    }

    @Test fun recordWithBackingMusicAndMonitor() {
        val song = makeSongWav(SAMPLE_RATE, 5.0, 220.0)
        val pcm = File(dir, "rec_music.pcm")
        AudioDecoder.decodeToStereoPcm(ctx, Uri.fromFile(song), pcm)
        val s = RecordingSession(ctx, pcm, { MixParams(vocalRemoval = 0.5f) }, monitor = true, monitorLevel = { 0.8f }, rawMic = true)
        s.start()
        Thread.sleep(2500)
        val take = s.stop()
        assertNotNull("no take recorded", take)
        val secs = take!!.voice.size.toDouble() / SAMPLE_RATE
        Log.i("TuneSingingTest", "recorded $secs s, latency ${take.latencyFrames} frames measured=${take.latencyMeasured}")
        assertTrue("recorded length $secs", secs in 1.5..4.0)
        assertTrue(take.latencyFrames in 0..SAMPLE_RATE * 2L)
    }

    @Test fun backingPreviewWithCountInWhileRecordingDoesNotClash() {
        val song = makeSongWav(SAMPLE_RATE, 6.0, 262.0)
        val pcm = File(dir, "preview_music.pcm")
        AudioDecoder.decodeToStereoPcm(ctx, Uri.fromFile(song), pcm)
        val clicker = CueClicker(SAMPLE_RATE).apply { cues = longArrayOf(4L * SAMPLE_RATE); enabled = true }
        val src = PcmFileSource(pcm)
        val engine = MixEngine(SAMPLE_RATE, null, src, 0).apply { this.clicker = clicker }
        val preview = MixPlayer(engine) { src.close() }
        preview.play()
        Thread.sleep(1200)
        val previewPos = preview.position.value
        // worst case: the recorder starts while the preview is still playing (the app pauses it first)
        val rec = RecordingSession(ctx, pcm, { MixParams() }, monitor = false, monitorLevel = { 0f }, rawMic = false, clicker = clicker)
        rec.start()
        Thread.sleep(1500)
        val take = rec.stop()
        preview.pause()
        preview.release()
        Log.i("TuneSingingTest", "preview at $previewPos frames, take ${take?.voice?.size} samples")
        assertTrue("preview did not play", previewPos > SAMPLE_RATE / 2)
        assertNotNull(take)
        assertTrue(take!!.voice.size > SAMPLE_RATE)
    }

    @Test fun previewPlayerAdvances() {
        val voice = FloatArray(SAMPLE_RATE * 3) { (0.3 * sin(2 * PI * 200.0 * it / SAMPLE_RATE)).toFloat() }
        val engine = MixEngine(SAMPLE_RATE, voice, null, 0).apply { params = MixParams(reverbMix = 0.3f, doubler = 0.5f) }
        val p = MixPlayer(engine)
        p.play()
        Thread.sleep(1500)
        val pos = p.position.value
        p.release()
        Log.i("TuneSingingTest", "player position after 1.5 s: $pos")
        assertTrue("player did not advance: $pos", pos > SAMPLE_RATE / 2)
    }

    @Test fun exportAndPublishToMusicFolder() {
        val voice = FloatArray(SAMPLE_RATE * 2) { (0.3 * sin(2 * PI * 300.0 * it / SAMPLE_RATE)).toFloat() }
        val engine = MixEngine(SAMPLE_RATE, voice, null, 0)
        val wav = File(dir, "TuneSinging_devtest.wav")
        Exporter.renderWav(engine, wav) {}
        assertEquals(44L + engine.totalFrames * 4, wav.length())
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val uri = Exporter.publish(ctx, wav, ExportFormat.WAV)
            assertNotNull("MediaStore insert failed", uri)
            ctx.contentResolver.delete(uri!!, null, null)
        }
        val rms = sqrt(voice.sumOf { it * it.toDouble() } / voice.size)
        assertTrue(rms > 0.1)
    }
}
