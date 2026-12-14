package app.artista.core

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * A plain ARGB image (one Int per pixel, not premultiplied), so the avatar code stays in pure Kotlin and
 * runs the same on Android and on the desktop. Platforms convert it to and from their own bitmaps.
 */
class Rgba(val width: Int, val height: Int, val pixels: IntArray = IntArray(width * height)) {
    init { require(pixels.size == width * height) { "pixels size" } }

    operator fun get(x: Int, y: Int): Int = pixels[y * width + x]
    operator fun set(x: Int, y: Int, argb: Int) { pixels[y * width + x] = argb }

    fun fill(argb: Int) = pixels.fill(argb)

    companion object {
        fun argb(a: Int, r: Int, g: Int, b: Int): Int =
            (a.coerceIn(0, 255) shl 24) or (r.coerceIn(0, 255) shl 16) or (g.coerceIn(0, 255) shl 8) or b.coerceIn(0, 255)
    }
}

internal fun Int.alpha() = (this ushr 24) and 0xFF
internal fun Int.red() = (this shr 16) and 0xFF
internal fun Int.green() = (this shr 8) and 0xFF
internal fun Int.blue() = this and 0xFF

/**
 * Local avatar animation, ported from Infinito Avatares (avatar_anim.go): every state gets its own motion
 * (breathing at rest, swaying while thinking, sparkles while creating, a jump with confetti when done…)
 * drawn over a background taken from the picture's border. No AI and no network needed.
 */
object AvatarAnimator {
    /** States that get their own clip (connecting reuses idle, as Muse does). */
    val clipStates = listOf("waking", "idle", "working", "waiting_for_subagents", "making_something", "milestone_level_up")

    private const val DEFAULT_ACCENT = 0xFF5B3FD6.toInt()
    private const val GOLD = 0xFFFFD65A.toInt()
    private const val WHITE = 0xFFFFFFFF.toInt()

    data class Pose(val scale: Double = 1.0, val rot: Double = 0.0, val dx: Double = 0.0, val dy: Double = 0.0, val alpha: Double = 1.0)

    private class Motion(val seconds: Double, val pose: (Double) -> Pose, val overlay: ((Rgba, Double, Int) -> Unit)? = null)

    private fun ease(t: Double) = t * t * (3 - 2 * t)
    private val TAU = 2 * PI

    private val motions: Map<String, Motion> = mapOf(
        // At rest: breathes slowly and sways a little.
        "idle" to Motion(4.0, { t ->
            val s = sin(TAU * t)
            Pose(scale = 1 + .018 * s, rot = .012 * sin(TAU * t + 1), dy = -.008 * s)
        }),
        // Waking up: fades in, grows with a small bounce and settles.
        "waking" to Motion(2.4, { t ->
            if (t < .55) {
                val u = ease(t / .55)
                Pose(scale = .82 + .22 * u, dy = .06 * (1 - u), alpha = u)
            } else {
                val u = (t - .55) / .45
                Pose(scale = 1.04 - .04 * ease(u) + .01 * sin(TAU * u))
            }
        }, { d, t, ac -> if (t < .5) ring(d, .5, .5, .30 + .25 * t, 1 - 2 * t, ac) }),
        // Thinking: rocks from side to side and three dots appear.
        "working" to Motion(2.0, { t ->
            val s = sin(TAU * t)
            Pose(rot = .045 * s, dx = .012 * s, dy = -.012 * abs(cos(TAU * t)))
        }, { d, t, ac -> bubbleDots(d, t, ac) }),
        // Waiting for helpers: three satellites orbit around.
        "waiting_for_subagents" to Motion(3.0, { t ->
            Pose(scale = .97 + .01 * sin(2 * TAU * t), rot = .02 * sin(TAU * t))
        }, { d, t, ac ->
            for (k in 0 until 3) {
                val a = TAU * t + k * TAU / 3
                disc(d, .5 + .42 * cos(a), .5 + .42 * sin(a) * .35 + .08, .035, 1.0, ac)
            }
        }),
        // Making something: leans forward and sparkles fly out.
        "making_something" to Motion(2.5, { t ->
            val s = sin(TAU * t)
            Pose(scale = 1.02 + .02 * sin(2 * TAU * t), rot = .03 * s, dy = .01 * s)
        }, { d, t, _ ->
            for (k in 0 until 5) {
                val ph = (t + k / 5.0) % 1.0
                val a = k * 1.9 + ph * 1.2
                val r = .25 + .22 * ph
                star(d, .5 + r * cos(a), .55 - r * sin(a) * .9, .05 * (1 - ph) + .015, 1 - ph, GOLD)
            }
        }),
        // Done!: jumps, grows and confetti falls.
        "milestone_level_up" to Motion(2.4, { t ->
            val jump = if (t < .5) sin(PI * t / .5) else 0.0
            Pose(scale = 1 + .06 * jump, rot = .05 * sin(3 * TAU * t) * (1 - t), dy = -.09 * jump)
        }, { d, t, ac ->
            val cols = intArrayOf(0xFFFF6384.toInt(), 0xFFFFCD56.toInt(), 0xFF4BC0C0.toInt(), 0xFF36A2EB.toInt(), 0xFF9966FF.toInt(), ac)
            for (k in 0 until 26) {
                val x = (k * .381966 + .05) % 1.0
                val y = (t * 1.3 + k * .137) % 1.2 - .1
                rect(d, x + .02 * sin(10 * t + k), y, .018, .03, cols[k % cols.size])
            }
            if (t < .45) ring(d, .5, .5, .2 + .6 * t, 1 - t / .45, GOLD)
        }),
    )

