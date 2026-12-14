package app.artista.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

@Serializable
data class Settings(
    val selectedTierId: String? = null,
    val enhancePrompt: Boolean = true,
    /** null = automatic backend selection. Otherwise a device name from `--list-devices`. */
    val backendOverride: String? = null,
    /** Backend that last worked for each tier, tried first next time. */
    val workingBackend: Map<String, String> = emptyMap(),
    val aspectOverride: Aspect? = null,
    /** Avatar (Muse pack id) that represents Artista in the app; null = none. */
    val botAvatarId: String? = null,
)

class SettingsStore(dir: File) {
    private val file = File(dir, "settings.json")
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true; encodeDefaults = true }

    fun load(): Settings = try {
        if (file.isFile) json.decodeFromString(Settings.serializer(), file.readText()) else Settings()
    } catch (_: Exception) {
        Settings()
    }

    fun save(s: Settings) {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(json.encodeToString(Settings.serializer(), s))
        if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
    }
}
