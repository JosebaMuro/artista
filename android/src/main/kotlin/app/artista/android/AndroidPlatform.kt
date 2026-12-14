package app.artista.android

import android.app.ActivityManager
import android.content.ContentValues
import android.content.Context
import android.opengl.EGL14
import android.opengl.GLES20
import android.os.Build
import android.provider.MediaStore
import app.artista.core.Catalog
import app.artista.core.ClipFrames
import app.artista.core.Rgba
import app.artista.core.HardwareInfo
import app.artista.core.OsKind
import app.artista.core.Platform
import java.io.File

class AndroidPlatform(private val ctx: Context) : Platform {
    override val os = OsKind.ANDROID
    override val modelsDir: File = File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "models").apply { mkdirs() }
    override val outputDir: File = File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "images").apply { mkdirs() }
    override val dataDir: File = ctx.filesDir

    private val libDir = File(ctx.applicationInfo.nativeLibraryDir)
    private val hw by lazy { detectHardware() }

    override fun sdExecutables(): List<File> {
        val list = mutableListOf<File>()
        // Snapdragon build: OpenCL (Adreno) + Hexagon NPU. Only useful on Qualcomm SoCs.
        if (hw.socManufacturer.contains("qualcomm", true) || hw.gpuName.contains("adreno", true)) {
            list += File(libDir, "libartista_sd_qcom.so")
        }
        list += File(libDir, "libartista_sd_vulkan.so")
        return list
    }

    override fun llamaServerExecutable() = File(libDir, "libartista_llama_server.so")

    private val llmFile = File(ctx.filesDir, "llm/${Catalog.PROMPT_LLM_FILE}")
    override fun promptModel(): File? = llmFile.takeIf { it.isFile }

    override fun preparePromptModel(onProgress: (Float) -> Unit) {
        val asset = "llm/${Catalog.PROMPT_LLM_FILE}"
        val size = try { ctx.assets.openFd(asset).use { it.length } } catch (_: Exception) { -1L }
        if (size <= 0) return // build without the bundled LLM: rule-based prompts only
        if (llmFile.isFile && llmFile.length() == size) return
        llmFile.parentFile?.mkdirs()
        val tmp = File(llmFile.path + ".tmp")
        ctx.assets.open(asset).use { input ->
            tmp.outputStream().use { out ->
                val buf = ByteArray(1 shl 20)
                var done = 0L
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    done += n
                    onProgress(done.toFloat() / size)
                }
            }
        }
        tmp.renameTo(llmFile)
    }

    override fun processEnvironment(): Map<String, String> = mapOf(
        // Vendor OpenCL / FastRPC libraries live in /vendor; our own .so files in nativeLibraryDir.
        "LD_LIBRARY_PATH" to "${libDir.absolutePath}:/vendor/lib64:/system/vendor/lib64:/system/lib64",
        // Hexagon NPU: where the DSP loads the ggml-htp skeleton libraries from.
        "ADSP_LIBRARY_PATH" to "${libDir.absolutePath};/vendor/dsp/cdsp;/vendor/lib/rfsa/adsp;/system/lib/rfsa/adsp;/dsp",
        "TMPDIR" to ctx.cacheDir.absolutePath,
        "HOME" to ctx.filesDir.absolutePath,
    )

    override fun hardware(): HardwareInfo = hw

    private fun detectHardware(): HardwareInfo {
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mi = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        val socMan = Build.SOC_MANUFACTURER ?: ""
        val socModel = Build.SOC_MODEL ?: ""
        val gpu = glRenderer() ?: when {
            socMan.contains("qualcomm", true) || socModel.startsWith("SM", true) -> "Adreno"
            socMan.contains("google", true) -> "Mali (Tensor)"
            socModel.contains("s5e9925", true) -> "Xclipse 920"
            else -> ""
        }
        return HardwareInfo(
            os = OsKind.ANDROID,
            deviceName = "${Build.MANUFACTURER} ${Build.MODEL}",
            cpuName = Build.HARDWARE ?: "",
            cpuCores = Runtime.getRuntime().availableProcessors(),
            totalRamBytes = mi.totalMem,
            socManufacturer = socMan,
            socModel = socModel,
            gpuName = gpu,
        )
    }

    /** GPU name via a throwaway 1x1 EGL context ("Adreno (TM) 830", "Mali-G715", "Samsung Xclipse 920"). */
    private fun glRenderer(): String? = try {
        val dpy = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val ver = IntArray(2)
        EGL14.eglInitialize(dpy, ver, 0, ver, 1)
        val cfgs = arrayOfNulls<android.opengl.EGLConfig>(1)
        val n = IntArray(1)
        EGL14.eglChooseConfig(dpy, intArrayOf(EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT, EGL14.EGL_NONE), 0, cfgs, 0, 1, n, 0)
        val ctxGl = EGL14.eglCreateContext(dpy, cfgs[0], EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
        val surf = EGL14.eglCreatePbufferSurface(dpy, cfgs[0], intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
        EGL14.eglMakeCurrent(dpy, surf, surf, ctxGl)
        val r = GLES20.glGetString(GLES20.GL_RENDERER)
        EGL14.eglMakeCurrent(dpy, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        EGL14.eglDestroySurface(dpy, surf)
        EGL14.eglDestroyContext(dpy, ctxGl)
        EGL14.eglTerminate(dpy)
        r
    } catch (_: Throwable) {
        null
    }

    /** Publish to the gallery (Pictures/Artista); the private copy stays for the in-app gallery. */
    override fun onImageSaved(file: File) {
        try {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, file.name)
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Artista")
            }
            val uri = ctx.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return
            ctx.contentResolver.openOutputStream(uri)?.use { out -> file.inputStream().use { it.copyTo(out) } }
        } catch (_: Exception) {
        }
    }

    // ---------- Avatars ----------

    override fun decodeImage(file: File): Rgba? = AvatarMedia.decodeImage(file)

    override fun mp4Encoder(): ((List<Rgba>, Int, File) -> Unit)? =
        if (AvatarMedia.canEncodeMp4) AvatarMedia::encodeMp4 else null

    override fun decodeVideo(file: File, maxSide: Int, maxFrames: Int): ClipFrames? = AvatarMedia.decodeVideo(file, maxSide, maxFrames)
}
