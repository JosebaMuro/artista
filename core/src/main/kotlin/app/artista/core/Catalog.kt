package app.artista.core

import kotlinx.serialization.Serializable

/** Model families. They change how the prompt is written and which sd-cli flags are used. */
@Serializable
enum class ModelFamily { SD15, SDXL, ZIMAGE }

@Serializable
enum class FileRole { CHECKPOINT, DIFFUSION, VAE, TEXT_ENCODER_LLM, TAESD }

/** Accelerator a tier's files are made for. Tiers whose requirement the device misses are not listed. */
@Serializable
enum class Requirement { ANY, HEXAGON_CONVROT, HEXAGON_FP8 }

@Serializable
data class ModelFile(
    val role: FileRole,
    val fileName: String,
    val url: String,
    val sizeBytes: Long,
    val sha256: String,
)

@Serializable
data class ModelTier(
    val id: String,
    val name: String,
    val description: String,
    val family: ModelFamily,
    val files: List<ModelFile>,
    /** RAM (Android) or RAM+VRAM (PC) under which the tier is not offered by default. */
    val minMemoryGb: Int,
    val steps: Int,
    val cfgScale: Float,
    val sampler: String,
    val scheduler: String?,
    /** Long side in pixels; the short side follows the aspect ratio. */
    val baseSize: Int,
    val androidSupport: Support,
    val license: String,
    val requires: Requirement = Requirement.ANY,
    /** Low-memory recipe: TAESD decoder, VAE tiling and mmap'd weights. */
    val lowMemory: Boolean = false,
) {
    val totalBytes: Long get() = files.sumOf { it.sizeBytes }
    /** Runs on the Hexagon NPU with the Snapdragon engine (Local Dream-style NPU package). */
    val npu: Boolean get() = requires != Requirement.ANY
}

@Serializable
enum class Support { YES, EXPERIMENTAL, NO }

object Catalog {
    private const val HF = "https://huggingface.co"

    private val sd15Checkpoint = ModelFile(
        FileRole.CHECKPOINT,
        "realisticVisionV60B1_v51HyperVAE-Q4_0.gguf",
        "$HF/second-state/Realistic_Vision_V6.0_B1-GGUF/resolve/main/realisticVisionV60B1_v51HyperVAE-Q4_0.gguf",
        1_570_410_496L,
        "04b3a83ff7511dca57e4733d7093f3f5eefd6dc88b1b44ed97279119ccecfa26",
    )

    private val zimageVae = ModelFile(
        FileRole.VAE,
        "ae.safetensors",
        "$HF/Comfy-Org/z_image_turbo/resolve/main/split_files/vae/ae.safetensors",
        335_304_388L,
        "afc8e28272cd15db3919bacdb6918ce9c1ed22e96cb12c4d5ed0fba823529e38",
    )

    /** Qwen3-4B text encoder in Q4_0, the quant the Hexagon NPU runs (Q4_K does not). */
    private val zimageLlmQ40 = ModelFile(
        FileRole.TEXT_ENCODER_LLM,
        "z_image_turbo_qwen3-4b-Q4_0.gguf",
        "$HF/zhiyuanasad/z_image_turbo_adreno/resolve/main/llm.gguf",
        2_262_670_048L,
        "d16827df1afc5231db8811bdc8b6ca7f4f845600f6ebca55ec0f6ae53ea8b481",
    )

    /** Tiny autoencoder (MIT): decodes SD 1.5 latents with a few MB instead of ~1.5 GB. */
    private val taesd = ModelFile(
        FileRole.TAESD,
        "taesd_sd15.safetensors",
        "$HF/madebyollin/taesd/resolve/main/diffusion_pytorch_model.safetensors",
        9_793_292L,
        "db169d69145ec4ff064e49d99c95fa05d3eb04ee453de35824a6d0f325513549",
    )

    val lite = ModelTier(
        id = "lite-sd15",
        name = "Ligero",
        description = "Realistic Vision 6 (SD 1.5) con decodificador TAESD y ajustes de poca memoria. Para móviles de 3 a 5 GB o CPUs antiguas. Algo menos de detalle que Rápido.",
        family = ModelFamily.SD15,
        files = listOf(sd15Checkpoint, taesd),
        minMemoryGb = 3,
        steps = 6,
        cfgScale = 1.8f,
        sampler = "dpm++2m_sde",
        scheduler = "karras",
        baseSize = 512,
        androidSupport = Support.YES,
        license = "CreativeML OpenRAIL-M · TAESD MIT",
        lowMemory = true,
    )

    val rapid = ModelTier(
        id = "rapid-sd15",
        name = "Rápido",
        description = "Realistic Vision 6 (SD 1.5, Hyper). 512 px, 6 pasos. Funciona en casi cualquier móvil o PC.",
        family = ModelFamily.SD15,
        files = listOf(sd15Checkpoint),
        minMemoryGb = 4,
        steps = 6,
        cfgScale = 1.8f,
        sampler = "dpm++2m_sde",
        scheduler = "karras",
        baseSize = 512,
        androidSupport = Support.YES,
        license = "CreativeML OpenRAIL-M",
    )

    val quality = ModelTier(
        id = "quality-sdxl",
        name = "Calidad",
        description = "RealVisXL 5 Lightning (SDXL). 1024 px, 6 pasos. Móviles con 12 GB o más y PC.",
        family = ModelFamily.SDXL,
        files = listOf(
            ModelFile(
                FileRole.CHECKPOINT,
                "realvisxl-v5.0-lightning-Q4_K.gguf",
                "$HF/off-grid-ai/realvisxl-v5.0-lightning-GGUF/resolve/main/realvisxl-v5.0-lightning-Q4_K.gguf",
                2_797_755_008L,
                "2c821ab5b61c572b7085d7951e5247a05688e5f77c64d84724073235cb90875e",
            ),
        ),
        minMemoryGb = 10,
        steps = 6,
        cfgScale = 1.5f,
        sampler = "dpm++2m_sde",
        scheduler = "karras",
        baseSize = 1024,
        androidSupport = Support.YES,
        license = "CreativeML OpenRAIL++-M",
    )

