package app.artista.core

import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * End-to-end check against the real engines, run by CI's smoke job (skipped locally unless
 * ARTISTA_SMOKE_BIN is set): prompt agent with the bundled LLM, then one SD 1.5 image on CPU.
 */
class SmokeTest {
    private val bin = System.getenv("ARTISTA_SMOKE_BIN")?.let(::File)
    private val llm = System.getenv("ARTISTA_SMOKE_LLM")?.let(::File)
    private val models = System.getenv("ARTISTA_SMOKE_MODELS")?.let(::File)

    private inner class SmokePlatform : Platform {
        override val os = OsKind.LINUX
        override val modelsDir = models ?: File("/tmp")
        override val outputDir = File(System.getenv("ARTISTA_SMOKE_OUT") ?: "/tmp/artista-smoke")
        override val dataDir = File("/tmp/artista-smoke-data").apply { mkdirs() }
        override fun sdExecutables() = listOf(File(bin, "sd-vulkan"), File(bin, "sd-cpu"))
        override fun llamaServerExecutable() = File(bin, "llama-server")
        override fun promptModel() = llm
        override fun hardware() = HardwareInfo(OsKind.LINUX, "ci", "ci", 4, 16L shl 30)
    }

    @Test fun promptAgentAndGeneration() = runBlocking {
        if (bin == null || llm == null) { println("smoke test skipped"); return@runBlocking }
        val platform = SmokePlatform()
        val agent = PromptAgent(platform)
        val prompts = listOf(
            "un perro labrador mojado en la playa al atardecer",
            "retrato de una abuela gallega tejiendo junto a la ventana",
            "tres manzanas rojas y una verde sobre una mesa de madera, vista cenital",
            "un cartel de neón que diga ARTISTA en una calle de Tokio de noche",
        )
        var llmCount = 0
        for (family in listOf(ModelFamily.SD15, ModelFamily.ZIMAGE)) for (p in prompts) {
            val t0 = System.nanoTime()
            val r = agent.enhance(p, family) { println("  [agent] $it") }
            if (r.byLlm) llmCount++
            println("[$family] ${"%.1f".format((System.nanoTime() - t0) / 1e9)}s llm=${r.byLlm} aspect=${r.aspect}\n  IN : $p\n  OUT: ${r.prompt}\n  NEG: ${r.negative}")
        }
        agent.stop()
        assertTrue(llmCount >= 6, "the LLM produced only $llmCount of 8 prompts")

        val runner = SdRunner(platform)
        val devices = runner.listDevices { println("  [devices] $it") }
        println("devices: $devices")
        if (models == null) return@runBlocking
        val cpu = devices.first { it.kind == DeviceKind.CPU }
        val enhanced = agent.enhance(prompts[0], ModelFamily.SD15)
        agent.stop()
        var lastStep = -1
        val r = runner.generate(
            GenerationRequest(Catalog.rapid, enhanced.copy(aspect = Aspect.SQUARE), 42),
            cpu,
            { p -> if (p.step > lastStep) lastStep = p.step; println("progress ${p.stage} ${p.step}/${p.steps}") },
            { println("  [sd] $it") },
        )
        println("image ${r.file} ${r.file.length()} bytes in ${"%.1f".format(r.seconds)} s")
        assertTrue(r.file.length() > 50_000)
        assertTrue(lastStep >= 1, "progress was never parsed")

        // Avatar poses use img2img from the still: check sd-cli accepts --init-img/--strength.
        val pose = runner.generate(
            GenerationRequest(Catalog.rapid, enhanced.copy(prompt = "photo portrait of the same dog, celebrating, plain background", aspect = Aspect.SQUARE), 7,
                stepsOverride = 8, initImage = r.file, strength = 0.55f, outputPrefix = "pose"),
            cpu, {}, { println("  [sd img2img] $it") },
        )
        println("img2img ${pose.file} ${pose.file.length()} bytes in ${"%.1f".format(pose.seconds)} s")
        assertTrue(pose.file.length() > 50_000)
    }
}
