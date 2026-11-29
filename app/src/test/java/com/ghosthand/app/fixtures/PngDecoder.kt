package com.ghosthand.app.fixtures

import com.ghosthand.app.vision.Frame
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.InputStream
import java.util.zip.Inflater

/**
 * Minimal PNG reader for test fixtures (8-bit RGB/RGBA, non-interlaced), so JVM
 * tests do not depend on javax.imageio, which the Android unit-test classpath
 * does not expose.
 */
object PngDecoder {
    fun decode(input: InputStream): Frame {
        val d = DataInputStream(input.buffered())
        val sig = ByteArray(8); d.readFully(sig)
        require(sig.contentEquals(byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10))) { "not a PNG" }
        var w = 0; var h = 0; var colorType = 0
        val idat = ByteArrayOutputStream()
        while (true) {
            val len = d.readInt()
            val type = String(ByteArray(4).also { d.readFully(it) }, Charsets.US_ASCII)
            val data = ByteArray(len).also { d.readFully(it) }
            d.readInt() // crc
            when (type) {
                "IHDR" -> {
                    w = ((data[0].toInt() and 0xFF) shl 24) or ((data[1].toInt() and 0xFF) shl 16) or ((data[2].toInt() and 0xFF) shl 8) or (data[3].toInt() and 0xFF)
                    h = ((data[4].toInt() and 0xFF) shl 24) or ((data[5].toInt() and 0xFF) shl 16) or ((data[6].toInt() and 0xFF) shl 8) or (data[7].toInt() and 0xFF)
                    require(data[8].toInt() == 8) { "only 8-bit PNGs" }
                    colorType = data[9].toInt()
                    require(colorType == 2 || colorType == 6) { "only RGB/RGBA PNGs" }
                    require(data[12].toInt() == 0) { "interlaced PNGs unsupported" }
                }
                "IDAT" -> idat.write(data)
                "IEND" -> break
            }
        }
        val bpp = if (colorType == 6) 4 else 3
        val stride = w * bpp
        val raw = ByteArray((stride + 1) * h)
        Inflater().apply {
            setInput(idat.toByteArray())
            var off = 0
            while (off < raw.size && !finished()) off += inflate(raw, off, raw.size - off)
            end()
        }
        val out = IntArray(w * h)
        val prev = ByteArray(stride)
        val cur = ByteArray(stride)
        for (y in 0 until h) {
            val base = y * (stride + 1)
            val filter = raw[base].toInt()
            for (i in 0 until stride) {
                val x = raw[base + 1 + i].toInt() and 0xFF
                val a = if (i >= bpp) cur[i - bpp].toInt() and 0xFF else 0
                val b = prev[i].toInt() and 0xFF
                val c = if (i >= bpp) prev[i - bpp].toInt() and 0xFF else 0
                val v = when (filter) {
                    0 -> x
                    1 -> x + a
                    2 -> x + b
                    3 -> x + ((a + b) ushr 1)
                    4 -> {
                        val p = a + b - c
                        val pa = Math.abs(p - a); val pb = Math.abs(p - b); val pc = Math.abs(p - c)
                        x + if (pa <= pb && pa <= pc) a else if (pb <= pc) b else c
                    }
                    else -> error("bad PNG filter $filter")
                }
                cur[i] = v.toByte()
            }
            for (x in 0 until w) {
                val i = x * bpp
                out[y * w + x] = (0xFF shl 24) or ((cur[i].toInt() and 0xFF) shl 16) or
                    ((cur[i + 1].toInt() and 0xFF) shl 8) or (cur[i + 2].toInt() and 0xFF)
            }
            cur.copyInto(prev)
        }
        return Frame(w, h, out)
    }
}
