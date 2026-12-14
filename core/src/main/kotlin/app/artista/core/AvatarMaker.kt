package app.artista.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.zip.CRC32
import java.util.zip.Deflater
import kotlin.coroutines.coroutineContext

enum class ClipFormat(val ext: String, val size: Int, val fps: Int, val label: String) {
    GIF("gif", 320, 15, "GIF"),
    MP4("mp4", 480, 25, "MP4 (como Muse)"),
}

/**
 * Creates and re-animates avatars from a picture, like Infinito Avatares: the still is saved as a 720 px
 * square PNG and every state gets a looping clip. [poses] optionally gives a different picture for some
 * states (Artista draws them with its own image model, img2img from the still).
 */
class AvatarMaker(private val platform: Platform, val store: AvatarStore) {

    /** MP4 when this device can encode H.264 (Android's MediaCodec, or ffmpeg on a PC); GIF otherwise. */
    fun defaultFormat(): ClipFormat = if (platform.mp4Encoder() != null) ClipFormat.MP4 else ClipFormat.GIF

    fun formats(): List<ClipFormat> = listOfNotNull(ClipFormat.MP4.takeIf { platform.mp4Encoder() != null }, ClipFormat.GIF)

    suspend fun create(
        src: Rgba,
        name: String,
        format: ClipFormat,
        source: String,
        poses: Map<String, Rgba> = emptyMap(),
        progress: (String) -> Unit = {},
    ): Avatar = withContext(Dispatchers.Default) {
        val n = name.trim().ifEmpty { "Mi avatar" }.take(60)
        store.dir.mkdirs()
        val id = store.newId(n)
        val folder = store.folder(id)
        File(folder, "animations").mkdirs()
        var ok = false
        try {
            progress("Guardando la imagen…")
            PngWriter.write(AvatarAnimator.squareBase(src, 720), File(folder, "avatar.png"))
            var a = store.save(Avatar(id = id, name = n, still = "avatar.png", source = source))
            a = animate(a, src, AvatarAnimator.clipStates, format, poses, progress)
            ok = true
            a
        } finally {
            if (!ok) folder.deleteRecursively()
        }
    }

    /** Makes (or remakes) the clips of the given states from [src]. */
    suspend fun animate(
        avatar: Avatar,
        src: Rgba,
        states: List<String>,
        format: ClipFormat,
        poses: Map<String, Rgba> = emptyMap(),
        progress: (String) -> Unit = {},
    ): Avatar = withContext(Dispatchers.Default) {
        val encoder = if (format == ClipFormat.MP4) platform.mp4Encoder() ?: throw IOException("Este dispositivo no puede crear MP4; elige GIF.") else null
        val size = format.size
        val fps = format.fps
        val bg = AvatarAnimator.borderColor(AvatarAnimator.squareBase(src, 128))
        var plain: Rgba? = null
        var a = avatar
        File(store.folder(a.id), "animations").mkdirs()
        for (st in states) {
            if (!AvatarAnimator.hasMotion(st)) continue
            coroutineContext.ensureActive()
            progress("Animando «${AvatarStore.label[st] ?: st}»…")
            val base = poses[st]?.let { p -> AvatarAnimator.squareBase(p, size).also(AvatarAnimator::featherEdges) }
                ?: plain ?: AvatarAnimator.squareBase(src, size).also(AvatarAnimator::featherEdges).also { plain = it }
            val frames = AvatarAnimator.renderClip(base, st, size, fps, bg)
            val rel = "animations/" + st.replace('_', '-') + "." + format.ext
            val out = store.file(a.id, rel)
            val tmp = File(out.parentFile, out.name + ".tmp." + format.ext)
            if (encoder != null) encoder(frames, fps, tmp) else tmp.writeBytes(GifCodec.encode(frames, fps))
            out.delete()
            if (!tmp.renameTo(out)) throw IOException("No pude guardar ${out.name}")
            val old = a.states[st]
            a = a.copy(states = a.states + (st to rel))
            if (old != null && old != rel) store.removeIfUnused(a, old)
        }
        val saved = store.save(a)
        saved
    }

