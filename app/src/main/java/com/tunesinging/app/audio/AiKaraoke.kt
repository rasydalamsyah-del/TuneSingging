package com.tunesinging.app.audio

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import com.tunesinging.app.dsp.Resampler
import com.tunesinging.app.dsp.SpleeterSeparator
import com.tunesinging.app.dsp.StemModel
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.security.MessageDigest

/**
 * "Mode AI" karaoke: separates the vocals from a song on the phone with the
 * Spleeter 2-stems network (Deezer, MIT licence) running in ONNX Runtime.
 * The two model files (about 39 MB) are downloaded once from this app's own
 * GitHub release and checked with SHA-256.
 */
object AiKaraoke {
    private const val BASE = "https://github.com/rasydalamsyah-del/TuneSingging/releases/download/ai-model-spleeter-2stems/"

    private class ModelFile(val name: String, val size: Long, val sha256: String)

    private val FILES = listOf(
        ModelFile("vocals.fp16.onnx", 19_681_017, "24cef84aedcd1fe87c0b743ef3370ad34dc1fabf6c9014d6128a75a538c7b668"),
        ModelFile("accompaniment.fp16.onnx", 19_681_024, "d14cea55793cc531a5875f5f4da08207d1c5ab9292e8e0099a104eecb014fcc0")
    )
    const val DOWNLOAD_MB = 39

    private fun dir(ctx: Context) = File(ctx.filesDir, "models/spleeter-2stems").apply { mkdirs() }

    fun isModelReady(ctx: Context): Boolean = FILES.all { File(dir(ctx), it.name).length() == it.size }

    /** Downloads and verifies the model files if they are not on the phone yet. */
    fun ensureModel(ctx: Context, progress: (Float) -> Unit) {
        val total = FILES.sumOf { it.size }.toFloat()
        var doneBytes = 0L
        for (f in FILES) {
            val dst = File(dir(ctx), f.name)
            if (dst.length() == f.size && sha256(dst) == f.sha256) { doneBytes += f.size; continue }
            val tmp = File(dst.path + ".part")
            var url = URL(BASE + f.name)
            var conn: HttpURLConnection
            var hops = 0
            while (true) {
                conn = url.openConnection() as HttpURLConnection
                conn.instanceFollowRedirects = false
                conn.connectTimeout = 20_000; conn.readTimeout = 30_000
                val code = conn.responseCode
                if (code in 300..399 && hops < 5) {
                    val loc = conn.getHeaderField("Location") ?: throw IOException("Unduhan model gagal")
                    val next = URL(url, loc)
                    if (next.protocol != "https") throw IOException("Unduhan model ditolak (bukan https)")
                    url = next; hops++; conn.disconnect(); continue
                }
                if (code != 200) throw IOException("Unduhan model gagal (HTTP $code). Cek koneksi internet.")
                break
            }
            conn.inputStream.use { inp ->
                tmp.outputStream().use { out ->
                    val buf = ByteArray(1 shl 16)
                    while (true) {
                        val n = inp.read(buf); if (n < 0) break
                        out.write(buf, 0, n); doneBytes += n
                        progress((doneBytes / total).coerceAtMost(1f))
                    }
                }
            }
            conn.disconnect()
            if (tmp.length() != f.size || sha256(tmp) != f.sha256) { tmp.delete(); throw IOException("File model rusak, coba lagi") }
            if (!tmp.renameTo(dst)) { tmp.copyTo(dst, true); tmp.delete() }
        }
        progress(1f)
    }

