package com.tunesinging.app.audio

import android.content.ContentValues
import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.tunesinging.app.dsp.MixEngine
import com.tunesinging.app.dsp.WavWriter
import java.io.File
import java.io.FileInputStream

enum class ExportFormat(val ext: String, val mime: String, val label: String) {
    WAV("wav", "audio/wav", "WAV (kualitas penuh)"),
    M4A("m4a", "audio/mp4", "M4A (AAC, ukuran kecil)")
}

object Exporter {
    /** Renders the whole mix offline to a 48 kHz stereo 16-bit WAV file. */
    fun renderWav(engine: MixEngine, out: File, progress: (Float) -> Unit) {
        engine.reset()
        val total = engine.totalFrames
        val block = 4096
        val buf = FloatArray(block * 2)
        WavWriter(out, SAMPLE_RATE, 2).use { w ->
            var pos = 0L
            while (pos < total) {
                val n = minOf(block.toLong(), total - pos).toInt()
                engine.render(pos, buf, n)
                w.write(buf, n * 2)
                pos += n
                if ((pos / block) % 32 == 0L) progress(pos.toFloat() / total)
            }
        }
        progress(1f)
    }

    /** Encodes a PCM16 stereo WAV to AAC-LC in an MP4 (.m4a) container with MediaCodec. */
    fun encodeM4a(wav: File, out: File, bitrate: Int = 192_000, progress: (Float) -> Unit) {
        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, SAMPLE_RATE, 2).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
        }
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()
        val muxer = MediaMuxer(out.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var trackIdx = -1
        var muxing = false
        val totalBytes = (wav.length() - 44).coerceAtLeast(0)
        val info = MediaCodec.BufferInfo()
        try {
            FileInputStream(wav).use { inp ->
                inp.skip(44)
                val chunk = ByteArray(16384)
                var fed = 0L
                var inputDone = false
                var done = false
                while (!done) {
                    if (!inputDone) {
                        val ii = codec.dequeueInputBuffer(10_000)
                        if (ii >= 0) {
                            val buf = codec.getInputBuffer(ii)!!
                            buf.clear()
                            val want = (minOf(buf.capacity(), chunk.size) / 4) * 4
                            var n = 0
                            while (n < want) { val r = inp.read(chunk, n, want - n); if (r <= 0) break; n += r }
                            n = (n / 4) * 4
                            val pts = fed / 4 * 1_000_000L / SAMPLE_RATE
                            if (n <= 0) {
                                codec.queueInputBuffer(ii, 0, 0, pts, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                buf.put(chunk, 0, n)
                                codec.queueInputBuffer(ii, 0, n, pts, 0)
                                fed += n
                                if (totalBytes > 0) progress(fed.toFloat() / totalBytes)
                            }
                        }
                    }
                    val oi = codec.dequeueOutputBuffer(info, 10_000)
                    if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        trackIdx = muxer.addTrack(codec.outputFormat)
                        muxer.start()
                        muxing = true
                    } else if (oi >= 0) {
                        val ob = codec.getOutputBuffer(oi)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) info.size = 0
                        if (ob != null && info.size > 0 && muxing) {
                            ob.position(info.offset)
                            ob.limit(info.offset + info.size)
                            muxer.writeSampleData(trackIdx, ob, info)
                        }
                        codec.releaseOutputBuffer(oi, false)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) done = true
                    }
                }
            }
        } finally {
            runCatching { codec.stop() }
            codec.release()
            runCatching { if (muxing) muxer.stop() }
            muxer.release()
        }
        progress(1f)
    }

    /**
     * Copies the exported file to the public Music/TuneSinging folder so it shows
     * up in music players and file managers. Returns the public Uri, or null.
     */
    fun publish(context: Context, file: File, format: ExportFormat): Uri? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Audio.Media.DISPLAY_NAME, file.name)
                put(MediaStore.Audio.Media.MIME_TYPE, format.mime)
                put(MediaStore.Audio.Media.RELATIVE_PATH, Environment.DIRECTORY_MUSIC + "/TuneSinging")
                put(MediaStore.Audio.Media.IS_PENDING, 1)
            }
            val collection = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            val uri = resolver.insert(collection, values) ?: return null
            try {
                resolver.openOutputStream(uri)?.use { os -> file.inputStream().use { it.copyTo(os) } }
                values.clear()
                values.put(MediaStore.Audio.Media.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                uri
            } catch (e: Exception) {
                resolver.delete(uri, null, null)
                null
            }
        } else {
            @Suppress("DEPRECATION")
            val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC), "TuneSinging")
            runCatching {
                dir.mkdirs()
                val dst = File(dir, file.name)
                file.copyTo(dst, overwrite = true)
                MediaScannerConnection.scanFile(context, arrayOf(dst.absolutePath), arrayOf(format.mime), null)
                Uri.fromFile(dst)
            }.getOrNull()
        }
    }
}
