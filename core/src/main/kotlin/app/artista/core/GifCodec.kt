package app.artista.core

import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.min

/** Decoded animation: frames of the same size and the delay of each one in milliseconds. */
class ClipFrames(val frames: List<Rgba>, val delaysMs: List<Int>) {
    init { require(frames.isNotEmpty() && frames.size == delaysMs.size) }
    val width get() = frames[0].width
    val height get() = frames[0].height
}

/**
 * Animated GIF writer and reader in pure Kotlin (Android has no GIF encoder and the desktop JDK has no
 * WebP/animation helpers we can share), so avatar clips work the same everywhere.
 *
 * The encoder follows Infinito Avatares: one 256-colour palette by median cut over all frames, a 15-bit
 * lookup table and no dithering, so the picture does not "boil" from frame to frame.
 */
object GifCodec {

    // ---------- Encoder ----------

    fun encode(frames: List<Rgba>, fps: Int): ByteArray {
        require(frames.isNotEmpty())
        val w = frames[0].width
        val h = frames[0].height
        val pal = buildPalette(frames)
        val lut = IntArray(1 shl 15) { -1 }
        val out = ByteArrayOutputStream()
        out.write("GIF89a".toByteArray())
        le16(out, w); le16(out, h)
        out.write(0xF7) // global colour table, 8 bits, 256 entries
        out.write(0); out.write(0)
        for (i in 0 until 256) {
            val c = if (i < pal.size) pal[i] else 0
            out.write(c.red()); out.write(c.green()); out.write(c.blue())
        }
        // Loop forever.
        out.write(byteArrayOf(0x21, 0xFF.toByte(), 0x0B))
        out.write("NETSCAPE2.0".toByteArray())
        out.write(byteArrayOf(3, 1, 0, 0, 0))
        val delay = AvatarAnimator.gifDelay(fps)
        val idx = ByteArray(w * h)
        for (f in frames) {
            require(f.width == w && f.height == h)
            out.write(byteArrayOf(0x21, 0xF9.toByte(), 4, 0x04)) // dispose: leave in place
            le16(out, delay); out.write(0); out.write(0)
            out.write(0x2C); le16(out, 0); le16(out, 0); le16(out, w); le16(out, h); out.write(0)
            for (i in 0 until w * h) {
                val c = f.pixels[i]
                val k = (c.red() shr 3 shl 10) or (c.green() shr 3 shl 5) or (c.blue() shr 3)
                var v = lut[k]
                if (v < 0) { v = nearest(pal, c.red() or 4, c.green() or 4, c.blue() or 4); lut[k] = v }
                idx[i] = v.toByte()
            }
            lzwEncode(out, idx, 8)
        }
        out.write(0x3B)
        return out.toByteArray()
    }

    private fun le16(o: ByteArrayOutputStream, v: Int) { o.write(v and 0xFF); o.write((v shr 8) and 0xFF) }

    private fun nearest(pal: IntArray, r: Int, g: Int, b: Int): Int {
        var best = 0; var bd = Int.MAX_VALUE
        for (i in pal.indices) {
            val c = pal[i]
            val dr = c.red() - r; val dg = c.green() - g; val db = c.blue() - b
            val d = dr * dr + dg * dg + db * db
            if (d < bd) { bd = d; best = i }
        }
        return best
    }

    /** Median cut to at most 256 colours over a sample of every frame. */
    internal fun buildPalette(frames: List<Rgba>): IntArray {
        val pts = ArrayList<Int>()
        for (f in frames) {
            val n = f.pixels.size
            val step = max(1, n / 12000)
            var i = 0
            while (i < n) { pts += f.pixels[i] and 0xFFFFFF; i += step }
        }
        val boxes = ArrayList<MutableList<Int>>()
        boxes += pts
        fun ch(c: Int, k: Int) = when (k) { 0 -> c.red(); 1 -> c.green(); else -> c.blue() }
        while (boxes.size < 256) {
            var bi = -1; var bc = 0; var br = -1
            for ((i, b) in boxes.withIndex()) {
                if (b.size < 2) continue
                for (k in 0 until 3) {
                    var lo = 255; var hi = 0
                    for (p in b) { val v = ch(p, k); lo = min(lo, v); hi = max(hi, v) }
                    if (hi - lo > br) { bi = i; bc = k; br = hi - lo }
                }
            }
            if (bi < 0 || br == 0) break
            val b = boxes[bi]
            b.sortBy { ch(it, bc) }
            val m = b.size / 2
            boxes[bi] = ArrayList(b.subList(0, m))
            boxes += ArrayList(b.subList(m, b.size))
        }
        val pal = boxes.filter { it.isNotEmpty() }.map { b ->
            var r = 0L; var g = 0L; var bl = 0L
            for (p in b) { r += p.red(); g += p.green(); bl += p.blue() }
            val n = b.size
            Rgba.argb(255, (r / n).toInt(), (g / n).toInt(), (bl / n).toInt())
        }
        return if (pal.isEmpty()) intArrayOf(0xFF000000.toInt()) else pal.toIntArray()
    }

