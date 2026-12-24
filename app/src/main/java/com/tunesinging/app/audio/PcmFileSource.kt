package com.tunesinging.app.audio

import com.tunesinging.app.dsp.StereoSource
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Random-access reader for the raw 48 kHz stereo PCM16 music file. One instance per thread. */
class PcmFileSource(file: File) : StereoSource, AutoCloseable {
    private val raf = RandomAccessFile(file, "r")
    private val ch = raf.channel
    override val frames: Long = file.length() / 4
    private var bb = ByteBuffer.allocateDirect(4096 * 4).order(ByteOrder.LITTLE_ENDIAN)

    override fun read(start: Long, dst: FloatArray, count: Int) {
        java.util.Arrays.fill(dst, 0, count * 2, 0f)
        if (count <= 0 || start >= frames || start + count <= 0) return
        val from = maxOf(0L, start)
        val to = minOf(frames, start + count)
        val n = (to - from).toInt()
        if (bb.capacity() < n * 4) bb = ByteBuffer.allocateDirect(n * 4).order(ByteOrder.LITTLE_ENDIAN)
        bb.clear(); bb.limit(n * 4)
        var pos = from * 4
        while (bb.hasRemaining()) {
            val r = ch.read(bb, pos)
            if (r <= 0) break
            pos += r
        }
        bb.flip()
        val off = ((from - start) * 2).toInt()
        val sb = bb.asShortBuffer()
        var i = 0
        while (sb.hasRemaining() && i < n * 2) { dst[off + i] = sb.get() / 32768f; i++ }
    }

    override fun close() { runCatching { ch.close() }; runCatching { raf.close() } }
}

/** Builds a min/max-free peak overview (0..1) for drawing a waveform. */
object Peaks {
    fun ofMono(x: FloatArray, buckets: Int = 300): FloatArray {
        if (x.isEmpty()) return FloatArray(0)
        val out = FloatArray(buckets)
        val per = maxOf(1, x.size / buckets)
        for (b in 0 until buckets) {
            var p = 0f
            val s = b * per
            val e = minOf(x.size, s + per)
            for (i in s until e) { val a = kotlin.math.abs(x[i]); if (a > p) p = a }
            out[b] = p
        }
        return out
    }

    fun ofPcm(file: File, buckets: Int = 300): FloatArray {
        PcmFileSource(file).use { src ->
            if (src.frames == 0L) return FloatArray(0)
            val out = FloatArray(buckets)
            val per = maxOf(1L, src.frames / buckets)
            val step = 64
            val buf = FloatArray(step * 2)
            for (b in 0 until buckets) {
                var p = 0f
                // sample a few short windows per bucket to keep it fast
                for (k in 0 until 8) {
                    val start = b * per + k * per / 8
                    src.read(start, buf, step)
                    for (v in buf) { val a = kotlin.math.abs(v); if (a > p) p = a }
                }
                out[b] = p
            }
            return out
        }
    }
}
