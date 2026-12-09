package app.artista.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

data class GenerationRequest(
    val tier: ModelTier,
    val prompt: EnhancedPrompt,
    val seed: Long,
    val stepsOverride: Int? = null,
)

data class GenerationProgress(val stage: String, val step: Int = 0, val steps: Int = 0) {
    val fraction: Float get() = if (steps > 0) step.toFloat() / steps else 0f
}

data class GenerationResult(val file: File, val backend: Device, val seconds: Double, val seed: Long)

class GenerationFailed(message: String, val log: String) : IOException(message)

/** Runs stable-diffusion.cpp's `sd-cli` as a child process and parses its progress output. */
class SdRunner(private val platform: Platform) {
    @Volatile private var current: Process? = null

    /**
     * `sd-cli --list-devices` for every bundled build: which ggml backends exist on this machine,
     * and which executable drives each one. A build that cannot even start (missing Vulkan loader,
     * driver crash) is skipped, which is what makes the CPU fallback work everywhere.
     */
    suspend fun listDevices(log: (String) -> Unit = {}): List<Device> = withContext(Dispatchers.IO) {
        val found = linkedMapOf<String, Device>()
        for (exe in platform.sdExecutables().filter { it.isFile }) {
            try {
                val pb = ProcessBuilder(exe.absolutePath, "--list-devices").redirectErrorStream(true)
                pb.environment().putAll(platform.processEnvironment())
                val p = pb.start()
                val out = p.inputStream.bufferedReader().readText()
                if (!p.waitFor(60, TimeUnit.SECONDS)) p.destroyForcibly()
                if (p.exitValue() != 0) { log("${exe.name} no arrancó (código ${p.exitValue()}): ${out.takeLast(300)}"); continue }
                for (d in BackendSelector.parseDeviceList(out)) {
                    found.putIfAbsent(d.name, d.copy(executable = exe.absolutePath))
                }
            } catch (e: Exception) {
                log("${exe.name} no arrancó: ${e.message}")
            }
        }
        if (found.isEmpty()) {
            platform.sdExecutables().firstOrNull { it.isFile }?.let { found["CPU"] = Device("CPU", "CPU", it.absolutePath) }
        }
        found.values.toList()
    }

    fun buildCommand(req: GenerationRequest, backend: Device, output: File, modelsDir: File, hw: HardwareInfo): List<String> {
        val t = req.tier
        val (w, h) = req.prompt.aspect.size(t.baseSize)
        val exe = backend.executable.ifEmpty { platform.sdExecutables().first().absolutePath }
        val cmd = mutableListOf(exe)
        fun path(role: FileRole) = File(modelsDir, t.files.first { it.role == role }.fileName).absolutePath
        when (t.family) {
            ModelFamily.SD15, ModelFamily.SDXL -> cmd += listOf("-m", path(FileRole.CHECKPOINT))
            ModelFamily.ZIMAGE -> cmd += listOf(
                "--diffusion-model", path(FileRole.DIFFUSION),
                "--vae", path(FileRole.VAE),
                "--llm", path(FileRole.TEXT_ENCODER_LLM),
            )
        }
        cmd += listOf("-p", req.prompt.prompt)
        if (t.cfgScale > 1.0f && req.prompt.negative.isNotBlank()) cmd += listOf("-n", req.prompt.negative)
        cmd += listOf(
            "--steps", (req.stepsOverride ?: t.steps).toString(),
            "--cfg-scale", t.cfgScale.toString(),
            "--sampling-method", t.sampler,
            "-W", w.toString(),
            "-H", h.toString(),
            "-s", req.seed.toString(),
            "-o", output.absolutePath,
            "--backend", backend.name,
        )
        t.scheduler?.let { cmd += listOf("--scheduler", it) }
        if (t.npu && backend.kind == DeviceKind.NPU) {
            // Snapdragon engine (happyyzy/stable-diffusion.cpp, the one Local Dream uses): text encoder,
            // DiT and VAE on the Hexagon NPU, flash attention, direct-conv VAE, 4 CPU threads for the host side.
            val n = backend.name
            cmd[cmd.indexOf("--backend") + 1] = "diffusion=$n,te=$n,vae=$n"
            cmd += listOf("--fa", "--vae-conv-direct", "-t", "4")
            // Phones under 16 GB: stream the text encoder from disk instead of holding it in RAM.
            if (hw.ramGb < 15) cmd += listOf("--params-backend", "te=disk")
            return cmd
        }
        if (t.lowMemory) {
            // Local Dream's "low RAM" idea with sd.cpp flags: tiny VAE decoder and memory-mapped weights.
            cmd += listOf("--taesd", path(FileRole.TAESD), "--mmap")
        } else if (t.family == ModelFamily.SD15 && hw.os == OsKind.ANDROID && hw.ramGb < DeviceProfile.LOW_MEMORY_GB) {
            cmd += "--vae-tiling"
        }
        val gpu = backend.kind != DeviceKind.CPU
        // Large VAEs at 1024 px need several GB; tiling keeps phones and small GPUs alive.
        if (t.family != ModelFamily.SD15 && (hw.os == OsKind.ANDROID || hw.ramGb < 16)) cmd += "--vae-tiling"
        if (t.family == ModelFamily.ZIMAGE && gpu) {
            cmd += listOf("--attn-type", "off,diffusion=flash")
            if (hw.os != OsKind.ANDROID) cmd += "--offload-to-cpu"
        }
        return cmd
    }