    private fun lzwEncode(out: ByteArrayOutputStream, data: ByteArray, minCodeSize: Int) {
        out.write(minCodeSize)
        val clear = 1 shl minCodeSize
        val eoi = clear + 1
        val sub = ByteArrayOutputStream()
        var bitBuf = 0; var bitCnt = 0
        var codeSize = minCodeSize + 1
        fun emit(code: Int) {
            bitBuf = bitBuf or (code shl bitCnt)
            bitCnt += codeSize
            while (bitCnt >= 8) { sub.write(bitBuf and 0xFF); bitBuf = bitBuf ushr 8; bitCnt -= 8 }
        }
        // Dictionary: (prefix code << 8 | byte) -> code.
        val dict = HashMap<Int, Int>(8192)
        var next = eoi + 1
        emit(clear)
        var prefix = data[0].toInt() and 0xFF
        for (i in 1 until data.size) {
            val k = data[i].toInt() and 0xFF
            val key = (prefix shl 8) or k
            val found = dict[key]
            if (found != null) { prefix = found; continue }
            emit(prefix)
            if (next < 4096) {
                dict[key] = next++
                if (next > (1 shl codeSize) && codeSize < 12) codeSize++
            } else {
                emit(clear)
                dict.clear(); next = eoi + 1; codeSize = minCodeSize + 1
            }
            prefix = k
        }
        emit(prefix)
        emit(eoi)
        if (bitCnt > 0) sub.write(bitBuf and 0xFF)
        val bytes = sub.toByteArray()
        var p = 0
        while (p < bytes.size) {
            val n = min(255, bytes.size - p)
            out.write(n); out.write(bytes, p, n); p += n
        }
        out.write(0)
    }

    // ---------- Decoder ----------

    fun isGif(b: ByteArray) = b.size > 6 && b[0] == 'G'.code.toByte() && b[1] == 'I'.code.toByte() && b[2] == 'F'.code.toByte()

    /** Decodes every frame (composited, full canvas). maxFrames limits memory on big community clips. */
    fun decode(b: ByteArray, maxFrames: Int = 400): ClipFrames? = try { decodeOrThrow(b, maxFrames) } catch (_: Exception) { null }

