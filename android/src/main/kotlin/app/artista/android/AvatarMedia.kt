package app.artista.android

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import app.artista.core.ClipFrames
import app.artista.core.Rgba
import java.io.File
import java.io.IOException

/** Avatar pictures and clips on Android: Bitmap decoding, H.264 MP4 with MediaCodec, frames with MediaMetadataRetriever. */
object AvatarMedia {

    fun decodeImage(file: File, maxSide: Int = 2048): Rgba? {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, opts)
        if (opts.outWidth <= 0) return null
        var sample = 1
        while (maxOf(opts.outWidth, opts.outHeight) / (sample * 2) >= maxSide) sample *= 2
        val bmp = BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }) ?: return null
        return bmp.toRgba().also { bmp.recycle() }
    }

    fun Bitmap.toRgba(): Rgba {
        val b = if (config == Bitmap.Config.ARGB_8888) this else copy(Bitmap.Config.ARGB_8888, false)
        val px = IntArray(b.width * b.height)
        b.getPixels(px, 0, b.width, 0, 0, b.width, b.height)
        return Rgba(b.width, b.height, px)
    }

    fun Rgba.toBitmap(): Bitmap = Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)

    /** True when the phone has an H.264 encoder that takes flexible YUV input. */
    val canEncodeMp4: Boolean by lazy {
        runCatching {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { info ->
                info.isEncoder && info.supportedTypes.any { it.equals(MediaFormat.MIMETYPE_VIDEO_AVC, true) } &&
                    info.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC).colorFormats.contains(MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            }
        }.getOrDefault(false)
    }

    /** Square looping clip as H.264 MP4, like Muse's (writes YUV planes through MediaCodec's input images). */
    fun encodeMp4(frames: List<Rgba>, fps: Int, out: File) {
        val w = frames[0].width
        val h = frames[0].height
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            setInteger(MediaFormat.KEY_BIT_RATE, w * h * fps / 6)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        out.delete()
        val muxer = MediaMuxer(out.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var track = -1
        var muxing = false
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            val info = MediaCodec.BufferInfo()
            var next = 0
            var inputDone = false
            var outputDone = false
            val deadline = System.currentTimeMillis() + 120_000
            while (!outputDone) {
                if (System.currentTimeMillis() > deadline) throw IOException("El codificador de vídeo no responde.")
                if (!inputDone) {
                    val i = codec.dequeueInputBuffer(10_000)
                    if (i >= 0) {
                        val pts = next * 1_000_000L / fps
                        if (next >= frames.size) {
                            codec.queueInputBuffer(i, 0, 0, pts, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            val img = codec.getInputImage(i) ?: throw IOException("Sin imagen de entrada del codificador.")
                            writeYuv(frames[next], img)
                            codec.queueInputBuffer(i, 0, w * h * 3 / 2, pts, 0)
                            next++
                        }
                    }
                }
                val o = codec.dequeueOutputBuffer(info, 10_000)
                when {
                    o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> { track = muxer.addTrack(codec.outputFormat); muxer.start(); muxing = true }
                    o >= 0 -> {
                        val buf = codec.getOutputBuffer(o)
                        if (buf != null && info.size > 0 && muxing && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                            buf.position(info.offset); buf.limit(info.offset + info.size)
                            muxer.writeSampleData(track, buf, info)
                        }
                        codec.releaseOutputBuffer(o, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                    }
                }
            }
        } finally {
            runCatching { codec.stop() }
            codec.release()
            runCatching { if (muxing) muxer.stop() }
            muxer.release()
        }
        if (!out.isFile || out.length() == 0L) throw IOException("No se pudo crear el MP4.")
    }

    private fun writeYuv(f: Rgba, img: android.media.Image) {
        val w = f.width; val h = f.height
        val planes = img.planes
        val y = planes[0]; val u = planes[1]; val v = planes[2]
        val yb = y.buffer; val ub = u.buffer; val vb = v.buffer
        for (row in 0 until h) for (col in 0 until w) {
            val c = f.pixels[row * w + col]
            val r = (c shr 16) and 0xFF; val g = (c shr 8) and 0xFF; val b = c and 0xFF
            yb.put(row * y.rowStride + col * y.pixelStride, (((66 * r + 129 * g + 25 * b + 128) shr 8) + 16).toByte())
            if (row % 2 == 0 && col % 2 == 0) {
                val cu = ((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128
                val cv = ((112 * r - 94 * g - 18 * b + 128) shr 8) + 128
                ub.put((row / 2) * u.rowStride + (col / 2) * u.pixelStride, cu.coerceIn(0, 255).toByte())
                vb.put((row / 2) * v.rowStride + (col / 2) * v.pixelStride, cv.coerceIn(0, 255).toByte())
            }
        }
    }

    /** Frames of a video clip, at about 15 fps, scaled to maxSide. */
    fun decodeVideo(file: File, maxSide: Int, maxFrames: Int): ClipFrames? {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(file.absolutePath)
            val count = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)?.toIntOrNull() ?: 0
            val durMs = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            if (count <= 0 || durMs <= 0) {
                val bmp = r.getFrameAtTime(0) ?: return null
                return ClipFrames(listOf(scaled(bmp, maxSide).toRgba()), listOf(1000))
            }
            val srcFps = count * 1000.0 / durMs
            val step = maxOf(1, Math.round(srcFps / 15.0).toInt())
            val indices = (0 until count step step).take(maxFrames)
            val params = MediaMetadataRetriever.BitmapParams().apply { preferredConfig = Bitmap.Config.ARGB_8888 }
            val frames = indices.mapNotNull { i -> runCatching { r.getFrameAtIndex(i, params) }.getOrNull()?.let { scaled(it, maxSide).toRgba() } }
            if (frames.isEmpty()) return null
            val delay = (step * 1000.0 / srcFps).toInt().coerceAtLeast(20)
            return ClipFrames(frames, List(frames.size) { delay })
        } catch (_: Exception) {
            return null
        } finally {
            runCatching { r.release() }
        }
    }

    private fun scaled(b: Bitmap, maxSide: Int): Bitmap {
        if (maxSide <= 0 || maxOf(b.width, b.height) <= maxSide) return b
        val s = maxSide.toFloat() / maxOf(b.width, b.height)
        return Bitmap.createScaledBitmap(b, (b.width * s).toInt().coerceAtLeast(1), (b.height * s).toInt().coerceAtLeast(1), true)
    }
}