    suspend fun generate(
        req: GenerationRequest,
        backend: Device,
        onProgress: (GenerationProgress) -> Unit,
        onLog: (String) -> Unit,
    ): GenerationResult = withContext(Dispatchers.IO) {
        platform.outputDir.mkdirs()
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val out = File(platform.outputDir, "artista_${stamp}_${req.seed}.png")
        val cmd = buildCommand(req, backend, out, platform.modelsDir, platform.hardware())
        onLog("> " + cmd.joinToString(" ") { if (it.contains(' ')) "\"$it\"" else it })

        val pb = ProcessBuilder(cmd).redirectErrorStream(true)
        pb.environment().putAll(platform.processEnvironment())
        pb.directory(platform.dataDir.apply { mkdirs() })
        val started = System.nanoTime()
        val p = pb.start()
        current = p
        val tail = ArrayDeque<String>()
        onProgress(GenerationProgress("Cargando modelo"))
        var sampled = false
        try {
            readLines(p.inputStream) { line ->
                synchronized(tail) { tail.addLast(line); if (tail.size > 60) tail.removeFirst() }
                parseProgress(line)?.let { pr ->
                    when {
                        pr.steps > 0 -> { sampled = sampled || pr.step >= pr.steps; onProgress(pr) }
                        // After sampling, sd-cli loads the VAE: that is the "developing" stage, not model loading.
                        sampled || "sample completed" in line -> { sampled = true; onProgress(GenerationProgress("Revelando la imagen")) }
                        else -> onProgress(pr)
                    }
                }
                if (!line.contains("it/s") && !line.contains("s/it")) onLog(line)
            }
            while (!p.waitFor(200, TimeUnit.MILLISECONDS)) coroutineContext.ensureActive()
        } finally {
            if (p.isAlive) p.destroyForcibly()
            current = null
        }
        val code = p.exitValue()
        val log = synchronized(tail) { tail.joinToString("\n") }
        if (code != 0 || !out.isFile || out.length() == 0L) {
            out.delete()
            throw GenerationFailed(explain(code, log), log)
        }
        GenerationResult(out, backend, (System.nanoTime() - started) / 1e9, req.seed)
    }

    fun cancel() {
        current?.destroyForcibly()
    }

    private fun readLines(input: InputStream, onLine: (String) -> Unit) {
        // sd-cli redraws its progress bar with '\r', so split on both '\r' and '\n'.
        val sb = StringBuilder()
        val buf = ByteArray(8192)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            for (i in 0 until n) {
                val c = buf[i].toInt().toChar()
                if (c == '\n' || c == '\r') {
                    val line = sb.toString().replace(ansi, "").trim()
                    if (line.isNotEmpty()) onLine(line)
                    sb.setLength(0)
                } else sb.append(c)
            }
        }
        if (sb.isNotEmpty()) onLine(sb.toString().replace(ansi, "").trim())
    }

    private val ansi = Regex("\u001B\\[[0-9;?]*[A-Za-z]")

    companion object {
        private val stepRe = Regex("""(\d+)\s*/\s*(\d+)""")

        fun parseProgress(line: String): GenerationProgress? {
            val l = line.lowercase()
            if ("it/s" in l || "s/it" in l || "first step" in l) {
                val m = stepRe.findAll(line).lastOrNull() ?: return null
                val (a, b) = m.destructured
                val steps = b.toInt()
                if (steps in 1..1000) return GenerationProgress("Generando", a.toInt().coerceAtMost(steps), steps)
            }
            return when {
                "loading" in l && "model" in l -> GenerationProgress("Cargando modelo")
                "sample completed" in l || "decod" in l && "latent" in l || "vae" in l && "decod" in l -> GenerationProgress("Revelando la imagen")
                "get_learned_condition" in l || "conditioning" in l && "done" !in l -> GenerationProgress("Leyendo el prompt")
                else -> null
            }
        }

        fun explain(code: Int, log: String): String {
            val l = log.lowercase()
            return when {
                code == 137 || code == 9 || "out of memory" in l || "failed to allocate" in l || "oom" in l ->
                    "Memoria insuficiente para este modelo en este backend."
                code == 132 || code == 4 || "illegal instruction" in l -> "Esta CPU no admite las instrucciones de este motor."
                "fastrpc" in l || "htp" in l && ("error" in l || "fail" in l) || "hexagon" in l && "fail" in l ->
                    "La NPU Hexagon no respondió."
                "vk_" in l || "vulkan" in l && "error" in l -> "El driver Vulkan falló."
                "opencl" in l && ("error" in l || "fail" in l) -> "El driver OpenCL falló."
                "no such file" in l || "failed to open" in l -> "No se encuentra un archivo del modelo."
                else -> "El motor terminó con código $code."
            }
        }
    }
}
