package app.artista.core

import java.io.File

/** Everything that differs between Android, Windows and Linux. */
interface Platform {
    val os: OsKind
    /** Where downloaded image models live. */
    val modelsDir: File
    /** Where generated images are written before [onImageSaved]. */
    val outputDir: File
    /** Scratch and settings directory. */
    val dataDir: File

    /**
     * stable-diffusion.cpp CLI builds, best first (e.g. Snapdragon OpenCL+Hexagon build, then Vulkan build,
     * then a CPU-only build for PCs without a Vulkan loader). Missing files are skipped.
     */
    fun sdExecutables(): List<File>
    /** llama.cpp server executable (prompt agent). */
    fun llamaServerExecutable(): File
    /** The bundled prompt LLM, ready to be opened by path (Android copies it out of the APK first). */
    fun promptModel(): File?
    /** Make the bundled prompt LLM available on disk. Called once at startup. */
    fun preparePromptModel(onProgress: (Float) -> Unit) {}

    /** Extra environment for native processes (library paths, OpenCL loader hints…). */
    fun processEnvironment(): Map<String, String> = emptyMap()

    fun hardware(): HardwareInfo

    /** Called after an image is written (Android publishes it to the gallery). */
    fun onImageSaved(file: File) {}

    // ---------- Avatars ----------

    /** Where avatars (Muse packs) are kept. */
    val avatarsDir: File get() = File(dataDir, "avatares")

    /** Decodes a PNG, JPEG or WebP picture (the first frame for animated ones); null if unreadable. */
    fun decodeImage(file: File): Rgba? = null

    /** An H.264 MP4 writer (square frames, looping avatar clips), or null when this device has none: then GIF is used. */
    fun mp4Encoder(): ((frames: List<Rgba>, fps: Int, out: File) -> Unit)? = null

    /** Frames of a video clip (MP4/WebM) for the live avatar; null when it cannot be decoded here. */
    fun decodeVideo(file: File, maxSide: Int, maxFrames: Int): ClipFrames? = null
}

enum class OsKind { ANDROID, WINDOWS, LINUX, MAC }

data class HardwareInfo(
    val os: OsKind,
    val deviceName: String,
    val cpuName: String,
    val cpuCores: Int,
    val totalRamBytes: Long,
    /** e.g. "Qualcomm", "Google", "Samsung" (Android SoC manufacturer) or empty. */
    val socManufacturer: String = "",
    /** e.g. "SM8750", "Tensor G3", "s5e9925". */
    val socModel: String = "",
    /** Best-effort GPU name: "Adreno", "Mali-G715", "Xclipse 920", or a desktop GPU string. */
    val gpuName: String = "",
) {
    val ramGb: Double get() = totalRamBytes / 1_073_741_824.0

    val gpuVendor: GpuVendor
        get() {
            val all = "$gpuName $socManufacturer $socModel".lowercase()
            return when {
                "adreno" in all || "qualcomm" in all || Regex("\\bsm\\d{4}").containsMatchIn(all) -> GpuVendor.ADRENO
                "xclipse" in all || "s5e9925" in all || "exynos 2200" in all || "s5e9945" in all -> GpuVendor.XCLIPSE
                "mali" in all || "tensor" in all || "immortalis" in all -> GpuVendor.MALI
                "nvidia" in all || "geforce" in all || "rtx" in all -> GpuVendor.NVIDIA
                "amd" in all || "radeon" in all -> GpuVendor.AMD
                "intel" in all -> GpuVendor.INTEL
                else -> GpuVendor.UNKNOWN
            }
        }
}

enum class GpuVendor { ADRENO, MALI, XCLIPSE, NVIDIA, AMD, INTEL, UNKNOWN }
