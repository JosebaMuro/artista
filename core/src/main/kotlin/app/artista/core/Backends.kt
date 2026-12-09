package app.artista.core

/** A ggml device as printed by `sd-cli --list-devices` ("name<TAB>description"). */
data class Device(val name: String, val description: String, val executable: String = "") {
    val kind: DeviceKind
        get() {
            val n = name.lowercase()
            val d = description.lowercase()
            return when {
                n.startsWith("cuda") -> DeviceKind.CUDA
                n.startsWith("vulkan") -> DeviceKind.VULKAN
                "opencl" in n || "opencl" in d -> DeviceKind.OPENCL
                n.startsWith("rocm") || n.startsWith("hip") -> DeviceKind.HIP
                n.startsWith("htp") || "hexagon" in d -> DeviceKind.NPU
                n.startsWith("cpu") -> DeviceKind.CPU
                else -> DeviceKind.OTHER
            }
        }

    /** Software Vulkan drivers (llvmpipe/lavapipe/SwiftShader) are slower than ggml's own CPU code. */
    val isSoftware: Boolean
        get() = description.lowercase().let { "llvmpipe" in it || "lavapipe" in it || "swiftshader" in it }

    val label: String get() = "${kind.label} · $description".trimEnd(' ', '·')
}

enum class DeviceKind(val label: String) {
    CUDA("CUDA"), VULKAN("Vulkan"), OPENCL("OpenCL"), HIP("ROCm"), NPU("NPU Hexagon"), CPU("CPU"), OTHER("Otro")
}

object BackendSelector {
    fun parseDeviceList(output: String): List<Device> =
        output.lineSequence()
            .map { it.trim('\r', ' ') }
            .filter { it.contains('\t') }
            .map { line ->
                val (name, desc) = line.split('\t', limit = 2)
                Device(name.trim(), desc.trim())
            }
            .filter { it.name.isNotEmpty() && !it.name.contains(' ') }
            .toList()

    /**
     * Order in which backends are tried. The first one that produces an image is remembered.
     * CPU is always last, so every device can generate something.
     */
    fun candidates(hw: HardwareInfo, devices: List<Device>, tier: ModelTier? = null): List<String> {
        // NPU packages (Local Dream-style) go to the Hexagon NPU first; GPU/CPU stay as fallbacks.
        val npuFirst = if (tier?.npu == true) devices.filter { it.kind == DeviceKind.NPU }.map { it.name } else emptyList()
        return (npuFirst + gpuThenCpu(hw, devices)).distinct()
    }

    private fun gpuThenCpu(hw: HardwareInfo, devices: List<Device>): List<String> {
        // The Hexagon NPU backend is experimental in ggml: offered only as a manual choice.
        val hardware = devices.filter { it.kind != DeviceKind.CPU && it.kind != DeviceKind.NPU && !it.isSoftware }
        val ordered = when (hw.os) {
            OsKind.ANDROID -> when (hw.gpuVendor) {
                // Adreno: ggml's OpenCL backend is tuned for Adreno; Vulkan as second choice.
                GpuVendor.ADRENO -> hardware.sortedBy { if (it.kind == DeviceKind.OPENCL) 0 else 1 }
                // Mali (Tensor, MediaTek, Exynos), Xclipse (Exynos), PowerVR (Unisoc, some MediaTek) and
                // unknown GPUs: Vulkan only; ggml's OpenCL kernels target Adreno. A driver that crashes or
                // returns black images falls through to the CPU.
                else -> hardware.filter { it.kind == DeviceKind.VULKAN }
            }
            else -> hardware.sortedBy {
                when (it.kind) {
                    DeviceKind.CUDA -> 0
                    DeviceKind.HIP -> 1
                    DeviceKind.VULKAN -> 2
                    else -> 3
                }
            }
        }
        return (ordered.map { it.name } + "CPU").distinct()
    }
}
