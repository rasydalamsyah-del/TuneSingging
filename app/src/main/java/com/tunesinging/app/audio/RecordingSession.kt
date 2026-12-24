package com.tunesinging.app.audio

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTimestamp
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Process
import androidx.core.content.ContextCompat
import com.tunesinging.app.dsp.FloatRing
import com.tunesinging.app.dsp.LiveVoiceFx
import com.tunesinging.app.dsp.MixParams
import com.tunesinging.app.dsp.VocalRemover
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.pow

/**
 * Records the microphone while the backing music plays in the headphones.
 *
 * The latency between "what the singer hears" and "what the mic captures" is
 * measured with AudioTrack/AudioRecord hardware timestamps so the voice can be
 * placed exactly on the beat afterwards.
 */
class RecordingSession(
    private val context: Context,
    private val musicFile: File?,
    private val mixParams: () -> MixParams,
    private val monitor: Boolean,
    private val monitorLevel: () -> Float,
    private val rawMic: Boolean,
    /** Optional count-in ticks mixed into the headphone signal only. */
    private val clicker: com.tunesinging.app.dsp.CueClicker? = null
) {
    data class Take(val voice: FloatArray, val latencyFrames: Long, val latencyMeasured: Boolean)

    private val _level = MutableStateFlow(0f)
    val level: StateFlow<Float> = _level
    private val _elapsedMs = MutableStateFlow(0L)
    val elapsedMs: StateFlow<Long> = _elapsedMs
    private val _musicPosMs = MutableStateFlow(0L)
    /** Position of the music the singer is hearing right now (for the lyrics). */
    val musicPositionMs: StateFlow<Long> = _musicPosMs
    private val _autoStopped = MutableStateFlow(false)
    val autoStopped: StateFlow<Boolean> = _autoStopped

    @Volatile private var running = false
    private var record: AudioRecord? = null
    private var track: AudioTrack? = null
    private var recThread: Thread? = null
    private var playThread: Thread? = null
    private val chunks = ArrayList<ShortArray>()
    @Volatile private var recordedFrames = 0L
    private val ring = FloatRing(4096)
    private val offsets = ArrayList<Long>()
    @Volatile private var fallbackOffset = 0L
    private val maxFrames = 15L * 60 * SAMPLE_RATE

    private fun chooseSource(): Int {
        if (!rawMic) return MediaRecorder.AudioSource.MIC
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val unprocessed = am.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) == "true"
        return if (unprocessed) MediaRecorder.AudioSource.UNPROCESSED else MediaRecorder.AudioSource.VOICE_RECOGNITION
    }

    @SuppressLint("MissingPermission")
    fun start() {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            throw SecurityException("Izin mikrofon belum diberikan")
        }
        val minRec = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minRec <= 0) throw IllegalStateException("Mikrofon tidak mendukung 48 kHz di perangkat ini")
        val rec = AudioRecord.Builder()
            .setAudioSource(chooseSource())
            .setAudioFormat(
                AudioFormat.Builder().setSampleRate(SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build()
            )
            .setBufferSizeInBytes(max(minRec * 2, SAMPLE_RATE / 5 * 2))
            .build()
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            rec.release()
            throw IllegalStateException("Mikrofon sedang dipakai aplikasi lain")
        }
        record = rec

        val needTrack = musicFile != null || monitor
        if (needTrack) {
            val minPlay = AudioTrack.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT)
            track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
                )
                .setAudioFormat(
                    AudioFormat.Builder().setSampleRate(SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build()
                )
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                .setBufferSizeInBytes(max(minPlay, 1024 * 4) * 2)
                .build()
        }

        running = true
        rec.startRecording()
        recThread = Thread({ recordLoop(rec) }, "tune-record").also { it.start() }
        track?.let { t -> playThread = Thread({ playLoop(t, rec) }, "tune-play").also { it.start() } }
    }

    private fun recordLoop(rec: AudioRecord) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        val buf = ShortArray(SAMPLE_RATE / 100) // 10 ms
        val fbuf = FloatArray(buf.size)
        var peakHold = 0f
        while (running) {
            val n = rec.read(buf, 0, buf.size)
            if (n <= 0) { if (n < 0) break else continue }
            synchronized(chunks) { chunks.add(buf.copyOf(n)) }
            var pk = 0f
            for (i in 0 until n) { val v = buf[i] / 32768f; fbuf[i] = v; val a = abs(v); if (a > pk) pk = a }
            if (monitor) ring.write(fbuf, n)
            peakHold = max(pk, peakHold * 0.85f)
            _level.value = peakHold
            recordedFrames += n
            _elapsedMs.value = recordedFrames * 1000 / SAMPLE_RATE
            if (recordedFrames >= maxFrames) { _autoStopped.value = true; running = false }
        }
    }

    private fun playLoop(t: AudioTrack, rec: AudioRecord) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        val block = 256
        val music = musicFile?.let { PcmFileSource(it) }
        val mbuf = FloatArray(block * 2)
        val out = ShortArray(block * 2)
        val remover = VocalRemover(SAMPLE_RATE)
        val fx = LiveVoiceFx(SAMPLE_RATE)
        val tmp = FloatArray(2)
        val tmp2 = FloatArray(2)
        val pts = AudioTimestamp()
        val rts = AudioTimestamp()
        var pos = 0L
        var lastTsCheck = 0L
        try {
            // prime with silence, then start playback
            t.write(ShortArray(block * 2), 0, block * 2)
            fallbackOffset = recordedFrames + t.bufferSizeInFrames
            t.play()
            ring.clear()
            while (running) {
                val p = mixParams()
                val mg = if (p.musicDb <= -60f) 0f else 10.0.pow(p.musicDb / 20.0).toFloat()
                if (music != null) music.read(pos, mbuf, block) else java.util.Arrays.fill(mbuf, 0f)
                val mon = monitorLevel()
                for (i in 0 until block) {
                    var l = mbuf[2 * i]; var r = mbuf[2 * i + 1]
                    if (p.vocalRemoval > 0.001f) { remover.process(l, r, p.vocalRemoval, tmp); l = tmp[0]; r = tmp[1] }
                    l *= mg; r *= mg
                    if (monitor) {
                        fx.process(ring.read(), tmp2)
                        l += tmp2[0] * mon; r += tmp2[1] * mon
                    }
                    out[2 * i] = (l.coerceIn(-1f, 1f) * 32767f).toInt().toShort()
                    out[2 * i + 1] = (r.coerceIn(-1f, 1f) * 32767f).toInt().toShort()
                }
                clicker?.let { c ->
                    // ticks are only in the headphones; the mic take stays clean
                    for (i in 0 until block * 2) mbuf[i] = 0f
                    c.mix(pos, mbuf, block)
                    for (i in 0 until block * 2) out[i] = (out[i] + (mbuf[i] * 32767f).toInt()).coerceIn(-32768, 32767).toShort()
                }
                // the first block written before play() was silence, so music frame 0 is played as frame `block`
                t.write(out, 0, out.size)
                pos += block
                val heard = t.playbackHeadPosition.toLong() - block
                if (heard > 0) _musicPosMs.value = heard * 1000 / SAMPLE_RATE
                if (music != null && pos - lastTsCheck > SAMPLE_RATE / 4 && pos > SAMPLE_RATE / 2 && offsets.size < 40) {
                    lastTsCheck = pos
                    measure(t, rec, pts, rts, block)
                }
            }
        } catch (_: IllegalStateException) {
        } finally {
            music?.close()
        }
    }

    private fun measure(t: AudioTrack, rec: AudioRecord, pts: AudioTimestamp, rts: AudioTimestamp, primeFrames: Int) {
        if (!t.getTimestamp(pts)) return
        if (rec.getTimestamp(rts, AudioTimestamp.TIMEBASE_MONOTONIC) != AudioRecord.SUCCESS) return
        if (pts.framePosition <= 0 || rts.framePosition <= 0) return
        // time at which music frame 0 was heard
        val play0 = pts.nanoTime - (pts.framePosition - primeFrames) * 1_000_000_000L / SAMPLE_RATE
        // time at which recorded frame 0 was captured
        val rec0 = rts.nanoTime - rts.framePosition * 1_000_000_000L / SAMPLE_RATE
        val off = (play0 - rec0) * SAMPLE_RATE / 1_000_000_000L
        if (off in 0..SAMPLE_RATE * 2L) synchronized(offsets) { offsets.add(off) }
    }

    /** Stops recording and returns the take (or null if nothing was captured). */
    fun stop(): Take? {
        running = false
        recThread?.join(2000)
        playThread?.join(2000)
        runCatching { record?.stop() }
        record?.release(); record = null
        runCatching { track?.stop() }
        track?.release(); track = null
        val total = synchronized(chunks) { chunks.sumOf { it.size } }
        if (total == 0) return null
        val voice = FloatArray(total)
        var o = 0
        synchronized(chunks) { for (c in chunks) { for (s in c) voice[o++] = s / 32768f }; chunks.clear() }
        val measured = synchronized(offsets) { offsets.sorted() }
        val latency: Long
        val ok: Boolean
        if (musicFile == null) { latency = 0; ok = true }
        else if (measured.size >= 3) { latency = measured[measured.size / 2]; ok = true }
        else { latency = fallbackOffset; ok = false }
        return Take(voice, latency, ok)
    }
}