    val max = ModelTier(
        id = "max-zimage",
        name = "Máximo",
        description = "Z-Image-Turbo (DiT 6B, Apache 2.0). La mejor comprensión del prompt. Pensado para PC con GPU; en móvil es experimental.",
        family = ModelFamily.ZIMAGE,
        files = listOf(
            ModelFile(
                FileRole.DIFFUSION,
                "z_image_turbo-Q4_K.gguf",
                "$HF/leejet/Z-Image-Turbo-GGUF/resolve/main/z_image_turbo-Q4_K.gguf",
                3_864_250_304L,
                "14b375ab4f226bc5378f68f37e899ef3c2242b8541e61e2bc1aff40976086fbd",
            ),
            ModelFile(
                FileRole.TEXT_ENCODER_LLM,
                "Qwen3-4B-Instruct-2507-Q4_K_M.gguf",
                "$HF/unsloth/Qwen3-4B-Instruct-2507-GGUF/resolve/main/Qwen3-4B-Instruct-2507-Q4_K_M.gguf",
                2_497_281_120L,
                "3605803b982cb64aead44f6c1b2ae36e3acdb41d8e46c8a94c6533bc4c67e597",
            ),
            zimageVae,
        ),
        minMemoryGb = 12,
        steps = 8,
        cfgScale = 1.0f,
        sampler = "euler",
        scheduler = null,
        baseSize = 1024,
        androidSupport = Support.EXPERIMENTAL,
        license = "Apache 2.0",
    )

    /**
     * Z-Image-Turbo on the Hexagon NPU of Snapdragon 8 Elite and newer (v79+): FP8 DiT run directly by
     * the HMX kernels of the Snapdragon engine. About 80 s per 1024 px image on an 8 Elite.
     */
    val maxNpu = ModelTier(
        id = "max-zimage-npu",
        name = "Máximo NPU",
        description = "Z-Image-Turbo FP8 en la NPU Hexagon (Snapdragon 8 Elite o posterior). La mejor calidad en el móvil, ~1,5 min por imagen de 1024 px.",
        family = ModelFamily.ZIMAGE,
        files = listOf(
            ModelFile(
                FileRole.DIFFUSION,
                "z-image-turbo_fp8_scaled_e4m3fn_KJ.safetensors",
                "$HF/Kijai/Z-Image_comfy_fp8_scaled/resolve/main/z-image-turbo_fp8_scaled_e4m3fn_KJ.safetensors",
                6_158_115_074L,
                "59610861d46ae8d5d1d371ab7b2532ce64c0835052b395551a8550fa0e3eb3cf",
            ),
            zimageLlmQ40,
            zimageVae,
        ),
        minMemoryGb = 12,
        steps = 8,
        cfgScale = 1.0f,
        sampler = "euler",
        scheduler = null,
        baseSize = 1024,
        androidSupport = Support.EXPERIMENTAL,
        license = "Apache 2.0",
        requires = Requirement.HEXAGON_FP8,
    )

    /** The same on Hexagon v73/v75 (8 Gen 2, 8 Gen 3, 8s Gen 3), with W4A4 ConvRot weights. */
    val maxNpuConvrot = ModelTier(
        id = "max-zimage-npu-w4a4",
        name = "Máximo NPU",
        description = "Z-Image-Turbo W4A4 en la NPU Hexagon (Snapdragon 8 Gen 2 / 8 Gen 3 / 8s Gen 3). La mejor comprensión del prompt en el móvil.",
        family = ModelFamily.ZIMAGE,
        files = listOf(
            ModelFile(
                FileRole.DIFFUSION,
                "zimage_turbo_w4a4.safetensors",
                "$HF/JoaoZaokk/Z-Image-Turbo-W4A4-ConvRot/resolve/main/zimage_turbo_w4a4.safetensors",
                3_290_988_448L,
                "d30f2863881eac3fe92c5c0638a9234871f6cd296c187eb9784e89bccd3c5c0d",
            ),
            zimageLlmQ40,
            zimageVae,
        ),
        minMemoryGb = 10,
        steps = 8,
        cfgScale = 1.0f,
        sampler = "euler",
        scheduler = null,
        baseSize = 1024,
        androidSupport = Support.EXPERIMENTAL,
        license = "Apache 2.0",
        requires = Requirement.HEXAGON_CONVROT,
    )

    val all = listOf(lite, rapid, quality, max, maxNpu, maxNpuConvrot)

    fun byId(id: String): ModelTier? = all.firstOrNull { it.id == id }

    /**
     * Tiers this device can run, Local Dream-style: NPU packages only where that NPU exists, and the
     * low-memory tier on phones (and on PCs that need it).
     */
    fun availableFor(hw: HardwareInfo): List<ModelTier> {
        val p = DeviceProfile.of(hw)
        return all.filter { t ->
            when (t.requires) {
                Requirement.ANY -> !t.lowMemory || hw.os == OsKind.ANDROID || p.lowMemory
                Requirement.HEXAGON_FP8 -> p.npu == NpuClass.HEXAGON_FP8
                Requirement.HEXAGON_CONVROT -> p.npu == NpuClass.HEXAGON_CONVROT
            }
        }
    }

    /** The bundled prompt LLM (shipped inside the APK / desktop package, never downloaded by the app). */
    const val PROMPT_LLM_FILE = "Qwen3.5-0.8B-Q4_K_M.gguf"
}
