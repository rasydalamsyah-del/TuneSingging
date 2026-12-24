package com.tunesinging.app.dsp

import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Minimal 16-bit PCM WAV writer/reader. */
class WavWriter(private val file: File, private val sampleRate: Int, private val channels: Int) : AutoCloseable {
    private val out = BufferedOutputStream(FileOutputStream(file), 1 shl 16)
    private var dataBytes = 0L
    private var bb = ByteBuffer.allocate(8192).order(ByteOrder.LITTLE_ENDIAN)

    init { out.write(ByteArray(44)) }

    /** Writes interleaved float samples (clamped to -1..1). */
    fun write(samples: FloatArray, count: Int = samples.size) {
        if (bb.capacity() < count * 2) bb = ByteBuffer.allocate(count * 2).order(ByteOrder.LITTLE_ENDIAN)
        bb.clear()
        for (i in 0 until count) {
            val v = (samples[i].coerceIn(-1f, 1f) * 32767f).toInt()
            bb.putShort(v.toShort())
        }
        out.write(bb.array(), 0, count * 2)
        dataBytes += count * 2L
    }

    override fun close() {
        out.flush(); out.close()
        RandomAccessFile(file, "rw").use { raf ->
            raf.seek(0)
            raf.write(header(dataBytes, sampleRate, channels))
        }
    }

    companion object {
        fun header(dataBytes: Long, sr: Int, ch: Int): ByteArray {
            val b = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            b.put("RIFF".toByteArray(Charsets.US_ASCII))
            b.putInt((36 + dataBytes).toInt())
            b.put("WAVE".toByteArray(Charsets.US_ASCII))
            b.put("fmt ".toByteArray(Charsets.US_ASCII))
            b.putInt(16); b.putShort(1); b.putShort(ch.toShort())
            b.putInt(sr); b.putInt(sr * ch * 2); b.putShort((ch * 2).toShort()); b.putShort(16)
            b.put("data".toByteArray(Charsets.US_ASCII))
            b.putInt(dataBytes.toInt())
            return b.array()
        }
    }
}

data class WavData(val sampleRate: Int, val channels: Int, val samples: FloatArray)

object WavReader {
    /** Reads a 16-bit PCM WAV file written by [WavWriter] (or any canonical PCM16 WAV). */
    fun read(file: File): WavData {
        DataInputStream(FileInputStream(file).buffered()).use { inp ->
            val hdr = ByteArray(12); inp.readFully(hdr)
            require(String(hdr, 0, 4, Charsets.US_ASCII) == "RIFF" && String(hdr, 8, 4, Charsets.US_ASCII) == "WAVE") { "Not a WAV file" }
            var sr = 44100; var ch = 1; var bits = 16
            while (true) {
                val ch4 = ByteArray(8); inp.readFully(ch4)
                val id = String(ch4, 0, 4, Charsets.US_ASCII)
                val size = ByteBuffer.wrap(ch4, 4, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xffffffffL
                if (id == "fmt ") {
                    val f = ByteArray(size.toInt()); inp.readFully(f)
                    val fb = ByteBuffer.wrap(f).order(ByteOrder.LITTLE_ENDIAN)
                    fb.short; ch = fb.short.toInt(); sr = fb.int; fb.int; fb.short; bits = fb.short.toInt()
                } else if (id == "data") {
                    require(bits == 16) { "Only 16-bit WAV supported" }
                    val bytes = ByteArray(size.toInt()); inp.readFully(bytes)
                    val sb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                    val out = FloatArray(sb.remaining()) { sb.get() / 32768f }
                    return WavData(sr, ch, out)
                } else {
                    inp.skipBytes(size.toInt())
                }
            }
        }
    }
}
