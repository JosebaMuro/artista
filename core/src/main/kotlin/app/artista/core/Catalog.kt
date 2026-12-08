package app.artista.core

import kotlinx.serialization.Serializable

/** Model families. They change how the prompt is written and which sd-cli flags are used. */
@Serializable
enum class ModelFamily { SD15, SDXL, ZIMAGE }

@Serializable
enum class FileRole { CHECKPOINT, DIFFUSION, VAE, TEXT_ENCODER_LLM }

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
) {
    val totalBytes: Long get() = files.sumOf { it.sizeBytes }
}

@Serializable
enum class Support { YES, EXPERIMENTAL, NO }

object Catalog {
    private const val HF = "https://huggingface.co"

    val rapid = ModelTier(
        id = "rapid-sd15",
        name = "Rápido",
        description = "Realistic Vision 6 (SD 1.5, Hyper). 512 px, 6 pasos. Funciona en casi cualquier móvil o PC.",
        family = ModelFamily.SD15,
        files = listOf(
            ModelFile(
                FileRole.CHECKPOINT,
                "realisticVisionV60B1_v51HyperVAE-Q4_0.gguf",
                "$HF/second-state/Realistic_Vision_V6.0_B1-GGUF/resolve/main/realisticVisionV60B1_v51HyperVAE-Q4_0.gguf",
                1_570_410_496L,
                "04b3a83ff7511dca57e4733d7093f3f5eefd6dc88b1b44ed97279119ccecfa26",
            ),
        ),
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
            ModelFile(
                FileRole.VAE,
                "ae.safetensors",
                "$HF/Comfy-Org/z_image_turbo/resolve/main/split_files/vae/ae.safetensors",
                335_304_388L,
                "afc8e28272cd15db3919bacdb6918ce9c1ed22e96cb12c4d5ed0fba823529e38",
            ),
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

    val all = listOf(rapid, quality, max)

    fun byId(id: String): ModelTier? = all.firstOrNull { it.id == id }

    /** The bundled prompt LLM (shipped inside the APK / desktop package, never downloaded by the app). */
    const val PROMPT_LLM_FILE = "Qwen3.5-0.8B-Q4_K_M.gguf"
}
