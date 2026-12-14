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
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.cancellation.CancellationException
import kotlin.random.Random

enum class Phase { STARTING, IDLE, ENHANCING, GENERATING, AVATAR }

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
    val avatars: List<Avatar> = emptyList(),
    val botAvatarId: String? = null,
    val avatarFormats: List<ClipFormat> = listOf(ClipFormat.GIF),
    /** Shows the "done!" clip for a moment after an image or avatar is finished. */
    val celebrating: Boolean = false,
    /** Last avatar created or exported, to show or share it. */
    val lastAvatarId: String? = null,
    val lastExport: String? = null,
    val avatarNotes: List<String> = emptyList(),
) {
    val selectedTier: TierState? get() = tiers.firstOrNull { it.tier.id == selectedTierId }
    val busy: Boolean get() = phase == Phase.ENHANCING || phase == Phase.GENERATING || phase == Phase.AVATAR
    val botAvatar: Avatar? get() = avatars.firstOrNull { it.id == botAvatarId }

    /** Which avatar state matches what Artista is doing (Muse's states). */
    val avatarState: String
        get() = when {
            phase == Phase.STARTING -> "waking"
            phase == Phase.ENHANCING -> "working"
            phase == Phase.GENERATING || phase == Phase.AVATAR -> "making_something"
            celebrating -> "milestone_level_up"
            else -> "idle"
        }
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
    private val avatarStore = AvatarStore(platform.avatarsDir)
    val avatarMaker = AvatarMaker(platform, avatarStore)
    private var celebrateJob: Job? = null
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
                val selected = settings.selectedTierId?.takeIf { Catalog.byId(it) != null } ?: recommendedTier(hw).id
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
                _state.update { it.copy(botAvatarId = settings.botAvatarId, avatarFormats = avatarMaker.formats()) }
                refreshAvatars()
            } catch (e: Exception) {
                _state.update { it.copy(phase = Phase.IDLE, error = "Error al iniciar: ${e.message}") }
            }
        }
    }

    fun recommendedTier(hw: HardwareInfo): ModelTier = when {
        hw.os == OsKind.ANDROID -> if (hw.ramGb >= 11) Catalog.quality else Catalog.rapid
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
            s.copy(tiers = Catalog.all.map { t ->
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

                val r = runEngine(req)
                platform.onImageSaved(r.file)
                _state.update {
                    it.copy(
                        lastImage = r.file.absolutePath,
                        lastInfo = "${tierState.tier.name} · ${r.backend.label} · ${"%.1f".format(r.seconds)} s · semilla ${r.seed}",
                    )
                }
                log("Imagen lista en ${"%.1f".format(r.seconds)} s: ${r.file.name}")
                refreshGallery()
                celebrate()
            } catch (e: CancellationException) {
                log("Cancelado.")
            } catch (e: GenerationFailed) {
                _state.update { it.copy(error = "No se pudo generar: ${e.message}. Prueba el modelo Rápido o revisa el registro.") }
            } catch (e: Exception) {
                _state.update { it.copy(error = "Error: ${e.message}") }
            } finally {
                _state.update { it.copy(phase = Phase.IDLE, progress = null) }
            }
        }
    }

    /** Runs sd-cli on the best backend for this device, falling back to the next one (GPU → CPU) on failure. */
    private suspend fun runEngine(req: GenerationRequest): GenerationResult {
        val s = _state.value
        val hw = s.hardware ?: platform.hardware()
        val auto = BackendSelector.candidates(hw, s.devices)
        val order = (listOfNotNull(s.backendOverride) +
            (if (s.backendOverride == null) listOfNotNull(settings.workingBackend[req.tier.id]?.takeIf { it in auto }) else emptyList()) +
            (if (s.backendOverride == null) auto else listOf("CPU"))).distinct()
        var lastError: GenerationFailed? = null
        for (name in order) {
            val backend = s.devices.firstOrNull { it.name == name } ?: continue
            log("Generando con ${backend.label}…")
            try {
                val r = runner.generate(req, backend, { p -> _state.update { it.copy(progress = p) } }, ::log)
                settings = settings.copy(workingBackend = settings.workingBackend + (req.tier.id to backend.name)); store.save(settings)
                return r
            } catch (e: GenerationFailed) {
                lastError = e
                log("${backend.label} falló: ${e.message}")
            }
        }
        throw lastError ?: GenerationFailed("no hay ningún motor disponible", "")
    }

    private fun celebrate() {
        celebrateJob?.cancel()
        _state.update { it.copy(celebrating = true) }
        celebrateJob = scope.launch {
            kotlinx.coroutines.delay(4800)
            _state.update { it.copy(celebrating = false) }
        }
    }

    // ---------- Avatars (Infinito Avatares) ----------

    fun refreshAvatars() {
        val list = runCatching { avatarStore.list() }.getOrDefault(emptyList())
        _state.update { s -> s.copy(avatars = list, botAvatarId = s.botAvatarId?.takeIf { id -> list.any { it.id == id } }) }
    }

    fun useAvatar(id: String?) {
        settings = settings.copy(botAvatarId = id); store.save(settings)
        _state.update { it.copy(botAvatarId = id) }
    }

    fun dismissAvatarNotes() = _state.update { it.copy(avatarNotes = emptyList(), lastExport = null) }

    /** Runs one avatar job with the shared busy state and error handling. */
    private fun avatarJob(title: String, block: suspend () -> Unit) {
        if (_state.value.busy) return
        work = scope.launch {
            _state.update { it.copy(phase = Phase.AVATAR, progress = GenerationProgress(title), error = null, avatarNotes = emptyList(), lastExport = null) }
            try {
                block()
            } catch (e: CancellationException) {
                log("Cancelado.")
            } catch (e: Exception) {
                log("Avatar: ${e.message}")
                _state.update { it.copy(error = e.message ?: "Error con el avatar") }
            } finally {
                if (platform.os == OsKind.ANDROID) agent.stop()
                refreshAvatars()
                _state.update { it.copy(phase = Phase.IDLE, progress = null) }
            }
        }
    }

    private fun say(msg: String) = _state.update { it.copy(progress = GenerationProgress(msg)) }

    private fun readyTier(): ModelTier {
        val t = _state.value.selectedTier ?: throw IllegalStateException("Elige un modelo.")
        if (!t.downloaded) throw IllegalStateException("Primero descarga el modelo ${t.tier.name}.")
        return t.tier
    }

    /**
     * Poses drawn by Artista's own image model (img2img from the still), in place of Infinito's FreeLLMAPI:
     * thinking, creating something and celebrating. A pose that fails just uses the still.
     */
    private suspend fun drawPoses(still: Rgba, subject: String, notes: MutableList<String>): Map<String, Rgba> {
        val tier = readyTier()
        if (platform.os == OsKind.ANDROID) agent.stop()
        val side = tier.baseSize
        val tmpDir = File(platform.dataDir, "avatar-tmp").apply { deleteRecursively(); mkdirs() }
        val init = File(tmpDir, "init.png")
        PngWriter.write(AvatarAnimator.squareBase(still, side), init)
        val who = subject.trim().ifEmpty { "the same person" }
        val out = linkedMapOf<String, Rgba>()
        try {
            for ((state, pose) in AVATAR_POSES) {
                say("Dibujando la pose «${AvatarStore.label[state]}» con ${tier.name}…")
                try {
                    val prompt = EnhancedPrompt(
                        "photo portrait of $who, $pose, same face, same clothes, same lighting, centered, head and shoulders, plain simple background, photorealistic",
                        RuleBasedEnhancer.defaultNegative(tier.family), Aspect.SQUARE, byLlm = false,
                    )
                    val req = GenerationRequest(tier, prompt, Random.nextLong(0, Int.MAX_VALUE.toLong()), initImage = init, strength = 0.55f, outputPrefix = state, outputDir = tmpDir)
                    val r = runEngine(req)
                    platform.decodeImage(r.file)?.let { out[state] = it } ?: notes.add("Pose «${AvatarStore.label[state]}»: no pude leer la imagen (uso la original)")
                } catch (e: GenerationFailed) {
                    notes += "Pose «${AvatarStore.label[state]}»: ${e.message} (uso la imagen original)"
                }
            }
        } finally {
            tmpDir.deleteRecursively()
        }
        return out
    }

    /** Creates an avatar from a picture (a generated image, or any PNG/JPG/WebP). */
    fun createAvatarFromImage(path: String, name: String, format: ClipFormat, aiPoses: Boolean, subject: String = "") = avatarJob("Creando el avatar") {
        val img = withContext(Dispatchers.IO) { platform.decodeImage(File(path)) } ?: throw IllegalStateException("No puedo leer esa imagen (usa PNG, JPG o WebP).")
        val notes = mutableListOf<String>()
        val poses = if (aiPoses) drawPoses(img, subject, notes) else emptyMap()
        val src = if (aiPoses) "creado con poses de Artista" else "creado en local (sin IA)"
        val a = avatarMaker.create(img, name.ifBlank { File(path).nameWithoutExtension }, format, src, poses, ::say)
        finishAvatar(a, notes)
    }

    /** Describes a person or character, generates its portrait with the selected model and turns it into an avatar. */
    fun createAvatarFromPrompt(description: String, name: String, format: ClipFormat, aiPoses: Boolean) = avatarJob("Creando el retrato") {
        if (description.isBlank()) throw IllegalStateException("Describe cómo es tu avatar.")
        val tier = readyTier()
        val s = _state.value
        val text = "$description, retrato de busto, centrado, mirando a cámara, fondo liso sencillo"
        val enhanced = if (s.enhanceEnabled) {
            say("Mejorando la descripción")
            agent.enhance(text, tier.family, ::log)
        } else EnhancedPrompt(text, RuleBasedEnhancer.defaultNegative(tier.family), Aspect.SQUARE, byLlm = false)
        if (platform.os == OsKind.ANDROID) agent.stop()
        log("Prompt del avatar: ${enhanced.prompt}")
        val req = GenerationRequest(tier, enhanced.copy(aspect = Aspect.SQUARE), Random.nextLong(0, Int.MAX_VALUE.toLong()), outputPrefix = "avatar")
        say("Generando el retrato")
        val r = runEngine(req)
        platform.onImageSaved(r.file)
        refreshGallery()
        val img = platform.decodeImage(r.file) ?: throw IllegalStateException("No puedo leer el retrato generado.")
        val notes = mutableListOf<String>()
        val poses = if (aiPoses) drawPoses(img, enhanced.prompt.take(300), notes) else emptyMap()
        val a = avatarMaker.create(img, name.ifBlank { description.take(40) }, format, "creado con Artista (${tier.name})", poses, ::say)
        finishAvatar(a, notes)
    }

    private fun finishAvatar(a: Avatar, notes: List<String>) {
        if (settings.botAvatarId == null) useAvatar(a.id)
        log("Avatar «${a.name}» listo.")
        notes.forEach(::log)
        _state.update { it.copy(lastAvatarId = a.id, avatarNotes = notes) }
        refreshAvatars()
        celebrate()
    }

    /** Remakes the clips of one state (or all, with null), locally or with new poses. */
    fun reanimateAvatar(id: String, state: String?, format: ClipFormat, aiPoses: Boolean) = avatarJob("Rehaciendo el avatar") {
        val a = avatarStore.load(id)
        val still = avatarMaker.stillImage(a)
        val states = state?.let { listOf(it) } ?: AvatarAnimator.clipStates
        val notes = mutableListOf<String>()
        val poses = if (aiPoses) drawPoses(still, "", notes).filterKeys { it in states } else emptyMap()
        avatarMaker.animate(a, still, states, format, poses, ::say)
        _state.update { it.copy(lastAvatarId = id, avatarNotes = notes) }
        celebrate()
    }

    fun importAvatar(path: String) = avatarJob("Importando el paquete") {
        val list = withContext(Dispatchers.IO) {
            avatarStore.importPath(File(path), firstFrame = { f -> avatarMaker.loadClip(f, 720, 1)?.frames?.firstOrNull() }, writePng = PngWriter::write)
        }
        list.firstOrNull()?.let { a -> if (settings.botAvatarId == null) useAvatar(a.id) }
        _state.update { it.copy(lastAvatarId = list.firstOrNull()?.id, avatarNotes = listOf("Importados: " + list.joinToString { a -> a.name })) }
    }

    fun exportAvatar(id: String) = avatarJob("Exportando") {
        val f = withContext(Dispatchers.IO) { avatarStore.export(id, platform.outputDir) }
        log("Avatar exportado: ${f.absolutePath}")
        _state.update { it.copy(lastExport = f.absolutePath, avatarNotes = listOf("Paquete Muse guardado: ${f.name}")) }
    }

    fun deleteAvatar(id: String) = avatarJob("Borrando") {
        avatarStore.delete(id)
        if (settings.botAvatarId == id) useAvatar(null)
    }

    fun renameAvatar(id: String, name: String) = avatarJob("Renombrando") { avatarStore.rename(id, name) }

    fun removeAvatarClip(id: String, state: String) = avatarJob("Quitando el clip") { avatarStore.removeClip(id, state, false) }

    fun setAvatarClip(id: String, state: String, path: String) = avatarJob("Cambiando el clip") { avatarStore.setClip(id, state, false, File(path)) }

    fun setAvatarStill(id: String, path: String) = avatarJob("Cambiando la imagen") { avatarMaker.setStill(id, File(path)) }

    /** Frames of an avatar's clip for a state (with Muse's fallbacks), or its still. */
    fun avatarClip(a: Avatar, state: String, maxSide: Int): ClipFrames? {
        a.clip(state)?.let { rel -> runCatching { avatarMaker.loadClip(avatarStore.file(a.id, rel), maxSide) }.getOrNull()?.let { return it } }
        val still = a.still ?: return null
        return runCatching { platform.decodeImage(avatarStore.file(a.id, still)) }.getOrNull()?.let { ClipFrames(listOf(AvatarMaker.scaleDown(it, maxSide)), listOf(1000)) }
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
            appendLine("Backends: " + s.devices.joinToString { "${it.name}=${it.description}" })
            appendLine("Backend que funcionó: ${settings.workingBackend}")
            appendLine("Agente de prompt disponible: ${s.agentAvailable}")
            appendLine("--- Registro ---")
            s.log.takeLast(80).forEach { appendLine(it) }
        }
    }

    @Suppress("unused")
    private fun File.sizeOrZero() = if (isFile) length() else 0L

    companion object {
        /** img2img poses, like Infinito's AI poses. */
        val AVATAR_POSES = linkedMapOf(
            "working" to "thinking with a hand on the chin, looking slightly up",
            "making_something" to "happily crafting something glowing in their hands",
            "milestone_level_up" to "celebrating with both arms raised and a big smile",
        )
    }
}
