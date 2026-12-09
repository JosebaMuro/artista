package app.artista.android

import android.app.ActivityManager
import android.content.ContentValues
import android.content.Context
import android.graphics.BitmapFactory
import android.opengl.EGL14
import android.opengl.GLES20
import android.os.Build
import android.provider.MediaStore
import app.artista.core.Catalog
import app.artista.core.CpuLevel
import app.artista.core.DeviceProfile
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
        // ARMv8.0 cores (Cortex-A53/A73 era) lack the dot-product instructions the main builds use:
        // they would die with SIGILL, so they only get the baseline CPU build.
        if (DeviceProfile.cpuLevel(hw) != CpuLevel.BASELINE) {
            // Snapdragon build: OpenCL (Adreno) + Hexagon NPU. Only useful on Qualcomm SoCs.
            if (hw.socManufacturer.contains("qualcomm", true) || hw.gpuName.contains("adreno", true) || DeviceProfile.qualcommPart(hw) > 0) {
                list += File(libDir, "libartista_sd_qcom.so")
            }
            // Vulkan + CPU: every other GPU (Mali, Immortalis, Xclipse, PowerVR) and Adreno fallback.
            list += File(libDir, "libartista_sd_vulkan.so")
        }
        // Baseline ARMv8.0 CPU build: always last, so any arm64 phone can generate something.
        list += File(libDir, "libartista_sd_compat.so")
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
        "LD_LIBRARY_PATH" to (listOf(libDir.absolutePath, "/vendor/lib64", "/vendor/lib64/egl", "/system/vendor/lib64", "/system/lib64") + maliSocLibDirs()).joinToString(":"),
        // Hexagon NPU: where the DSP loads the ggml-htp skeleton libraries from.
        "ADSP_LIBRARY_PATH" to "${libDir.absolutePath};/vendor/dsp/cdsp;/vendor/lib/rfsa/adsp;/system/lib/rfsa/adsp;/dsp",
        "TMPDIR" to ctx.cacheDir.absolutePath,
        "HOME" to ctx.filesDir.absolutePath,
    )

    override fun hardware(): HardwareInfo = hw

    /**
     * Some Mali vendors keep the GPU driver in a per-SoC subdirectory (libGLES_mali.so is a symlink
     * into /vendor/lib64/egl/<soc>/). Its dependencies are only found if that directory is searched too.
     */
    private fun maliSocLibDirs(): List<String> = try {
        val link = File("/vendor/lib64/egl/libGLES_mali.so")
        val dir = if (link.exists()) link.canonicalFile.parentFile else null
        if (dir != null && dir.path != "/vendor/lib64/egl") listOf(dir.path, "/vendor/lib64/${dir.name}") else emptyList()
    } catch (_: Exception) {
        emptyList()
    }

    /** Flat or black output means the GPU driver produced NaNs: let the controller try the next backend. */
    override fun imageLooksBroken(file: File): Boolean = try {
        val bmp = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = 8 })
        if (bmp == null) true else {
            var min = 255
            var max = 0
            for (y in 0 until bmp.height step 2) for (x in 0 until bmp.width step 2) {
                val c = bmp.getPixel(x, y)
                val l = ((c shr 16 and 0xFF) * 3 + (c shr 8 and 0xFF) * 6 + (c and 0xFF)) / 10
                if (l < min) min = l
                if (l > max) max = l
            }
            bmp.recycle()
            max - min < 4
        }
    } catch (_: Throwable) {
        false
    }

    private fun detectHardware(): HardwareInfo {
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mi = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        // Build.SOC_* exists from Android 12; older phones expose the same through system properties.
        val socMan = (if (Build.VERSION.SDK_INT >= 31) Build.SOC_MANUFACTURER else null)?.takeIf { it.isNotBlank() && it != Build.UNKNOWN }
            ?: getprop("ro.soc.manufacturer").ifEmpty { if (Build.HARDWARE.startsWith("qcom", true)) "Qualcomm" else "" }
        val socModel = (if (Build.VERSION.SDK_INT >= 31) Build.SOC_MODEL else null)?.takeIf { it.isNotBlank() && it != Build.UNKNOWN }
            ?: listOf("ro.soc.model", "ro.chipname", "ro.hardware.chipname", "ro.board.platform").map(::getprop).firstOrNull { it.isNotEmpty() }
            ?: ""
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
            cpuFeatures = cpuFeatures(),
        )
    }

    /** "Features" line of /proc/cpuinfo: asimddp (dotprod), i8mm, fphp… Empty if unreadable. */
    private fun cpuFeatures(): Set<String> = try {
        File("/proc/cpuinfo").readLines()
            .firstOrNull { it.startsWith("Features", ignoreCase = true) }
            ?.substringAfter(':')?.trim()?.split(Regex("\\s+"))?.toSet().orEmpty()
    } catch (_: Exception) {
        emptySet()
    }

    private fun getprop(key: String): String = try {
        val p = ProcessBuilder("getprop", key).redirectErrorStream(true).start()
        p.inputStream.bufferedReader().readText().trim().also { p.waitFor() }
    } catch (_: Exception) {
        ""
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
}