    fun hasMotion(state: String) = state in motions

    /** Renders every frame of one state's loop. */
    fun renderClip(base: Rgba, state: String, size: Int, fps: Int, bg: Int, accent: Int = DEFAULT_ACCENT): List<Rgba> {
        val m = motions[state] ?: motions.getValue("idle")
        val nf = (m.seconds * fps).toInt().coerceAtLeast(1)
        return List(nf) { i ->
            val t = i.toDouble() / nf
            val f = Rgba(size, size)
            renderFrame(f, base, bg, m.pose(t))
            m.overlay?.invoke(f, t, accent)
            f
        }
    }

    // ---------- Base picture ----------

    /** Crops to a square (portraits: centred a bit higher, where the face usually is) and scales to size×size. */
    fun squareBase(src: Rgba, size: Int): Rgba {
        val w = src.width
        val h = src.height
        val side = min(w, h)
        val x0 = (w - side) / 2
        val y0 = if (h <= w) 0 else (h - side) / 5
        val dst = Rgba(size, size)
        val sc = side.toDouble() / size
        for (y in 0 until size) for (x in 0 until size) {
            dst[x, y] = sampleClamped(src, x0, y0, side, (x + .5) * sc - .5, (y + .5) * sc - .5)
        }
        return dst
    }

    private fun sampleClamped(src: Rgba, x0: Int, y0: Int, side: Int, fx0: Double, fy0: Double): Int {
        val fx = fx0.coerceIn(0.0, side - 1.0)
        val fy = fy0.coerceIn(0.0, side - 1.0)
        val ix = fx.toInt(); val iy = fy.toInt()
        val ax = fx - ix; val ay = fy - iy
        val ix2 = min(ix + 1, side - 1); val iy2 = min(iy + 1, side - 1)
        var a = 0.0; var r = 0.0; var g = 0.0; var b = 0.0
        fun add(px: Int, py: Int, wgt: Double) {
            val c = src[x0 + px, y0 + py]
            val ca = c.alpha() * wgt
            a += ca; r += c.red() * ca; g += c.green() * ca; b += c.blue() * ca
        }
        add(ix, iy, (1 - ax) * (1 - ay)); add(ix2, iy, ax * (1 - ay)); add(ix, iy2, (1 - ax) * ay); add(ix2, iy2, ax * ay)
        if (a <= 0) return 0
        return Rgba.argb((a + .5).toInt(), (r / a + .5).toInt(), (g / a + .5).toInt(), (b / a + .5).toInt())
    }

    /** Background colour of the clips: the median of the top border and the upper two thirds of the sides. */
    fun borderColor(img: Rgba): Int {
        val rs = ArrayList<Int>(); val gs = ArrayList<Int>(); val bs = ArrayList<Int>()
        fun add(x: Int, y: Int) {
            val c = img[x, y]
            if (c.alpha() < 128) return
            rs += c.red(); gs += c.green(); bs += c.blue()
        }
        for (x in 0 until img.width) add(x, 0)
        for (y in 0 until img.height * 2 / 3) { add(0, y); add(img.width - 1, y) }
        if (rs.isEmpty()) return 0xFFE7DEFF.toInt()
        fun med(v: ArrayList<Int>): Int { v.sort(); return v[v.size / 2] }
        return Rgba.argb(255, med(rs), med(gs), med(bs))
    }

    /** Fades the picture's edges so the square does not show over the background while it moves. */
    fun featherEdges(img: Rgba) {
        val n = img.width
        val f = n * .07
        for (y in 0 until n) for (x in 0 until n) {
            val d = min(min(x + .5, n - x - .5), min(y + .5, n - y - .5))
            if (d >= f) continue
            val k = ease(d / f)
            val c = img[x, y]
            img[x, y] = (((c.alpha() * k).toInt()) shl 24) or (c and 0xFFFFFF)
        }
    }

    // ---------- Frames ----------

    fun renderFrame(dst: Rgba, base: Rgba, bg: Int, p: Pose) {
        val n = dst.width
        val bsz = base.width
        dst.fill(bg or (0xFF shl 24))
        // The character takes 90 % of the frame to leave room for the motion.
        val sc = p.scale * .9 * n / bsz
        val c = cos(-p.rot); val s = sin(-p.rot)
        val cx = n / 2.0 + p.dx * n
        val cy = n / 2.0 + p.dy * n
        val half = bsz / 2.0
        val px = dst.pixels
        for (y in 0 until n) for (x in 0 until n) {
            val ux = (x + .5 - cx) / sc
            val uy = (y + .5 - cy) / sc
            val sx = ux * c - uy * s + half - .5
            val sy = ux * s + uy * c + half - .5
            if (sx < -1 || sy < -1 || sx > bsz || sy > bsz) continue
            val col = bilinear(base, sx, sy)
            val a = col.alpha() / 255.0 * p.alpha
            if (a <= 0) continue
            val i = y * n + x
            val d = px[i]
            px[i] = Rgba.argb(
                255,
                (col.red() * a + d.red() * (1 - a) + .5).toInt(),
                (col.green() * a + d.green() * (1 - a) + .5).toInt(),
                (col.blue() * a + d.blue() * (1 - a) + .5).toInt(),
            )
        }
    }

