package com.tunesinging.app.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Process
import com.tunesinging.app.dsp.MixEngine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Plays the live mix (processed voice + music + effects) through an AudioTrack. */
class MixPlayer(private val engine: MixEngine, private val onClose: () -> Unit = {}) {
    private val _playing = MutableStateFlow(false)
    val playing: StateFlow<Boolean> = _playing
    private val _position = MutableStateFlow(0L)
    val position: StateFlow<Long> = _position
    val totalFrames: Long get() = engine.totalFrames

    @Volatile private var seekTo = -1L
    @Volatile private var alive = true
    private var thread: Thread? = null
    private val lock = Object()
    private var pos = 0L

    fun play() {
        if (_playing.value) return
        if (pos >= engine.totalFrames) { pos = 0; seekTo = 0 }
        _playing.value = true
        synchronized(lock) { lock.notifyAll() }
        if (thread == null) thread = Thread({ loop() }, "tune-preview").also { it.start() }
    }

    fun pause() { _playing.value = false }

    fun seek(frame: Long) {
        seekTo = frame.coerceIn(0, engine.totalFrames)
        _position.value = seekTo
    }

    fun release() {
        alive = false
        _playing.value = false
        synchronized(lock) { lock.notifyAll() }
        thread?.join(1500)
        thread = null
        onClose()
    }

    private fun loop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
        val min = AudioTrack.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT)
        val track = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(SAMPLE_RATE).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(maxOf(min, 4096 * 4) * 2)
            .build()
        val block = 1024
        val f = FloatArray(block * 2)
        val s = ShortArray(block * 2)
        try {
            while (alive) {
                if (!_playing.value) {
                    runCatching { track.pause(); track.flush() }
                    synchronized(lock) { while (alive && !_playing.value) lock.wait(200) }
                    if (!alive) break
                    engine.reset()
                }
                val sk = seekTo
                if (sk >= 0) { seekTo = -1; pos = sk; engine.reset(); runCatching { track.pause(); track.flush() } }
                if (track.playState != AudioTrack.PLAYSTATE_PLAYING) track.play()
                val total = engine.totalFrames
                if (pos >= total) {
                    _playing.value = false
                    pos = 0
                    _position.value = 0
                    continue
                }
                val n = minOf(block.toLong(), total - pos).toInt()
                engine.render(pos, f, n)
                for (i in 0 until n * 2) s[i] = (f[i] * 32767f).toInt().coerceIn(-32768, 32767).toShort()
                track.write(s, 0, n * 2)
                pos += n
                if (seekTo < 0) _position.value = pos
            }
        } finally {
            runCatching { track.stop() }
            track.release()
        }
    }
}
