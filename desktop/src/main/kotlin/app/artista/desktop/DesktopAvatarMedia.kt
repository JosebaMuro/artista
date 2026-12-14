package app.artista.desktop

import app.artista.core.ClipFrames
import app.artista.core.Rgba
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit

/** Avatar pictures and clips on Windows/Linux: Skia decodes PNG/JPEG/WebP; ffmpeg (if installed) does MP4. */
object DesktopAvatarMedia {
    private val bgra = { w: Int, h: Int -> ImageInfo(w, h, ColorType.BGRA_8888, ColorAlphaType.UNPREMUL) }

    fun decodeImage(file: File): Rgba? = runCatching {
        val img = Image.makeFromEncoded(file.readBytes())
        val bmp = Bitmap.makeFromImage(img)
        val bytes = bmp.readPixels(bgra(img.width, img.height), img.width * 4, 0, 0) ?: return null
        val px = IntArray(img.width * img.height)
        // BGRA bytes read as little-endian ints are exactly ARGB.
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asIntBuffer().get(px)
        Rgba(img.width, img.height, px)
    }.getOrNull()

    fun toSkiaImage(r: Rgba): Image {
        val bb = ByteBuffer.allocate(r.pixels.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        bb.asIntBuffer().put(r.pixels)
        return Image.makeRaster(bgra(r.width, r.height), bb.array(), r.width * 4)
    }

    /** ffmpeg from ARTISTA_FFMPEG or the PATH; avatars fall back to GIF without it. */
    val ffmpeg: String? by lazy {
        System.getenv("ARTISTA_FFMPEG")?.takeIf { File(it).canExecute() } ?: run {
            val exe = if (System.getProperty("os.name").lowercase().contains("win")) "ffmpeg.exe" else "ffmpeg"
            System.getenv("PATH").orEmpty().split(File.pathSeparatorChar).map { File(it, exe) }.firstOrNull { it.canExecute() }?.absolutePath
        }
    }

    fun encodeMp4(frames: List<Rgba>, fps: Int, out: File) {
        val ff = ffmpeg ?: throw IOException("Para MP4 hace falta ffmpeg; elige GIF.")
        val n = frames[0].width
        val p = ProcessBuilder(ff, "-y", "-loglevel", "error", "-f", "rawvideo", "-pix_fmt", "rgba", "-s", "${n}x${frames[0].height}",
            "-r", fps.toString(), "-i", "-", "-c:v", "libx264", "-preset", "veryfast", "-crf", "23", "-pix_fmt", "yuv420p",
            "-movflags", "+faststart", "-an", "-f", "mp4", out.absolutePath).redirectErrorStream(true).start()
        val buf = ByteArray(frames[0].pixels.size * 4)
        p.outputStream.use { os ->
            for (f in frames) {
                var i = 0
                for (c in f.pixels) {
                    buf[i++] = (c shr 16).toByte(); buf[i++] = (c shr 8).toByte(); buf[i++] = c.toByte(); buf[i++] = (c ushr 24).toByte()
                }
                os.write(buf)
            }
        }
        val log = p.inputStream.bufferedReader().readText()
        if (!p.waitFor(3, TimeUnit.MINUTES)) { p.destroyForcibly(); throw IOException("ffmpeg tardó demasiado") }
        if (p.exitValue() != 0) throw IOException("ffmpeg: ${log.takeLast(300)}")
    }

    /** Video frames at 15 fps, cropped square and scaled to maxSide (avatar clips are square). */
    fun decodeVideo(file: File, maxSide: Int, maxFrames: Int): ClipFrames? {
        val ff = ffmpeg ?: return null
        val s = if (maxSide > 0) maxSide else 480
        return try {
            val p = ProcessBuilder(ff, "-loglevel", "error", "-i", file.absolutePath,
                "-vf", "fps=15,crop=min(iw\\,ih):min(iw\\,ih),scale=$s:$s", "-frames:v", maxFrames.toString(),
                "-f", "rawvideo", "-pix_fmt", "bgra", "-").start()
            val err = Thread { p.errorStream.readBytes() }.apply { start() }
            val raw = ByteArrayOutputStream().also { p.inputStream.copyTo(it) }.toByteArray()
            p.waitFor(60, TimeUnit.SECONDS); err.join(1000)
            val size = s * s * 4
            val count = raw.size / size
            if (count == 0) return null
            val frames = List(count) { k ->
                val px = IntArray(s * s)
                ByteBuffer.wrap(raw, k * size, size).order(ByteOrder.LITTLE_ENDIAN).asIntBuffer().get(px)
                Rgba(s, s, px)
            }
            ClipFrames(frames, List(count) { 66 })
        } catch (_: Exception) { null }
    }
}
