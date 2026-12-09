package app.artista.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import kotlin.coroutines.cancellation.CancellationException
import kotlin.random.Random

enum class Phase { STARTING, IDLE, ENHANCING, GENERATING }

data class TierState(
    val tier: ModelTier,
    val downloaded: Boolean,
    val recommended: Boolean,
    /** Shown with a warning when false (not enough memory, or unsupported on this OS). */
    val fitsDevice: Boolean,
    val download: DownloadProgress? = null,
    val downloadError: String? = null,
)

data class UiState(
    val phase: Phase = Phase.STARTING,
    val startupMessage: String = "Preparando…",
    val hardware: HardwareInfo? = null,
    val devices: List<Device> = emptyList(),
    val tiers: List<TierState> = emptyList(),
    val selectedTierId: String? = null,
    val userPrompt: String = "",
    val enhanceEnabled: Boolean = true,
    val agentAvailable: Boolean = false,
    val enhanced: EnhancedPrompt? = null,
    val enhancedFor: String? = null,
    val aspectOverride: Aspect? = null,
    val backendOverride: String? = null,
    val progress: GenerationProgress? = null,
    val lastImage: String? = null,
    val lastInfo: String? = null,
    val error: String? = null,
    val log: List<String> = emptyList(),
    val gallery: List<String> = emptyList(),
) {
    val selectedTier: TierState? get() = tiers.firstOrNull { it.tier.id == selectedTierId }
    val busy: Boolean get() = phase == Phase.ENHANCING || phase == Phase.GENERATING
}

