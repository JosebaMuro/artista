package app.artista.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.json.Json
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.time.Instant
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * One avatar, stored as a "Muse pack" exactly like Infinito Avatares does: a folder with `avatar.json`
 * (this manifest), a still picture and one short looping clip per assistant state in `animations/`.
 * Packs exported by Artista import in Infinito and the other way round.
 */
@Serializable
data class Avatar(
    val format: String = AvatarStore.FORMAT,
    val version: Int = 1,
    val id: String = "",
    val name: String = "",
    /** Relative path of the still picture. */
    val still: String? = null,
    /** state -> relative path of its clip. */
    val states: Map<String, String> = emptyMap(),
    /** Dark-mode variants. */
    val dark: Map<String, String>? = null,
    val source: String? = null,
    /** RFC 3339, as Go writes time.Time. */
    val created: String = Instant.now().toString(),
    /** Changes on every save so the UI drops cached clips (not stored). */
    @Transient val rev: Long = 0,
) {
    /** The clip for a state, with Muse's fallbacks (connecting → idle, waiting → working…). */
    fun clip(state: String, darkMode: Boolean = false): String? {
        var s: String? = state
        var n = 0
        while (s != null && n < 5) {
            if (darkMode) dark?.get(s)?.let { return it }
            states[s]?.let { return it }
            s = AvatarStore.fallback[s]; n++
        }
        return null
    }
}