    private fun decodeOrThrow(b: ByteArray, maxFrames: Int): ClipFrames? {
        if (!isGif(b)) return null
        var p = 6
        fun u8() = b[p++].toInt() and 0xFF
        fun u16(): Int { val v = u8(); return v or (u8() shl 8) }
        val w = u16(); val h = u16()
        if (w <= 0 || h <= 0 || w.toLong() * h > 16_000_000) return null
        val flags = u8(); val bgIndex = u8(); u8()
        var global: IntArray? = null
        if (flags and 0x80 != 0) global = readTable(b, p, 1 shl ((flags and 7) + 1)).also { p += it.size * 3 }
        val canvas = Rgba(w, h)
        val frames = ArrayList<Rgba>(); val delays = ArrayList<Int>()
        var delay = 100; var transparent = -1; var dispose = 0
        while (p < b.size && frames.size < maxFrames) {
            when (u8()) {
                0x21 -> {
                    val label = u8()
                    if (label == 0xF9) {
                        u8() // block size
                        val pf = u8()
                        dispose = (pf shr 2) and 7
                        delay = u16() * 10
                        val ti = u8()
                        transparent = if (pf and 1 != 0) ti else -1
                        u8() // terminator
                    } else {
                        while (true) { val n = u8(); if (n == 0) break; p += n }
                    }
                }
                0x2C -> {
                    val fx = u16(); val fy = u16(); val fw = u16(); val fh = u16()
                    val lf = u8()
                    var table = global
                    if (lf and 0x80 != 0) table = readTable(b, p, 1 shl ((lf and 7) + 1)).also { p += it.size * 3 }
                    val interlaced = lf and 0x40 != 0
                    val minCode = u8()
                    val data = ByteArrayOutputStream()
                    while (true) { val n = u8(); if (n == 0) break; data.write(b, p, n); p += n }
                    val idx = lzwDecode(data.toByteArray(), minCode, fw * fh)
                    val before = if (dispose == 3) canvas.pixels.copyOf() else null
                    val tbl = table ?: IntArray(256) { Rgba.argb(255, it, it, it) }
                    val rows = if (interlaced) interlaceOrder(fh) else IntArray(fh) { it }
                    for (r in 0 until fh) {
                        val y = fy + rows[r]
                        if (y !in 0 until h) continue
                        for (x in 0 until fw) {
                            val cx = fx + x
                            if (cx !in 0 until w) continue
                            val ci = idx[r * fw + x].toInt() and 0xFF
                            if (ci == transparent || ci >= tbl.size) continue
                            canvas[cx, y] = tbl[ci]
                        }
                    }
                    frames += Rgba(w, h, canvas.pixels.copyOf())
                    delays += if (delay < 20) 100 else delay
                    when (dispose) {
                        2 -> for (y in max(0, fy) until min(h, fy + fh)) for (x in max(0, fx) until min(w, fx + fw)) canvas[x, y] = 0
                        3 -> before?.copyInto(canvas.pixels)
                    }
                    delay = 100; transparent = -1; dispose = 0
                }
                0x3B -> break
                else -> break
            }
        }
        @Suppress("UNUSED_VARIABLE") val unused = bgIndex
        return if (frames.isEmpty()) null else ClipFrames(frames, delays)
    }

    private fun readTable(b: ByteArray, at: Int, n: Int): IntArray = IntArray(n) { i ->
        val o = at + i * 3
        Rgba.argb(255, b[o].toInt() and 0xFF, b[o + 1].toInt() and 0xFF, b[o + 2].toInt() and 0xFF)
    }

    private fun interlaceOrder(h: Int): IntArray {
        val order = ArrayList<Int>(h)
        for ((start, step) in listOf(0 to 8, 4 to 8, 2 to 4, 1 to 2)) { var y = start; while (y < h) { order += y; y += step } }
        return order.toIntArray()
    }

    private fun lzwDecode(data: ByteArray, minCode: Int, pixels: Int): ByteArray {
        val out = ByteArray(pixels)
        if (minCode !in 2..11) return out
        val clear = 1 shl minCode
        val eoi = clear + 1
        val prefix = IntArray(4096); val suffix = ByteArray(4096); val lengths = IntArray(4096)
        for (i in 0 until clear) { suffix[i] = i.toByte(); lengths[i] = 1; prefix[i] = -1 }
        var codeSize = minCode + 1
        var next = eoi + 1
        var old = -1
        var pos = 0
        var bitBuf = 0; var bitCnt = 0; var ip = 0
        val stack = ByteArray(4097)
        fun firstByte(code: Int): Byte { var c = code; while (prefix[c] >= 0) c = prefix[c]; return suffix[c] }
        while (pos < pixels) {
            while (bitCnt < codeSize) {
                if (ip >= data.size) return out
                bitBuf = bitBuf or ((data[ip++].toInt() and 0xFF) shl bitCnt); bitCnt += 8
            }
            val code = bitBuf and ((1 shl codeSize) - 1)
            bitBuf = bitBuf ushr codeSize; bitCnt -= codeSize
            if (code == clear) { codeSize = minCode + 1; next = eoi + 1; old = -1; continue }
            if (code == eoi) break
            val cur: Int
            if (old < 0) {
                if (code >= clear) break
                out[pos++] = suffix[code]; old = code; continue
            }
            if (code < next) {
                cur = code
                if (next < 4096) { prefix[next] = old; suffix[next] = firstByte(code); lengths[next] = lengths[old] + 1; next++ }
            } else if (code == next && next < 4096) {
                prefix[next] = old; suffix[next] = firstByte(old); lengths[next] = lengths[old] + 1; next++
                cur = code
            } else break
            // Write the string for cur.
            var c = cur; var sp = 0
            while (c >= 0 && sp < stack.size) { stack[sp++] = suffix[c]; c = prefix[c] }
            while (sp > 0 && pos < pixels) out[pos++] = stack[--sp]
            old = cur
            if (next >= (1 shl codeSize) && codeSize < 12) codeSize++
        }
        return out
    }
}