    private fun sha256(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { inp -> val b = ByteArray(1 shl 16); while (true) { val n = inp.read(b); if (n < 0) break; md.update(b, 0, n) } }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    /**
     * Separates [music48k] (48 kHz stereo PCM16, as written by [AudioDecoder]) into the
     * accompaniment [outAccomp] and optionally the original vocal [outVocals], same format.
     */
    fun separate(ctx: Context, music48k: File, outAccomp: File, outVocals: File?, progress: (Float) -> Unit) {
        val work = File(ctx.cacheDir, "ai").apply { mkdirs() }
        val in44 = File(work, "in44.f32")
        try {
            // 1. 48 kHz PCM16 -> 44.1 kHz float (the rate Spleeter was trained on)
            PcmFileSource(music48k).use { src ->
                val rs = Resampler(SAMPLE_RATE, SpleeterSeparator.SAMPLE_RATE, 2)
                in44.outputStream().buffered(1 shl 16).use { out ->
                    val block = 16384
                    val buf = FloatArray(block * 2)
                    var pos = 0L
                    fun put(x: FloatArray) {
                        val bb = ByteBuffer.allocate(x.size * 4).order(ByteOrder.LITTLE_ENDIAN)
                        for (v in x) bb.putFloat(v); out.write(bb.array())
                    }
                    while (pos < src.frames) {
                        val n = minOf(block.toLong(), src.frames - pos).toInt()
                        src.read(pos, buf, n); put(rs.process(buf, n)); pos += n
                        progress(0.05f * pos / src.frames)
                    }
                    put(rs.flush())
                }
            }
            val total44 = in44.length() / 8
            // 2. network
            val env = OrtEnvironment.getEnvironment()
            val opts = OrtSession.SessionOptions().apply {
                setIntraOpNumThreads(Runtime.getRuntime().availableProcessors().coerceIn(1, 4))
                setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            }
            val dir = dir(ctx)
            env.createSession(File(dir, "vocals.fp16.onnx").path, opts).use { sv ->
                env.createSession(File(dir, "accompaniment.fp16.onnx").path, opts).use { sa ->
                    val shape = longArrayOf(2, 1, SpleeterSeparator.T.toLong(), SpleeterSeparator.BINS.toLong())
                    fun infer(s: OrtSession, mag: FloatArray): FloatArray =
                        OnnxTensor.createTensor(env, FloatBuffer.wrap(mag), shape).use { t ->
                            s.run(mapOf("x" to t)).use { r ->
                                val fb = (r[0] as OnnxTensor).floatBuffer
                                FloatArray(fb.remaining()).also { fb.get(it) }
                            }
                        }
                    val model = object : StemModel {
                        override fun run(mag: FloatArray) = infer(sv, mag) to infer(sa, mag)
                    }
                    RandomAccessFile(in44, "r").use { raf ->
                        Back48(outAccomp).use { accW ->
                            val vocW = outVocals?.let { Back48(it) }
                            try {
                                SpleeterSeparator(model).separate(
                                    total44,
                                    read = { start, dst, count ->
                                        java.util.Arrays.fill(dst, 0, count * 2, 0f)
                                        val from = maxOf(0L, start); val to = minOf(total44, start + count)
                                        if (to > from) {
                                            val b = ByteArray(((to - from) * 8).toInt())
                                            raf.seek(from * 8); raf.readFully(b)
                                            ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
                                                .get(dst, ((from - start) * 2).toInt(), ((to - from) * 2).toInt())
                                        }
                                    },
                                    write = { buf, n -> accW.write(buf, n) },
                                    vocalsOut = vocW?.let { w -> { buf: FloatArray, n: Int -> w.write(buf, n) } },
                                    progress = { progress(0.05f + 0.95f * it) }
                                )
                            } finally { vocW?.close() }
                        }
                    }
                }
            }
        } finally {
            in44.delete()
        }
        progress(1f)
    }

    /** 44.1 kHz float stereo -> 48 kHz PCM16 file. */
    private class Back48(file: File) : AutoCloseable {
        private val rs = Resampler(SpleeterSeparator.SAMPLE_RATE, SAMPLE_RATE, 2)
        private val w = PcmWriter(file)
        fun write(buf: FloatArray, n: Int) = w.write(rs.process(buf, n))
        override fun close() { w.write(rs.flush()); w.close() }
    }
}