class AvatarStore(val dir: File) {
    companion object {
        const val FORMAT = "muse-avatar"
        /** States in Muse's order. */
        val states = listOf("waking", "idle", "connecting", "working", "waiting_for_subagents", "making_something", "milestone_level_up")
        val fallback = mapOf(
            "connecting" to "idle",
            "waking" to "idle",
            "waiting_for_subagents" to "working",
            "working" to "idle",
            "making_something" to "working",
            "milestone_level_up" to "idle",
        )
        val label = mapOf(
            "waking" to "despertando", "idle" to "en reposo", "connecting" to "conectando", "working" to "pensando",
            "waiting_for_subagents" to "esperando", "making_something" to "creando algo", "milestone_level_up" to "¡hecho!",
        )
        private val imageExts = setOf("webp", "png", "jpg", "jpeg", "gif")
        private val clipExts = setOf("mp4", "webm", "m4v", "mov", "gif", "webp")
        private const val MAX_FILE = 200L shl 20
        private const val MAX_TOTAL = 1L shl 30
        private val idRe = Regex("^[a-z0-9][a-z0-9-]*$")

        fun validId(id: String) = id.isNotEmpty() && id.length <= 64 && idRe.matches(id)

        /** Recognises the states a file name talks about: idle.mp4, making-something.mp4, idle-and-connecting.mp4… */
        fun statesFromName(name: String): Pair<List<String>, Boolean> {
            val n = name.substringAfterLast('/').substringBeforeLast('.').lowercase().replace(Regex("[^a-z0-9]+"), "_")
            val words = n.split('_').toSet()
            val dark = "dark" in words || "night" in words || "oscuro" in words
            val out = mutableListOf<String>()
            fun has(vararg ws: String) = ws.any { it in words || (it.length > 6 && it in n) }
            fun add(s: String) { if (s !in out) out += s }
            if (has("milestone", "levelup", "level_up", "celebrate", "celebration", "logro") || ("level" in words && "up" in words)) add("milestone_level_up")
            if (has("making", "something", "creating", "creando", "making_something")) add("making_something")
            if (has("working", "thinking", "pensando", "trabajando")) add("working")
            if (has("waiting", "subagents", "subagent", "esperando")) add("waiting_for_subagents")
            if (has("waking", "wake", "wakeup", "despertando", "intro")) add("waking")
            if (has("connecting", "conectando")) add("connecting")
            if (has("idle", "reposo", "loop", "default")) add("idle")
            return out to dark
        }

        /** Which avatar a file belongs to: its folder, skipping clip sub-folders (animations/, states/…). */
        fun groupKey(rel: String): String {
            val dir = rel.substringBeforeLast('/', "")
            if (dir.isEmpty()) return ""
            return when (dir.substringAfterLast('/').lowercase()) {
                "animations", "animaciones", "states", "estados", "clips", "videos", "vídeos", "dark", "oscuro" -> dir.substringBeforeLast('/', "")
                else -> dir
            }
        }

        private fun asciiFold(s: String) = s.lowercase()
            .replace('á', 'a').replace('é', 'e').replace('í', 'i').replace('ó', 'o').replace('ú', 'u').replace('ü', 'u').replace('ñ', 'n')

        /** Cleans a path inside a pack: forward slashes, no "..", no leading slash. */
        fun cleanRel(p: String): String {
            val parts = ArrayList<String>()
            for (seg in p.replace('\\', '/').split('/')) {
                when (seg) { "", "." -> {}; ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.size - 1); else -> parts += seg }
            }
            return parts.joinToString("/")
        }
    }

    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true; encodeDefaults = true; explicitNulls = false }

    class PackFile(val rel: String, val size: Long, val data: () -> ByteArray)

    fun list(): List<Avatar> = dir.listFiles { f -> f.isDirectory }.orEmpty()
        .mapNotNull { runCatching { load(it.name) }.getOrNull() }
        .sortedBy { it.created }

    fun load(id: String): Avatar {
        require(validId(id)) { "avatar no válido: $id" }
        val mf = File(dir, "$id/avatar.json")
        if (!mf.isFile) throw IOException("no existe el avatar $id")
        val a = try { json.decodeFromString(Avatar.serializer(), mf.readText()) } catch (e: Exception) {
            throw IOException("avatar.json de $id no es válido: ${e.message}")
        }
        return a.copy(id = id, rev = mf.lastModified())
    }

    fun save(a: Avatar): Avatar {
        val folder = File(dir, a.id).apply { mkdirs() }
        val clean = a.copy(format = FORMAT, version = 1, dark = a.dark?.takeIf { it.isNotEmpty() })
        val tmp = File(folder, "avatar.json.tmp")
        tmp.writeText(json.encodeToString(Avatar.serializer(), clean))
        val mf = File(folder, "avatar.json")
        if (!tmp.renameTo(mf)) { mf.delete(); tmp.renameTo(mf) }
        return clean.copy(rev = mf.lastModified())
    }

    /** Path of a file of an avatar, never outside its folder. */
    fun file(id: String, rel: String): File {
        require(validId(id)) { "avatar no válido" }
        val r = cleanRel(rel)
        require(r.isNotEmpty() && !r.startsWith(".") && "/." !in r) { "ruta no válida" }
        return File(File(dir, id), r)
    }

    fun folder(id: String): File { require(validId(id)); return File(dir, id) }

    fun delete(id: String) { load(id); folder(id).deleteRecursively() }

    fun rename(id: String, name: String): Avatar {
        val n = name.trim()
        require(n.isNotEmpty()) { "Escribe un nombre." }
        return save(load(id).copy(name = n.take(60)))
    }

    fun newId(name: String): String {
        var slug = asciiFold(name).replace(Regex("[^a-z0-9]+"), "-").trim('-')
        if (slug.length > 40) slug = slug.take(40).trim('-')
        if (slug.isEmpty()) slug = "avatar"
        var id = slug
        var i = 2
        while (File(dir, id).exists()) id = "$slug-${i++}"
        return id
    }

    // ---------- Import ----------

    /** Imports a ZIP, a folder or a single file. A ZIP with several theme folders gives one avatar per folder. */
    fun importPath(p: File, name: String = "", firstFrame: (File) -> Rgba? = { null }, writePng: (Rgba, File) -> Unit = { _, _ -> }): List<Avatar> {
        val n = name.ifEmpty { p.nameWithoutExtension }
        return when {
            p.isDirectory -> {
                var total = 0L
                val files = p.walkTopDown().filter { it.isFile && it.length() <= MAX_FILE }.map { f ->
                    total += f.length()
                    if (total > MAX_TOTAL) throw IOException("La carpeta es demasiado grande.")
                    PackFile(f.relativeTo(p).invariantSeparatorsPath, f.length()) { f.readBytes() }
                }.toList()
                importPack(files, n, firstFrame, writePng)
            }
            p.extension.equals("zip", true) -> importZip(p.readBytes(), n, firstFrame, writePng)
            else -> importPack(listOf(PackFile(p.name, p.length()) { p.readBytes() }), n, firstFrame, writePng)
        }
    }

    fun importZip(bytes: ByteArray, name: String, firstFrame: (File) -> Rgba? = { null }, writePng: (Rgba, File) -> Unit = { _, _ -> }): List<Avatar> {
        val files = ArrayList<PackFile>()
        var total = 0L
        ZipInputStream(ByteArrayInputStream(bytes)).use { zin ->
            while (true) {
                val e: ZipEntry = zin.nextEntry ?: break
                if (e.isDirectory) continue
                val buf = ByteArrayOutputStream()
                val chunk = ByteArray(65536)
                while (true) {
                    val r = zin.read(chunk)
                    if (r < 0) break
                    buf.write(chunk, 0, r)
                    if (buf.size() > MAX_FILE) break
                }
                if (buf.size() > MAX_FILE) continue
                total += buf.size()
                if (total > MAX_TOTAL) throw IOException("El ZIP es demasiado grande.")
                val data = buf.toByteArray()
                files += PackFile(cleanRel(e.name), data.size.toLong()) { data }
            }
        }
        return importPack(files, name, firstFrame, writePng)
    }

    fun importPack(files: List<PackFile>, name: String, firstFrame: (File) -> Rgba? = { null }, writePng: (Rgba, File) -> Unit = { _, _ -> }): List<Avatar> {
        val groups = linkedMapOf<String, MutableList<PackFile>>()
        for (f in files) {
            val base = f.rel.substringAfterLast('/')
            if (base.startsWith(".") || "__MACOSX" in f.rel) continue
            val ext = base.substringAfterLast('.', "").lowercase()
            if (ext !in imageExts && ext !in clipExts && base != "avatar.json") continue
            groups.getOrPut(groupKey(f.rel)) { mutableListOf() } += f
        }
        val keys = groups.keys.sorted()
        val out = ArrayList<Avatar>()
        val errs = ArrayList<String>()
        for (k in keys) {
            var n = name
            if (n.isEmpty() || keys.size > 1) n = k.substringAfterLast('/').ifEmpty { name }
            if (n.isEmpty()) n = "Avatar"
            try {
                out += importGroup(groups.getValue(k), k, n, firstFrame, writePng)
            } catch (e: Exception) {
                errs += (if (k.isNotEmpty()) "$k: " else "") + (e.message ?: "error")
            }
        }
        if (out.isEmpty()) throw IOException(errs.joinToString("; ").ifEmpty { "No encontré imágenes ni clips de avatar (.webp, .png, .jpg, .gif, .mp4, .webm)." })
        return out
    }

    private fun isAnimatedImage(b: ByteArray): Boolean = when {
        GifCodec.isGif(b) -> {
            var count = 0
            for (i in 0 until b.size - 2) if (b[i] == 0x21.toByte() && b[i + 1] == 0xF9.toByte() && b[i + 2] == 0x04.toByte()) { count++; if (count > 1) break }
            count > 1
        }
        b.size > 30 && String(b, 0, 4) == "RIFF" && String(b, 8, 4) == "WEBP" -> String(b, 0, minOf(b.size, 4096), Charsets.ISO_8859_1).contains("ANIM")
        else -> false
    }

    private fun importGroup(files: List<PackFile>, prefix: String, name: String, firstFrame: (File) -> Rgba?, writePng: (Rgba, File) -> Unit): Avatar {
        fun rel(f: PackFile) = if (prefix.isNotEmpty()) f.rel.removePrefix("$prefix/") else f.rel
        val byRel = files.associateBy(::rel)
        // An avatar.json (a pack exported by Infinito or Artista) wins.
        val man = files.firstOrNull { it.rel.substringAfterLast('/') == "avatar.json" && '/' !in rel(it) }?.let {
            runCatching { json.decodeFromString(Avatar.serializer(), String(it.data())) }.getOrNull()?.takeIf { a -> a.format == FORMAT }
        }
        var still: String? = null
        val st = linkedMapOf<String, String>()
        val dk = linkedMapOf<String, String>()
        var finalName = name
        if (man != null) {
            if (man.name.isNotEmpty()) finalName = man.name
            still = man.still
            man.states.filterKeys { it in states }.forEach { (k, v) -> st[k] = v }
            man.dark.orEmpty().filterKeys { it in states }.forEach { (k, v) -> dk[k] = v }
        } else {
            val stills = ArrayList<String>(); val unnamed = ArrayList<String>()
            for (r in byRel.keys.sorted()) {
                if (r.substringAfterLast('/') == "avatar.json") continue
                val ext = r.substringAfterLast('.', "").lowercase()
                val (ss, dark) = statesFromName(r)
                val inClips = '/' in r
                val isImage = ext in imageExts && ext != "gif"
                if (ss.isEmpty()) {
                    if ((isImage && !inClips) || (ext == "gif" && !inClips && "avatar" in r.lowercase())) stills += r
                    else if (ext in clipExts) unnamed += r
                    continue
                }
                if (isImage && !inClips && !isAnimatedImage(byRel.getValue(r).data())) { stills += r; continue }
                for (s in ss) {
                    val m = if (dark) dk else st
                    val old = m[s]
                    if (old == null || r.length < old.length) m[s] = r
                }
            }
            still = stills.firstOrNull { b -> b.substringAfterLast('/').lowercase().let { "avatar" in it || "main" in it || "still" in it || "portrait" in it } }
                ?: stills.firstOrNull()
            for (r in unnamed) {
                listOf("idle", "working", "making_something", "milestone_level_up", "waking").firstOrNull { st[it] == null }?.let { st[it] = r }
            }
        }
        if (still == null && st.isEmpty()) throw IOException("no tiene imagen ni clips")
        dir.mkdirs()
        val id = newId(finalName)
        val folder = File(dir, id)
        File(folder, "animations").mkdirs()
        var ok = false
        try {
            val copied = HashMap<String, String>()
            fun put(src: String, dst0: String): String {
                copied[src]?.let { return it }
                val f = byRel[cleanRel(src)] ?: byRel[src] ?: throw IOException("falta $src")
                val dst = dst0 + "." + src.substringAfterLast('.', "bin").lowercase()
                File(folder, dst).writeBytes(f.data())
                copied[src] = dst
                return dst
            }
            val newStill = still?.let { put(it, "avatar") }
            val newStates = st.mapValues { (s, src) -> put(src, "animations/" + s.replace('_', '-')) }
            val newDark = dk.mapValues { (s, src) -> put(src, "animations/" + s.replace('_', '-') + "-dark") }
            var a = Avatar(id = id, name = finalName.take(60), still = newStill, states = newStates, dark = newDark, source = "importado")
            if (a.still == null) {
                // No still in the pack: take the first frame of the idle clip.
                a.clip("idle")?.let { c -> firstFrame(File(folder, c))?.let { img -> writePng(img, File(folder, "avatar.png")); a = a.copy(still = "avatar.png") } }
            }
            val saved = save(a)
            ok = true
            return saved
        } finally {
            if (!ok) folder.deleteRecursively()
        }
    }

    // ---------- Export ----------

    /** Writes the avatar as a Muse pack (.zip). */
    fun export(id: String, outDir: File): File {
        val a = load(id)
        outDir.mkdirs()
        val out = File(outDir, "avatar-${a.id}.zip")
        ZipOutputStream(out.outputStream().buffered()).use { zout ->
            val seen = HashSet<String>()
            val files = listOfNotNull(a.still) + states.flatMap { listOfNotNull(a.states[it], a.dark?.get(it)) }
            for (rel in files) {
                if (!seen.add(rel)) continue
                val f = file(id, rel)
                if (!f.isFile) continue
                zout.putNextEntry(ZipEntry(rel))
                f.inputStream().use { it.copyTo(zout) }
                zout.closeEntry()
            }
            zout.putNextEntry(ZipEntry("avatar.json"))
            zout.write(json.encodeToString(Avatar.serializer(), a.copy(format = FORMAT)).toByteArray())
            zout.closeEntry()
        }
        return out
    }

    // ---------- Editing ----------

    /** Sets a user file as the clip of a state (dark = dark-mode variant). */
    fun setClip(id: String, state: String, darkMode: Boolean, source: File): Avatar {
        require(state in states) { "estado no válido" }
        val a = load(id)
        val ext = source.extension.lowercase()
        require(ext in clipExts) { "Usa un vídeo MP4/WebM o un GIF." }
        val rel = "animations/" + state.replace('_', '-') + (if (darkMode) "-dark" else "") + "." + ext
        val tmp = file(id, "$rel.tmp")
        tmp.parentFile.mkdirs()
        source.copyTo(tmp, overwrite = true)
        val old = if (darkMode) a.dark?.get(state) else a.states[state]
        tmp.renameTo(file(id, rel).also { it.delete() })
        val updated = if (darkMode) a.copy(dark = a.dark.orEmpty() + (state to rel)) else a.copy(states = a.states + (state to rel))
        old?.takeIf { it != rel }?.let { removeIfUnused(updated, it) }
        return save(updated)
    }

    /** Removes a state's clip (it then uses its fallback). */
    fun removeClip(id: String, state: String, darkMode: Boolean): Avatar {
        val a = load(id)
        val old = (if (darkMode) a.dark?.get(state) else a.states[state]) ?: return a
        val updated = if (darkMode) a.copy(dark = a.dark.orEmpty() - state) else a.copy(states = a.states - state)
        removeIfUnused(updated, old)
        return save(updated)
    }

    internal fun removeIfUnused(a: Avatar, rel: String) {
        val used = (listOfNotNull(a.still) + a.states.values + a.dark.orEmpty().values).contains(rel)
        if (!used) runCatching { file(a.id, rel).delete() }
    }
}
