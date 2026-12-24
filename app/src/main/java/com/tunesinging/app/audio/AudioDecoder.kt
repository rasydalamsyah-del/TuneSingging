package com.tunesinging.app.audio

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.provider.OpenableColumns
import com.tunesinging.app.dsp.Resampler
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

const val SAMPLE_RATE = 48000

/** Decodes any audio file Android can read (MP3, M4A/AAC, WAV, OGG, FLAC, OPUS...) to 48 kHz stereo PCM16. */
object AudioDecoder {
    data class Result(val file: File, val frames: Long, val sourceRate: Int, val sourceChannels: Int)

    private const val MAX_SECONDS = 20 * 60

    fun displayName(context: Context, uri: Uri): String {
        var name: String? = null
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) name = c.getString(0)
            }
        }
        return name ?: uri.lastPathSegment ?: "audio"
    }

    fun decodeToStereoPcm(context: Context, uri: Uri, out: File, progress: (Float) -> Unit = {}): Result {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(context, uri, null)
            var track = -1
            for (i in 0 until extractor.trackCount) {
                val mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME)
                if (mime != null && mime.startsWith("audio/")) { track = i; break }
            }
            if (track < 0) throw IOException("File ini tidak berisi audio")
            val inFormat = extractor.getTrackFormat(track)
            extractor.selectTrack(track)
            val mime = inFormat.getString(MediaFormat.KEY_MIME)!!
            val durationUs = if (inFormat.containsKey(MediaFormat.KEY_DURATION)) inFormat.getLong(MediaFormat.KEY_DURATION) else 0L
            var srcRate = inFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var srcCh = inFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var pcmFloat = false
            val dec = MediaCodec.createDecoderByType(mime)
            codec = dec
            dec.configure(inFormat, null, null, 0)
            dec.start()
            var resampler: Resampler? = null
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var frames = 0L
            val maxFrames = MAX_SECONDS.toLong() * SAMPLE_RATE
            PcmWriter(out).use { writer ->
                while (!outputDone) {
                    if (!inputDone) {
                        val ii = dec.dequeueInputBuffer(10_000)
                        if (ii >= 0) {
                            val buf = dec.getInputBuffer(ii)!!
                            val n = extractor.readSampleData(buf, 0)
                            if (n < 0) {
                                dec.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                dec.queueInputBuffer(ii, 0, n, extractor.sampleTime, 0)
                                extractor.advance()
                            }
                        }
                    }
                    val oi = dec.dequeueOutputBuffer(info, 10_000)
                    if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        val f = dec.outputFormat
                        srcRate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        srcCh = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        pcmFloat = f.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                            f.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                        resampler?.flush()?.let { writer.write(it); frames += it.size / 2 }
                        resampler = null
                    } else if (oi >= 0) {
                        val ob = dec.getOutputBuffer(oi)
                        if (ob != null && info.size > 0) {
                            ob.position(info.offset)
                            ob.limit(info.offset + info.size)
                            val stereo = toStereo(ob.slice().order(ByteOrder.nativeOrder()), srcCh, pcmFloat)
                            val rs = resampler ?: Resampler(srcRate, SAMPLE_RATE, 2).also { resampler = it }
                            val o = rs.process(stereo, stereo.size / 2)
                            writer.write(o)
                            frames += o.size / 2
                            if (durationUs > 0) progress((info.presentationTimeUs.toFloat() / durationUs).coerceIn(0f, 1f))
                        }
                        dec.releaseOutputBuffer(oi, false)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) outputDone = true
                        if (frames > maxFrames) outputDone = true
                    }
                }
                resampler?.flush()?.let { writer.write(it); frames += it.size / 2 }
            }
            if (frames == 0L) throw IOException("Audio tidak bisa dibaca")
            progress(1f)
            return Result(out, frames, srcRate, srcCh)
        } catch (e: Exception) {
            out.delete()
            throw if (e is IOException) e else IOException("Format audio tidak didukung (${e.message})", e)
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            extractor.release()
        }
    }

    private fun toStereo(b: ByteBuffer, ch: Int, isFloat: Boolean): FloatArray {
        val c = ch.coerceAtLeast(1)
        val samples: FloatArray = if (isFloat) {
            val fb = b.asFloatBuffer(); FloatArray(fb.remaining()) { fb.get() }
        } else {
            val sb = b.asShortBuffer(); FloatArray(sb.remaining()) { sb.get() / 32768f }
        }
        val frames = samples.size / c
        val out = FloatArray(frames * 2)
        for (f in 0 until frames) {
            val base = f * c
            when (c) {
                1 -> { out[2 * f] = samples[base]; out[2 * f + 1] = samples[base] }
                2 -> { out[2 * f] = samples[base]; out[2 * f + 1] = samples[base + 1] }
                else -> {
                    // FL, FR, FC, (LFE), ... -> stereo downmix
                    val centre = samples[base + 2] * 0.707f
                    out[2 * f] = (samples[base] + centre) * 0.7f
                    out[2 * f + 1] = (samples[base + 1] + centre) * 0.7f
                }
            }
        }
        return out
    }

    /** Decodes a file and returns it as a mono float signal at [SAMPLE_RATE]. */
    fun decodeToMono(context: Context, uri: Uri, tmp: File, progress: (Float) -> Unit = {}): FloatArray {
        val r = decodeToStereoPcm(context, uri, tmp, progress)
        try {
            val src = PcmFileSource(r.file)
            src.use {
                val out = FloatArray(r.frames.toInt())
                val block = 8192
                val buf = FloatArray(block * 2)
                var pos = 0L
                while (pos < r.frames) {
                    val n = minOf(block.toLong(), r.frames - pos).toInt()
                    it.read(pos, buf, n)
                    for (i in 0 until n) out[(pos + i).toInt()] = (buf[2 * i] + buf[2 * i + 1]) * 0.5f
                    pos += n
                }
                return out
            }
        } finally { tmp.delete() }
    }
}

/** Writes interleaved float samples as raw little-endian PCM16. */
class PcmWriter(file: File) : AutoCloseable {
    private val out = BufferedOutputStream(FileOutputStream(file), 1 shl 16)
    private var bb = ByteBuffer.allocate(16384).order(ByteOrder.LITTLE_ENDIAN)

    fun write(samples: FloatArray) {
        if (bb.capacity() < samples.size * 2) bb = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        bb.clear()
        for (v in samples) bb.putShort((v.coerceIn(-1f, 1f) * 32767f).toInt().toShort())
        out.write(bb.array(), 0, samples.size * 2)
    }

    override fun close() { out.flush(); out.close() }
}
