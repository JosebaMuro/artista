package app.artista.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class CoreTest {
    @Test fun aspectSizesAreMultiplesOf64() {
        for (a in Aspect.entries) for (base in listOf(512, 1024)) {
            val (w, h) = a.size(base)
            assertEquals(0, w % 64); assertEquals(0, h % 64)
        }
        assertEquals(512 to 512, Aspect.SQUARE.size(512))
        val (w, h) = Aspect.PORTRAIT.size(1024)
        assertTrue(h > w)
    }

    @Test fun parsesDeviceList() {
        val out = "ggml_vulkan: Found 1 Vulkan devices:\nVulkan0\tAdreno (TM) 830\nGPUOpenCL\tQUALCOMM Adreno(TM) 830\nHTP0\tHexagon\nCPU\tCPU\n"
        val d = BackendSelector.parseDeviceList(out)
        assertEquals(listOf("Vulkan0", "GPUOpenCL", "HTP0", "CPU"), d.map { it.name })
        assertEquals(DeviceKind.NPU, d[2].kind)
        val adreno = HardwareInfo(OsKind.ANDROID, "OnePlus 13", "Oryon", 8, 16L shl 30, "Qualcomm", "SM8750", "Adreno")
        assertEquals(listOf("GPUOpenCL", "Vulkan0", "CPU"), BackendSelector.candidates(adreno, d))
        val mali = adreno.copy(socManufacturer = "Google", socModel = "Tensor G3", gpuName = "Mali-G715")
        assertEquals(listOf("Vulkan0", "CPU"), BackendSelector.candidates(mali, d))
        val pc = HardwareInfo(OsKind.LINUX, "pc", "x", 8, 32L shl 30)
        val sw = listOf(Device("Vulkan0", "llvmpipe (LLVM 17)"), Device("CPU", "CPU"))
        assertEquals(listOf("CPU"), BackendSelector.candidates(pc, sw))
    }

    @Test fun parsesProgress() {
        val p = SdRunner.parseProgress("  |=========>          | 3/6 - 1.23s/it - ETA 00:04")!!
        assertEquals(3, p.step); assertEquals(6, p.steps)
        val q = SdRunner.parseProgress("  |>    |  0/8 - first step 2s")!!
        assertEquals(0, q.step); assertEquals(8, q.steps)
    }

    @Test fun postProcessesLlmOutput() {
        val obj = Json.parseToJsonElement(
            """{"subject":"cat","prompt":"a ginger cat sleeping on a windowsill, soft morning light, 50mm lens","negative":"blurry, cartoon","aspect":"landscape"}"""
        ).jsonObject
        val r = PromptPostProcessor.finish(obj, "un gato naranja durmiendo en la ventana", ModelFamily.SD15)
        assertTrue(r.prompt.endsWith("photorealistic"))
        assertEquals(Aspect.LANDSCAPE, r.aspect) // from the LLM: no keyword in the text
        val beach = PromptPostProcessor.finish(obj, "un perro en la playa", ModelFamily.SD15)
        assertEquals(Aspect.LANDSCAPE, beach.aspect)
        val top = PromptPostProcessor.finish(obj, "manzanas en una mesa, vista cenital", ModelFamily.SD15)
        assertEquals(Aspect.SQUARE, top.aspect)
        assertTrue(r.negative.startsWith("blurry, cartoon"))
        assertTrue(r.byLlm)
        // The user's explicit format wins over the LLM's choice.
        val r2 = PromptPostProcessor.finish(obj, "un gato, formato panorámico", ModelFamily.SD15)
        assertEquals(Aspect.WIDE, r2.aspect)
    }

    @Test fun rejectsSpanishLlmOutputForClipModels() {
        val obj = Json.parseToJsonElement(
            """{"subject":"gato","prompt":"un gato naranja durmiendo en la ventana con la luz de la mañana que entra por el cristal","negative":"","aspect":"square"}"""
        ).jsonObject
        assertFailsWith<Exception> { PromptPostProcessor.finish(obj, "gato", ModelFamily.SDXL) }
    }

    @Test fun ruleBasedFallback() {
        val r = RuleBasedEnhancer.enhance("retrato de una mujer en la playa", ModelFamily.SD15)
        assertEquals(Aspect.PORTRAIT, r.aspect)
        assertTrue("photorealistic" in r.prompt)
        val art = RuleBasedEnhancer.enhance("pintura al óleo de un barco", ModelFamily.SDXL)
        assertTrue("photorealistic" !in art.prompt)
    }

    @Test fun commandForZImage() {
        val platform = FakePlatform()
        val req = GenerationRequest(Catalog.max, EnhancedPrompt("a cat", "", Aspect.SQUARE, true), 42)
        val cmd = SdRunner(platform).buildCommand(req, Device("Vulkan0", "NVIDIA", "/opt/sd"), java.io.File("/tmp/o.png"), java.io.File("/m"), platform.hardware())
        assertTrue("--diffusion-model" in cmd && "--llm" in cmd && "--vae" in cmd)
        assertTrue("-n" !in cmd) // cfg 1.0: negative prompt is ignored, so not passed
        assertEquals("Vulkan0", cmd[cmd.indexOf("--backend") + 1])
        assertEquals("/opt/sd", cmd[0])
    }

    @Test fun catalogIsConsistent() {
        for (t in Catalog.all) {
            assertTrue(t.files.isNotEmpty())
            t.files.forEach { assertEquals(64, it.sha256.length); assertTrue(it.url.startsWith("https://huggingface.co/")) }
        }
    }
}

class FakePlatform : Platform {
    override val os = OsKind.LINUX
    override val modelsDir = java.io.File("/tmp/artista-test/models")
    override val outputDir = java.io.File("/tmp/artista-test/out")
    override val dataDir = java.io.File("/tmp/artista-test")
    override fun sdExecutables() = listOf(java.io.File("/bin/false"))
    override fun llamaServerExecutable() = java.io.File("/bin/false")
    override fun promptModel(): java.io.File? = null
    override fun hardware() = HardwareInfo(OsKind.LINUX, "test", "cpu", 8, 32L shl 30, gpuName = "NVIDIA")
}
