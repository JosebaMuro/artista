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

    /**
     * True when a finished image is clearly broken (all black or one flat colour). Some mobile GPU
     * drivers produce NaNs instead of crashing; the controller then falls back to the next backend.
     * Platforms that cannot decode PNGs cheaply keep the default.
     */
    fun imageLooksBroken(file: File): Boolean = false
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
    /**
     * CPU feature flags as printed in /proc/cpuinfo ("asimddp", "i8mm", "fphp"…). Empty means unknown,
     * which is treated as a modern CPU so nothing regresses where detection is not available.
     */
    val cpuFeatures: Set<String> = emptySet(),
) {
    val ramGb: Double get() = totalRamBytes / 1_073_741_824.0

    val gpuVendor: GpuVendor
        get() {
            val all = "$gpuName $socManufacturer $socModel".lowercase()
            return when {
                "adreno" in all || "qualcomm" in all || Regex("\\bsm\\d{4}").containsMatchIn(all) -> GpuVendor.ADRENO
                "xclipse" in all || "s5e9925" in all || "exynos 2200" in all || "s5e9945" in all -> GpuVendor.XCLIPSE
                "mali" in all || "tensor" in all || "immortalis" in all -> GpuVendor.MALI
                "powervr" in all || "img bxm" in all || "img dxt" in all -> GpuVendor.POWERVR
                "nvidia" in all || "geforce" in all || "rtx" in all -> GpuVendor.NVIDIA
                "amd" in all || "radeon" in all -> GpuVendor.AMD
                "intel" in all -> GpuVendor.INTEL
                else -> GpuVendor.UNKNOWN
            }
        }
}

enum class GpuVendor { ADRENO, MALI, XCLIPSE, POWERVR, NVIDIA, AMD, INTEL, UNKNOWN }
