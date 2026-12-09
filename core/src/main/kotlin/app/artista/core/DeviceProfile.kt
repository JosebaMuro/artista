package app.artista.core

/**
 * What a device can run, worked out once from [HardwareInfo].
 *
 * The idea follows Local Dream (github.com/xororz/local-dream): pick the engine from the SoC part
 * number, offer only the model packages that engine can run, and always keep a CPU path. Local Dream's
 * own code is CC BY-NC 4.0, so nothing is copied from it; this is an independent implementation.
 */
data class DeviceProfile(
    val npu: NpuClass,
    val cpu: CpuLevel,
    /** Under ~6 GB: low-memory flags and the "Ligero" tier. */
    val lowMemory: Boolean,
    /** Qualcomm part number (8750 for SM8750), or 0. */
    val qualcommPart: Int,
) {
    val hasHexagonNpu: Boolean get() = npu != NpuClass.NONE

    companion object {
        /** First Snapdragon whose Hexagon (v73, 8 Gen 2) runs the HMX DiT kernels. */
        const val FIRST_HMX_PART = 8550
        /** First Snapdragon with Hexagon v79 (8 Elite), where FP8 DiT weights run directly. */
        const val FIRST_FP8_PART = 8750
        const val LOW_MEMORY_GB = 6.0

        fun of(hw: HardwareInfo): DeviceProfile {
            val part = qualcommPart(hw)
            val npu = when {
                hw.os != OsKind.ANDROID -> NpuClass.NONE
                part >= FIRST_FP8_PART -> NpuClass.HEXAGON_FP8
                part >= FIRST_HMX_PART -> NpuClass.HEXAGON_CONVROT
                else -> NpuClass.NONE
            }
            return DeviceProfile(npu, cpuLevel(hw), hw.ramGb < LOW_MEMORY_GB, part)
        }

        /** "SM8750", "SM8750P", "sm8650" -> 8750, 8750, 8650. Other vendors and unknown parts -> 0. */
        fun qualcommPart(hw: HardwareInfo): Int {
            val soc = hw.socModel.trim().uppercase()
            if (!soc.startsWith("SM")) return 0
            return soc.drop(2).takeWhile { it.isDigit() }.toIntOrNull() ?: 0
        }

        fun cpuLevel(hw: HardwareInfo): CpuLevel {
            val f = hw.cpuFeatures
            if (hw.os != OsKind.ANDROID || f.isEmpty()) return CpuLevel.DOTPROD
            return when {
                "asimddp" !in f -> CpuLevel.BASELINE
                "i8mm" in f -> CpuLevel.I8MM
                else -> CpuLevel.DOTPROD
            }
        }
    }
}

enum class NpuClass(val label: String) {
    NONE("ninguna usable"),
    /** Hexagon v73/v75 (8 Gen 2, 8 Gen 3, 8s Gen 3): HMX kernels with ConvRot INT weights. */
    HEXAGON_CONVROT("Hexagon v73/v75"),
    /** Hexagon v79+ (8 Elite and newer): FP8 DiT weights run directly on the NPU. */
    HEXAGON_FP8("Hexagon v79+"),
}

enum class CpuLevel(val label: String) {
    /** ARMv8.0 (Cortex-A53/A57/A72/A73): no dot-product instructions; needs the compat build. */
    BASELINE("ARMv8.0"),
    /** ARMv8.2 with dotprod and fp16: phones since about 2018. */
    DOTPROD("ARMv8.2+dotprod"),
    /** ARMv8.6 int8 matrix multiply (Cortex-X2/A710 and newer). */
    I8MM("ARMv8.6+i8mm"),
}