/** All app logic, shared by the Android and desktop UIs. */
class ArtistaController(private val platform: Platform) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val store = SettingsStore(platform.dataDir)
    private var settings = store.load()
    private val downloader = Downloader()
    private val agent = PromptAgent(platform)
    private val runner = SdRunner(platform)
    private val downloads = mutableMapOf<String, Job>()
    private var work: Job? = null

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    fun start() {
        scope.launch {
            try {
                val hw = platform.hardware()
                _state.update { it.copy(hardware = hw, startupMessage = "Preparando el agente de prompt…") }
                try {
                    platform.preparePromptModel { f ->
                        _state.update { it.copy(startupMessage = "Preparando el agente de prompt… ${(f * 100).toInt()} %") }
                    }
                } catch (e: Exception) {
                    log("No se pudo preparar el modelo de prompt: ${e.message}")
                }
                _state.update { it.copy(startupMessage = "Detectando GPU y aceleradores…") }
                val devices = runner.listDevices(::log)
                log("Dispositivo: ${hw.deviceName} · ${hw.cpuName} · ${"%.1f".format(hw.ramGb)} GB RAM · GPU: ${hw.gpuName.ifEmpty { "?" }}")
                log("Backends detectados: " + devices.joinToString { "${it.name} (${it.description})" })
                val profile = DeviceProfile.of(hw)
                log("Perfil: NPU ${profile.npu.label} · CPU ${profile.cpu.label}" + if (profile.lowMemory) " · modo poca memoria" else "")
                val available = Catalog.availableFor(hw)
                val selected = settings.selectedTierId?.takeIf { id -> available.any { it.id == id } } ?: recommendedTier(hw).id
                _state.update {
                    it.copy(
                        phase = Phase.IDLE,
                        devices = devices,
                        selectedTierId = selected,
                        enhanceEnabled = settings.enhancePrompt,
                        agentAvailable = agent.isAvailable,
                        aspectOverride = settings.aspectOverride,
                        backendOverride = settings.backendOverride,
                    )
                }
                refreshTiers()
                refreshGallery()
            } catch (e: Exception) {
                _state.update { it.copy(phase = Phase.IDLE, error = "Error al iniciar: ${e.message}") }
            }
        }
    }

    fun recommendedTier(hw: HardwareInfo): ModelTier = when {
        hw.os == OsKind.ANDROID -> {
            val p = DeviceProfile.of(hw)
            when {
                hw.ramGb >= 11 && p.cpu != CpuLevel.BASELINE -> Catalog.quality
                p.lowMemory || p.cpu == CpuLevel.BASELINE -> Catalog.lite
                else -> Catalog.rapid
            }
        }
        hw.ramGb >= 24 -> Catalog.max
        hw.ramGb >= 12 -> Catalog.quality
        else -> Catalog.rapid
    }

    private fun fits(t: ModelTier, hw: HardwareInfo): Boolean =
        hw.ramGb + 0.5 >= t.minMemoryGb && !(hw.os == OsKind.ANDROID && t.androidSupport == Support.NO)

    private fun refreshTiers() {
        val hw = _state.value.hardware ?: return
        val rec = recommendedTier(hw)
        _state.update { s ->
            s.copy(tiers = Catalog.availableFor(hw).map { t ->
                val old = s.tiers.firstOrNull { it.tier.id == t.id }
                TierState(
                    tier = t,
                    downloaded = downloader.isTierReady(platform.modelsDir, t),
                    recommended = t.id == rec.id,
                    fitsDevice = fits(t, hw),
                    download = if (downloads[t.id]?.isActive == true) old?.download else null,
                    downloadError = old?.downloadError,
                )
            })
        }
    }

    fun refreshGallery() {
        val files = platform.outputDir.listFiles { f -> f.extension.equals("png", true) }
            ?.sortedByDescending { it.lastModified() }?.take(60)?.map { it.absolutePath }.orEmpty()
        _state.update { it.copy(gallery = files) }
    }

    fun setPrompt(text: String) = _state.update { it.copy(userPrompt = text) }

    fun setEnhance(on: Boolean) {
        settings = settings.copy(enhancePrompt = on); store.save(settings)
        _state.update { it.copy(enhanceEnabled = on) }
    }

    fun selectTier(id: String) {
        settings = settings.copy(selectedTierId = id); store.save(settings)
        // A prompt written for SD 1.5 is not ideal for Z-Image, so re-enhance on change of family.
        _state.update { s ->
            val sameFamily = s.selectedTier?.tier?.family == Catalog.byId(id)?.family
            s.copy(selectedTierId = id, enhanced = if (sameFamily) s.enhanced else null, enhancedFor = if (sameFamily) s.enhancedFor else null)
        }
    }

    fun setAspect(a: Aspect?) {
        settings = settings.copy(aspectOverride = a); store.save(settings)
        _state.update { it.copy(aspectOverride = a) }
    }

    fun setBackendOverride(name: String?) {
        settings = settings.copy(backendOverride = name); store.save(settings)
        _state.update { it.copy(backendOverride = name) }
    }

    fun editEnhanced(prompt: String) = _state.update { s ->
        s.copy(enhanced = s.enhanced?.copy(prompt = prompt) ?: EnhancedPrompt(prompt, RuleBasedEnhancer.defaultNegative(s.selectedTier?.tier?.family ?: ModelFamily.SD15), Aspect.SQUARE, false), enhancedFor = s.userPrompt)
    }

    fun dismissError() = _state.update { it.copy(error = null) }

    fun download(tierId: String) {
        val tier = Catalog.byId(tierId) ?: return
        if (downloads[tierId]?.isActive == true) return
        setTierDownload(tierId, null, null)
        downloads[tierId] = scope.launch {
            try {
                for (f in tier.files) {
                    downloader.download(platform.modelsDir, f) { p -> setTierDownload(tierId, p, null) }
                }
                log("Modelo ${tier.name} descargado.")
            } catch (e: CancellationException) {
                log("Descarga de ${tier.name} cancelada.")
            } catch (e: Exception) {
                setTierDownload(tierId, null, e.message ?: "Error de descarga")
                log("Error descargando ${tier.name}: ${e.message}")
            } finally {
                downloads.remove(tierId)
                refreshTiers()
            }
        }
    }

    fun cancelDownload(tierId: String) {
        downloads[tierId]?.cancel()
    }

    fun deleteTier(tierId: String) {
        val tier = Catalog.byId(tierId) ?: return
        downloader.deleteTier(platform.modelsDir, tier)
        refreshTiers()
    }

    private fun setTierDownload(id: String, p: DownloadProgress?, err: String?) = _state.update { s ->
        s.copy(tiers = s.tiers.map { if (it.tier.id == id) it.copy(download = p, downloadError = err) else it })
    }

    /** Runs only the prompt agent so the user can read and edit the result before generating. */
    fun enhanceOnly() {
        if (_state.value.busy) return
        work = scope.launch {
            try {
                ensureEnhanced(force = true)
            } finally {
                if (platform.os == OsKind.ANDROID) agent.stop()
                _state.update { it.copy(phase = Phase.IDLE) }
            }
        }
    }

    private suspend fun ensureEnhanced(force: Boolean): EnhancedPrompt {
        val s = _state.value
        val family = s.selectedTier?.tier?.family ?: ModelFamily.SD15
        if (!force && s.enhanced != null && s.enhancedFor == s.userPrompt) return s.enhanced
        val result = if (s.enhanceEnabled) {
            _state.update { it.copy(phase = Phase.ENHANCING, progress = GenerationProgress("Mejorando el prompt")) }
            agent.enhance(s.userPrompt, family, ::log)
        } else {
            EnhancedPrompt(s.userPrompt.trim(), RuleBasedEnhancer.defaultNegative(family), RuleBasedEnhancer.explicitAspect(s.userPrompt) ?: Aspect.SQUARE, byLlm = false)
        }
        _state.update { it.copy(enhanced = result, enhancedFor = s.userPrompt) }
        log("Prompt final (${if (result.byLlm) "agente" else "reglas"}): ${result.prompt}")
        return result
    }

    fun generate(seed: Long? = null) {
        val s0 = _state.value
        if (s0.busy) return
        val tierState = s0.selectedTier ?: return
        if (s0.userPrompt.isBlank()) { _state.update { it.copy(error = "Escribe qué quieres ver.") }; return }
        if (!tierState.downloaded) { _state.update { it.copy(error = "Primero descarga el modelo ${tierState.tier.name}.") }; return }
        work = scope.launch {
            try {
                val enhanced = ensureEnhanced(force = false)
                // Phones: free the LLM's RAM before loading the image model.
                if (platform.os == OsKind.ANDROID) agent.stop()
                val s = _state.value
                val prompt = s.aspectOverride?.let { enhanced.copy(aspect = it) } ?: enhanced
                val req = GenerationRequest(tierState.tier, prompt, seed ?: Random.nextLong(0, Int.MAX_VALUE.toLong()))
                _state.update { it.copy(phase = Phase.GENERATING, progress = GenerationProgress("Cargando modelo"), error = null) }

                val hw = s.hardware ?: platform.hardware()
                val auto = BackendSelector.candidates(hw, s.devices, tierState.tier)
                val order = (listOfNotNull(s.backendOverride) +
                    (if (s.backendOverride == null) listOfNotNull(settings.workingBackend[tierState.tier.id]?.takeIf { it in auto }) else emptyList()) +
                    (if (s.backendOverride == null) auto else listOf("CPU"))).distinct()

                var lastError: GenerationFailed? = null
                for (name in order) {
                    val backend = s.devices.firstOrNull { it.name == name } ?: continue
                    log("Generando con ${backend.label}…")
                    try {
                        val r = runner.generate(req, backend, { p -> _state.update { it.copy(progress = p) } }, ::log)
                        if (backend.kind != DeviceKind.CPU && platform.imageLooksBroken(r.file)) {
                            // Buggy GPU/NPU drivers can return NaNs (a black image) instead of failing.
                            r.file.delete()
                            throw GenerationFailed("la imagen salió negra o vacía (driver defectuoso)", "")
                        }
                        settings = settings.copy(workingBackend = settings.workingBackend + (tierState.tier.id to backend.name)); store.save(settings)
                        platform.onImageSaved(r.file)
                        val dev = backend.label
                        _state.update {
                            it.copy(
                                lastImage = r.file.absolutePath,
                                lastInfo = "${tierState.tier.name} · $dev · ${"%.1f".format(r.seconds)} s · semilla ${r.seed}",
                            )
                        }
                        log("Imagen lista en ${"%.1f".format(r.seconds)} s: ${r.file.name}")
                        refreshGallery()
                        return@launch
                    } catch (e: GenerationFailed) {
                        lastError = e
                        log("${backend.label} falló: ${e.message}")
                    }
                }
                _state.update { it.copy(error = "No se pudo generar: ${lastError?.message ?: "error desconocido"}. Prueba el modelo Rápido o revisa el registro.") }
            } catch (e: CancellationException) {
                log("Cancelado.")
            } catch (e: Exception) {
                _state.update { it.copy(error = "Error: ${e.message}") }
            } finally {
                _state.update { it.copy(phase = Phase.IDLE, progress = null) }
            }
        }
    }

    fun cancel() {
        runner.cancel()
        work?.cancel()
    }

    fun shutdown() {
        cancel()
        agent.stop()
    }

    private fun log(line: String) {
        _state.update { s -> s.copy(log = (s.log + line).takeLast(300)) }
    }

    /** Text summary for bug reports from beta testers. */
    fun diagnostics(): String {
        val s = _state.value
        val hw = s.hardware
        return buildString {
            appendLine("Artista diagnóstico")
            appendLine("Dispositivo: ${hw?.deviceName} | SO: ${hw?.os} | SoC: ${hw?.socManufacturer} ${hw?.socModel}")
            appendLine("CPU: ${hw?.cpuName} (${hw?.cpuCores} núcleos) | RAM: ${"%.1f".format(hw?.ramGb ?: 0.0)} GB | GPU: ${hw?.gpuName}")
            hw?.let { h ->
                val p = DeviceProfile.of(h)
                appendLine("Perfil: NPU ${p.npu.label} | CPU ${p.cpu.label} | poca memoria: ${p.lowMemory} | Qualcomm SM${p.qualcommPart.takeIf { it > 0 } ?: "-"}")
            }
            appendLine("Backends: " + s.devices.joinToString { "${it.name}=${it.description}" })
            appendLine("Backend que funcionó: ${settings.workingBackend}")
            appendLine("Agente de prompt disponible: ${s.agentAvailable}")
            appendLine("--- Registro ---")
            s.log.takeLast(80).forEach { appendLine(it) }
        }
    }

    @Suppress("unused")
    private fun File.sizeOrZero() = if (isFile) length() else 0L
}
