package app.artista.desktop

import app.artista.core.Catalog
import app.artista.core.ClipFrames
import app.artista.core.Rgba
import app.artista.core.HardwareInfo
import app.artista.core.OsKind
import app.artista.core.Platform
import java.io.File
import java.lang.management.ManagementFactory
import java.util.concurrent.TimeUnit

class DesktopPlatform : Platform {
    override val os: OsKind = System.getProperty("os.name").lowercase().let {
        when {
            "win" in it -> OsKind.WINDOWS
            "mac" in it -> OsKind.MAC
            else -> OsKind.LINUX
        }
    }

    private val home = File(System.getProperty("user.home"))
    override val dataDir: File = when (os) {
        OsKind.WINDOWS -> File(System.getenv("LOCALAPPDATA") ?: home.path, "Artista")
        else -> File(System.getenv("XDG_DATA_HOME") ?: "${home.path}/.local/share", "artista")
    }.apply { mkdirs() }
    override val modelsDir = File(dataDir, "models").apply { mkdirs() }
    override val outputDir: File = File(home, if (os == OsKind.WINDOWS) "Pictures/Artista" else "Imágenes/Artista".takeIf { File(home, "Imágenes").isDirectory } ?: "Pictures/Artista").apply { mkdirs() }

    /** compose.application.resources.dir is set by the packaged app; ARTISTA_RESOURCES overrides it for development. */
    private val resources: File = (System.getenv("ARTISTA_RESOURCES") ?: System.getProperty("compose.application.resources.dir"))
        ?.let(::File) ?: File("resources")

    private val exe = if (os == OsKind.WINDOWS) ".exe" else ""
    private fun bin(name: String): File = sequenceOf(File(resources, "$name$exe"), File(resources, "bin/$name$exe"))
        .firstOrNull { it.isFile } ?: File(resources, "$name$exe")

    override fun sdExecutables() = listOf(bin("sd-vulkan"), bin("sd-cpu")).onEach { it.setExecutable(true) }
    override fun llamaServerExecutable() = bin("llama-server").also { it.setExecutable(true) }
    override fun promptModel(): File? = sequenceOf(File(resources, Catalog.PROMPT_LLM_FILE), File(resources, "llm/${Catalog.PROMPT_LLM_FILE}"))
        .firstOrNull { it.isFile }

    private val hw by lazy { detect() }
    override fun hardware() = hw

    private fun detect(): HardwareInfo {
        val ram = try {
            (ManagementFactory.getOperatingSystemMXBean() as com.sun.management.OperatingSystemMXBean).totalMemorySize
        } catch (_: Throwable) { 8L shl 30 }
        val cpu: String
        val gpu: String
        if (os == OsKind.WINDOWS) {
            cpu = run("powershell", "-NoProfile", "-Command", "(Get-CimInstance Win32_Processor).Name").trim()
            gpu = run("powershell", "-NoProfile", "-Command", "(Get-CimInstance Win32_VideoController).Name -join ' / '").trim()
        } else {
            cpu = File("/proc/cpuinfo").takeIf { it.canRead() }?.readLines()?.firstOrNull { it.startsWith("model name") }?.substringAfter(':')?.trim() ?: ""
            gpu = run("sh", "-c", "lspci 2>/dev/null | grep -iE 'vga|3d|display' | sed 's/.*: //' | head -2 | paste -sd '/'").trim()
        }
        return HardwareInfo(
            os = os,
            deviceName = System.getProperty("os.name") + " " + System.getProperty("os.version"),
            cpuName = cpu.ifEmpty { System.getProperty("os.arch") },
            cpuCores = Runtime.getRuntime().availableProcessors(),
            totalRamBytes = ram,
            gpuName = gpu,
        )
    }

    // ---------- Avatars ----------

    override fun decodeImage(file: File): Rgba? = DesktopAvatarMedia.decodeImage(file)

    override fun mp4Encoder(): ((List<Rgba>, Int, File) -> Unit)? =
        if (DesktopAvatarMedia.ffmpeg != null) DesktopAvatarMedia::encodeMp4 else null

    override fun decodeVideo(file: File, maxSide: Int, maxFrames: Int): ClipFrames? = DesktopAvatarMedia.decodeVideo(file, maxSide, maxFrames)

    private fun run(vararg cmd: String): String = try {
        val p = ProcessBuilder(*cmd).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        p.waitFor(10, TimeUnit.SECONDS)
        out
    } catch (_: Exception) { "" }
}