    private fun bilinear(src: Rgba, fx: Double, fy: Double): Int {
        val w = src.width
        val x0 = floor(fx).toInt(); val y0 = floor(fy).toInt()
        val ax = fx - x0; val ay = fy - y0
        var a = 0.0; var r = 0.0; var g = 0.0; var b = 0.0
        fun add(x: Int, y: Int, wgt: Double) {
            if (x < 0 || y < 0 || x >= w || y >= src.height) return
            val c = src[x, y]
            val ca = c.alpha() * wgt
            a += ca; r += c.red() * ca; g += c.green() * ca; b += c.blue() * ca
        }
        add(x0, y0, (1 - ax) * (1 - ay)); add(x0 + 1, y0, ax * (1 - ay)); add(x0, y0 + 1, (1 - ax) * ay); add(x0 + 1, y0 + 1, ax * ay)
        if (a <= 0) return 0
        return Rgba.argb((a + .5).toInt(), min(255.0, r / a + .5).toInt(), min(255.0, g / a + .5).toInt(), min(255.0, b / a + .5).toInt())
    }

    // ---------- Decorations (coordinates as a fraction of the side) ----------

    private fun blend(d: Rgba, x: Int, y: Int, c: Int, a0: Double) {
        if (x < 0 || y < 0 || x >= d.width || y >= d.height || a0 <= 0) return
        val a = min(1.0, a0)
        val o = d[x, y]
        d[x, y] = Rgba.argb(255, (c.red() * a + o.red() * (1 - a)).toInt(), (c.green() * a + o.green() * (1 - a)).toInt(), (c.blue() * a + o.blue() * (1 - a)).toInt())
    }

    private fun disc(d: Rgba, fx: Double, fy: Double, fr: Double, alpha: Double, c: Int) {
        val n = d.width.toDouble()
        val cx = fx * n; val cy = fy * n; val r = fr * n
        for (y in (cy - r - 1).toInt()..(cy + r + 1).toInt()) for (x in (cx - r - 1).toInt()..(cx + r + 1).toInt()) {
            val dd = hypot(x + .5 - cx, y + .5 - cy)
            blend(d, x, y, c, alpha * (r - dd + .5).coerceIn(0.0, 1.0))
        }
    }

    private fun ring(d: Rgba, fx: Double, fy: Double, fr: Double, alpha: Double, c: Int) {
        val n = d.width.toDouble()
        val cx = fx * n; val cy = fy * n; val r = fr * n
        val wdt = max(2.0, n / 90)
        for (y in (cy - r - wdt).toInt()..(cy + r + wdt).toInt()) for (x in (cx - r - wdt).toInt()..(cx + r + wdt).toInt()) {
            val dd = abs(hypot(x + .5 - cx, y + .5 - cy) - r)
            blend(d, x, y, c, alpha * (wdt / 2 - dd + .5).coerceIn(0.0, 1.0))
        }
    }

    private fun star(d: Rgba, fx: Double, fy: Double, fr: Double, alpha: Double, c: Int) {
        val n = d.width.toDouble()
        val cx = fx * n; val cy = fy * n; val r = fr * n
        for (y in (cy - r - 1).toInt()..(cy + r + 1).toInt()) for (x in (cx - r - 1).toInt()..(cx + r + 1).toInt()) {
            val ux = abs(x + .5 - cx) / r; val uy = abs(y + .5 - cy) / r
            // Four-pointed star: |x|^.5 + |y|^.5 <= 1.
            val v = sqrt(ux) + sqrt(uy)
            blend(d, x, y, c, alpha * ((1 - v) * r / 2 + .5).coerceIn(0.0, 1.0))
        }
    }

    private fun rect(d: Rgba, fx: Double, fy: Double, fw: Double, fh: Double, c: Int) {
        val n = d.width.toDouble()
        for (y in (fy * n).toInt() until ((fy + fh) * n).toInt()) for (x in (fx * n).toInt() until ((fx + fw) * n).toInt()) blend(d, x, y, c, 1.0)
    }

    private fun bubbleDots(d: Rgba, t: Double, ac: Int) {
        disc(d, .80, .17, .085, .92, WHITE)
        for (k in 0 until 3) {
            val ph = max(0.0, sin(TAU * (t - k * .15)))
            disc(d, .745 + k * .055, .17 - .02 * ph, .018, .5 + .5 * ph, ac)
        }
    }

    /** Frame delay in GIF hundredths of a second. */
    internal fun gifDelay(fps: Int) = round(100.0 / fps).toInt()
}