    /** The still picture of an avatar (or the first frame of its idle clip). */
    suspend fun stillImage(a: Avatar): Rgba = withContext(Dispatchers.IO) {
        for (rel in listOfNotNull(a.still, a.clip("idle"))) {
            val f = runCatching { store.file(a.id, rel) }.getOrNull() ?: continue
            if (!f.isFile) continue
            platform.decodeImage(f)?.let { return@withContext it }
            loadClip(f, 720, 1)?.let { return@withContext it.frames[0] }
        }
        throw IOException("No puedo leer la imagen de este avatar: cámbiala por una PNG, JPG o WebP.")
    }

    /** Frames of a clip for previews: GIFs are decoded here, videos by the platform. */
    fun loadClip(f: File, maxSide: Int, maxFrames: Int = 200): ClipFrames? {
        if (!f.isFile) return null
        if (f.extension.equals("gif", true)) {
            val c = GifCodec.decode(f.readBytes(), maxFrames) ?: return null
            return if (maxSide > 0 && c.width > maxSide) ClipFrames(c.frames.map { scaleDown(it, maxSide) }, c.delaysMs) else c
        }
        return platform.decodeVideo(f, maxSide, maxFrames) ?: platform.decodeImage(f)?.let { ClipFrames(listOf(scaleDown(it, maxSide)), listOf(1000)) }
    }

    fun setStill(id: String, picture: File): Avatar {
        val img = platform.decodeImage(picture) ?: throw IOException("No puedo leer esa imagen (usa PNG, JPG o WebP).")
        val a = store.load(id)
        val tmp = store.file(id, "avatar.png.tmp")
        PngWriter.write(AvatarAnimator.squareBase(img, 720), tmp)
        val dst = store.file(id, "avatar.png")
        dst.delete(); tmp.renameTo(dst)
        val old = a.still
        val updated = a.copy(still = "avatar.png")
        if (old != null && old != "avatar.png") store.removeIfUnused(updated, old)
        return store.save(updated)
    }

    companion object {
        fun scaleDown(img: Rgba, maxSide: Int): Rgba {
            if (maxSide <= 0 || maxOf(img.width, img.height) <= maxSide) return img
            val s = maxSide.toDouble() / maxOf(img.width, img.height)
            val w = (img.width * s).toInt().coerceAtLeast(1)
            val h = (img.height * s).toInt().coerceAtLeast(1)
            val out = Rgba(w, h)
            for (y in 0 until h) for (x in 0 until w) {
                out[x, y] = img[((x + .5) / s).toInt().coerceAtMost(img.width - 1), ((y + .5) / s).toInt().coerceAtMost(img.height - 1)]
            }
            return out
        }
    }
}

/** Minimal PNG writer (RGBA, 8 bit), so saving stills needs no platform code. */
object PngWriter {
    fun encode(img: Rgba): ByteArray {
        val raw = ByteArray((img.width * 4 + 1) * img.height)
        var p = 0
        for (y in 0 until img.height) {
            raw[p++] = 0
            for (x in 0 until img.width) {
                val c = img[x, y]
                raw[p++] = c.red().toByte(); raw[p++] = c.green().toByte(); raw[p++] = c.blue().toByte(); raw[p++] = c.alpha().toByte()
            }
        }
        val def = Deflater(6)
        def.setInput(raw); def.finish()
        val z = ByteArrayOutputStream()
        val buf = ByteArray(65536)
        while (!def.finished()) { val n = def.deflate(buf); z.write(buf, 0, n) }
        def.end()
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 13, 10, 26, 10))
        val ihdr = ByteArrayOutputStream().apply {
            be32(this, img.width); be32(this, img.height); write(8); write(6); write(0); write(0); write(0)
        }.toByteArray()
        chunk(out, "IHDR", ihdr)
        chunk(out, "IDAT", z.toByteArray())
        chunk(out, "IEND", ByteArray(0))
        return out.toByteArray()
    }

    fun write(img: Rgba, f: File) { f.parentFile?.mkdirs(); f.writeBytes(encode(img)) }

    private fun be32(o: ByteArrayOutputStream, v: Int) { o.write(v ushr 24 and 0xFF); o.write(v ushr 16 and 0xFF); o.write(v ushr 8 and 0xFF); o.write(v and 0xFF) }

    private fun chunk(o: ByteArrayOutputStream, type: String, data: ByteArray) {
        be32(o, data.size)
        val t = type.toByteArray()
        o.write(t); o.write(data)
        val crc = CRC32(); crc.update(t); crc.update(data)
        be32(o, crc.value.toInt())
    }
}
