package app.artista.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.URI

/** Result of the prompt agent: what is actually sent to the image model. */
@Serializable
data class EnhancedPrompt(
    val prompt: String,
    val negative: String,
    val aspect: Aspect,
    /** True when the LLM produced it; false when the rule-based fallback did. */
    val byLlm: Boolean,
    val subject: String = "",
)

/**
 * Step 2 of the plan: the prompt-enhancing agent.
 *
 * The user writes in any language (usually Spanish). A small local LLM (Qwen3.5-0.8B, bundled)
 * rewrites it into the prompt style each image model understands best:
 *  - SD 1.5 / SDXL (CLIP text encoders, 77 tokens): short, comma-separated English photo prompt.
 *  - Z-Image (Qwen3-4B text encoder): one rich natural-language paragraph.
 * It also chooses the aspect ratio and a negative prompt. Output is forced to JSON with a schema,
 * then validated and cleaned in Kotlin. If anything fails, [RuleBasedEnhancer] takes over.
 */
class PromptAgent(private val platform: Platform) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private var server: LlamaServer? = null

    val isAvailable: Boolean
        get() = platform.promptModel()?.isFile == true && platform.llamaServerExecutable().isFile

    suspend fun enhance(userText: String, family: ModelFamily, log: (String) -> Unit = {}): EnhancedPrompt {
        val text = userText.trim()
        if (text.isEmpty()) return RuleBasedEnhancer.enhance(text, family)
        if (!isAvailable) {
            log("Agente de prompt no disponible; uso reglas básicas.")
            return RuleBasedEnhancer.enhance(text, family)
        }
        return try {
            val srv = server?.takeIf { it.isAlive() } ?: LlamaServer(platform, log).also {
                it.start()
                server = it
            }
            val raw = srv.chat(PromptTemplates.system(family), PromptTemplates.fewShot(family), text, PromptTemplates.schema)
            val parsed = json.parseToJsonElement(raw).jsonObject
            PromptPostProcessor.finish(parsed, text, family)
        } catch (e: Exception) {
            log("El agente de prompt falló (${e.message}); uso reglas básicas.")
            stop()
            RuleBasedEnhancer.enhance(text, family)
        }
    }

    /** Free the LLM's memory (done before generating on phones). */
    fun stop() {
        server?.stop()
        server = null
    }
}

object PromptTemplates {
    val schema: JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject("translation") { put("type", "string") }
            putJsonObject("subject") { put("type", "string") }
            putJsonObject("aspect") {
                put("type", "string")
                putJsonArray("enum") {
                    listOf("square", "portrait", "landscape", "tall", "wide").forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) }
                }
            }
            putJsonObject("prompt") { put("type", "string") }
            putJsonObject("negative") { put("type", "string") }
        }
        putJsonArray("required") {
            listOf("translation", "subject", "aspect", "prompt", "negative").forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) }
        }
    }

    fun system(family: ModelFamily): String {
        val style = when (family) {
            ModelFamily.SD15, ModelFamily.SDXL -> """
                Write "prompt" as ONE line of short English phrases separated by commas, at most 60 words.
                Order: main subject with its key details, action/pose, setting, lighting, camera and lens, then quality words.
                Always end with: RAW photo, photorealistic, sharp focus, natural skin texture, highly detailed.
            """.trimIndent()
            ModelFamily.ZIMAGE -> """
                Write "prompt" as ONE fluent English paragraph of 60 to 120 words, like a photographer describing the shot.
                Describe the subject and every detail the user asked for, the setting, the light, the mood, the camera, lens and framing.
                If the user wants visible text in the image, copy that text exactly, inside quotes.
            """.trimIndent()
        }
        return """
            You are the prompt writer of a photorealistic image generator.
            The user describes an image in any language. Rewrite it in English for the image model.
            First write "translation": a literal, word-by-word faithful English translation of the user's text.
            Translate every noun exactly (manzana = apple, gallega = Galician, perro = dog). Do not substitute similar things.
            Then build "prompt" from that translation.
            Rules:
            - Keep EVERYTHING the user asked for: subjects, counts, colors, clothes, places, actions, style. Never drop or change a detail.
            - Add only what makes a better photograph: lighting, composition, camera, lens, realistic textures.
            - Do not add new people, objects or text that the user did not ask for.
            - Words the user wants written in the image (in quotes or in CAPITALS) are copied exactly, never translated.
            - If the user asks for a non-photographic style (painting, cartoon, 3D), keep that style instead of "photo".
            $style
            "negative": things to avoid, short English phrases separated by commas.
            "aspect": landscape for scenery, beaches, streets, rooms and groups; portrait only for one person or a tall subject; square for objects, food, animals close-up and top-down views; follow the user if they say it.
            "subject": the main subject in at most 5 English words.
            Answer only with the JSON object.
        """.trimIndent()
    }

    /** Two worked examples help a 0.8B model follow the format much more reliably. */
    fun fewShot(family: ModelFamily): List<Pair<String, String>> = when (family) {
        ModelFamily.SD15, ModelFamily.SDXL -> listOf(
            "una anciana sonriendo en un mercado de Marrakech" to
                """{"translation":"an old woman smiling in a market of Marrakech","subject":"smiling old woman","aspect":"portrait","prompt":"portrait of a smiling elderly Moroccan woman, deep wrinkles, colorful headscarf, standing at a busy Marrakech market stall, spices and lanterns in background, warm late afternoon sunlight, 85mm lens, f/1.8, shallow depth of field, RAW photo, photorealistic, sharp focus, natural skin texture, highly detailed","negative":"cartoon, painting, illustration, deformed face, extra fingers, blurry, low quality, watermark, text"}""",
            "un coche rojo antiguo en una carretera de montaña con niebla, formato panorámico" to
                """{"translation":"an old red car on a mountain road with fog, panoramic format","subject":"red vintage car","aspect":"wide","prompt":"red vintage 1960s sports car driving on a winding mountain road, thick morning fog, pine forest, soft diffused light, cinematic wide shot, 35mm lens, RAW photo, photorealistic, sharp focus, highly detailed","negative":"cartoon, painting, deformed car, blurry, low quality, oversaturated, watermark, text"}""",
        )
        ModelFamily.ZIMAGE -> listOf(
            "una anciana sonriendo en un mercado de Marrakech" to
                """{"translation":"an old woman smiling in a market of Marrakech","subject":"smiling old woman","aspect":"portrait","prompt":"A candid portrait photograph of an elderly Moroccan woman smiling warmly at the camera, her face full of deep wrinkles and wearing a bright patterned headscarf. She stands beside a crowded market stall in Marrakech, with pyramids of colorful spices and brass lanterns softly out of focus behind her. Warm late-afternoon sunlight falls across her face from the side. Shot on an 85mm lens at f/1.8 with shallow depth of field, natural skin texture, true-to-life colors.","negative":"cartoon, painting, deformed face, blurry, low quality"}""",
            "un cartel de neón que diga ABIERTO en una cafetería de noche" to
                """{"translation":"a neon sign that says ABIERTO in a coffee shop at night","subject":"neon sign in cafe","aspect":"landscape","prompt":"A night-time photograph of a small cozy coffee shop seen from the street, with a glowing red neon sign in the window that reads \"ABIERTO\" in clean capital letters. Warm yellow light spills from inside onto the wet sidewalk, reflecting the neon glow. A few empty wooden chairs are visible through the glass. Shot on a 35mm lens, realistic night exposure, subtle film grain, sharp focus on the sign.","negative":"misspelled text, extra letters, blurry, cartoon, low quality"}""",
        )
    }
}

/** Validates and cleans the LLM output so the image model always gets something sensible. */
object PromptPostProcessor {
    fun finish(obj: JsonObject, userText: String, family: ModelFamily): EnhancedPrompt {
        fun field(k: String) = obj[k]?.jsonPrimitive?.content?.trim().orEmpty()
        var prompt = field("prompt").replace(Regex("\\s+"), " ").trim().trim('"')
        if (prompt.length < 8) throw IOException("respuesta vacía")
        // The small LLM sometimes answers in Spanish; CLIP models need English, so fall back.
        if (looksSpanish(prompt) && family != ModelFamily.ZIMAGE) throw IOException("respuesta no está en inglés")

        if (family != ModelFamily.ZIMAGE) {
            prompt = limitWords(prompt, 70)
            if (!prompt.contains("photorealistic", ignoreCase = true) && !RuleBasedEnhancer.isNonPhotoStyle(userText)) {
                prompt = "$prompt, photorealistic"
            }
        } else {
            prompt = limitWords(prompt, 180)
        }
        val negative = mergeNegative(field("negative"), family)
        val aspect = RuleBasedEnhancer.explicitAspect(userText) ?: RuleBasedEnhancer.keywordAspect(userText)
            ?: Aspect.fromString(field("aspect")) ?: Aspect.SQUARE
        return EnhancedPrompt(prompt, negative, aspect, byLlm = true, subject = field("subject"))
    }

    private fun limitWords(s: String, max: Int): String {
        val words = s.split(' ')
        return if (words.size <= max) s else words.take(max).joinToString(" ").trimEnd(',', ' ')
    }

    fun mergeNegative(llm: String, family: ModelFamily): String {
        val base = RuleBasedEnhancer.defaultNegative(family)
        val parts = (llm.split(',') + base.split(','))
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() && it.length < 40 }
            .distinct()
        return parts.take(18).joinToString(", ")
    }

    private val spanishWords = setOf(" el ", " la ", " los ", " las ", " una ", " con ", " del ", " por ", " que ", " en un ", " de la ")
    fun looksSpanish(s: String): Boolean {
        val t = " ${s.lowercase()} "
        return spanishWords.count { it in t } >= 3
    }
}

/** Deterministic fallback, used when the LLM is missing, slow or returns garbage. */
object RuleBasedEnhancer {
    private val nonPhoto = listOf("pintura", "painting", "acuarela", "watercolor", "cartoon", "dibujo", "anime", "ilustración", "illustration", "3d", "óleo", "oil painting", "pixel art", "boceto", "sketch")

    fun isNonPhotoStyle(t: String) = nonPhoto.any { t.contains(it, ignoreCase = true) }

    fun explicitAspect(t: String): Aspect? {
        val s = t.lowercase()
        return when {
            "16:9" in s || "panorámic" in s || "panoramic" in s -> Aspect.WIDE
            "9:16" in s || "fondo de pantalla del móvil" in s || "wallpaper" in s && "móvil" in s -> Aspect.TALL
            "formato vertical" in s || "en vertical" in s -> Aspect.PORTRAIT
            "formato horizontal" in s || "en horizontal" in s -> Aspect.LANDSCAPE
            "cuadrad" in s || "1:1" in s -> Aspect.SQUARE
            else -> null
        }
    }

    /** Strong scene words decide the format; null when nothing clear is found. */
    fun keywordAspect(t: String): Aspect? {
        val s = t.lowercase()
        return when {
            listOf("cenital", "top-down", "desde arriba", "flat lay").any { it in s } -> Aspect.SQUARE
            listOf("retrato", "portrait", "selfie").any { it in s } -> Aspect.PORTRAIT
            listOf("paisaje", "landscape", "montaña", "playa", "beach", "calle", "street", "ciudad", "city", "skyline", "bosque", "forest", "atardecer", "sunset", "habitación", "salón", "cocina").any { it in s } -> Aspect.LANDSCAPE
            else -> null
        }
    }

    private fun guessAspect(t: String): Aspect {
        val s = t.lowercase()
        return explicitAspect(t) ?: keywordAspect(t) ?: when {
            listOf("persona", "mujer", "hombre", "niño", "niña", "chica", "chico", "abuel").any { it in s } -> Aspect.PORTRAIT
            else -> Aspect.SQUARE
        }
    }

    fun defaultNegative(family: ModelFamily): String = when (family) {
        ModelFamily.ZIMAGE -> "blurry, low quality, deformed, watermark"
        else -> "cartoon, painting, illustration, 3d render, deformed, bad anatomy, extra fingers, mutated hands, blurry, low quality, jpeg artifacts, watermark, text, signature"
    }

    fun enhance(text: String, family: ModelFamily): EnhancedPrompt {
        val clean = text.trim().replace(Regex("\\s+"), " ")
        val photo = !isNonPhotoStyle(clean)
        val prompt = when (family) {
            ModelFamily.ZIMAGE ->
                if (photo) "A highly detailed, photorealistic photograph: $clean. Natural light, realistic textures, sharp focus, shot on a professional camera with a 50mm lens."
                else "$clean. Highly detailed, beautiful composition."
            else ->
                if (photo) "$clean, RAW photo, photorealistic, sharp focus, natural lighting, highly detailed, 50mm lens"
                else "$clean, highly detailed, masterpiece"
        }
        return EnhancedPrompt(prompt, defaultNegative(family), guessAspect(clean), byLlm = false, subject = clean.take(40))
    }
}

/** Runs llama.cpp's `llama-server` on localhost and talks to its OpenAI-compatible API. */
class LlamaServer(private val platform: Platform, private val log: (String) -> Unit) {
    private var process: Process? = null
    private var port = 0
    private val json = Json { ignoreUnknownKeys = true }

    fun isAlive() = process?.isAlive == true

    suspend fun start() = withContext(Dispatchers.IO) {
        val model = platform.promptModel() ?: throw IOException("modelo de prompt no encontrado")
        port = ServerSocket(0).use { it.localPort }
        val threads = Runtime.getRuntime().availableProcessors().coerceIn(2, 6)
        val cmd = listOf(
            platform.llamaServerExecutable().absolutePath,
            "-m", model.absolutePath,
            "--host", "127.0.0.1",
            "--port", port.toString(),
            "-c", "4096",
            "-np", "1",
            "-t", threads.toString(),
            "--no-webui",
            "--reasoning", "off",
        )
        val pb = ProcessBuilder(cmd).redirectErrorStream(true)
        pb.environment().putAll(platform.processEnvironment())
        pb.directory(platform.dataDir)
        val p = pb.start()
        process = p
        // Drain output so the pipe never blocks; keep the tail for diagnostics.
        val tail = ArrayDeque<String>()
        Thread {
            try {
                p.inputStream.bufferedReader().forEachLine { line ->
                    synchronized(tail) { tail.addLast(line); if (tail.size > 30) tail.removeFirst() }
                }
            } catch (_: IOException) { }
        }.apply { isDaemon = true }.start()

        val deadline = System.currentTimeMillis() + 90_000
        while (System.currentTimeMillis() < deadline) {
            if (!p.isAlive) throw IOException("llama-server terminó: " + synchronized(tail) { tail.joinToString(" | ").takeLast(400) })
            try {
                val c = URI("http://127.0.0.1:$port/health").toURL().openConnection() as HttpURLConnection
                c.connectTimeout = 1000; c.readTimeout = 1000
                if (c.responseCode == 200) { c.disconnect(); log("Agente de prompt listo."); return@withContext }
                c.disconnect()
            } catch (_: IOException) { }
            delay(300)
        }
        stop()
        throw IOException("llama-server no arrancó a tiempo")
    }

    suspend fun chat(system: String, examples: List<Pair<String, String>>, user: String, schema: JsonObject): String = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            putJsonArray("messages") {
                add(buildJsonObject { put("role", "system"); put("content", system) })
                for ((u, a) in examples) {
                    add(buildJsonObject { put("role", "user"); put("content", u) })
                    add(buildJsonObject { put("role", "assistant"); put("content", a) })
                }
                add(buildJsonObject { put("role", "user"); put("content", user) })
            }
            put("temperature", 0.2)
            put("top_p", 0.9)
            put("max_tokens", 400)
            putJsonObject("chat_template_kwargs") { put("enable_thinking", false) }
            putJsonObject("response_format") {
                put("type", "json_schema")
                putJsonObject("json_schema") { put("name", "image_prompt"); put("schema", schema) }
            }
        }
        val c = URI("http://127.0.0.1:$port/v1/chat/completions").toURL().openConnection() as HttpURLConnection
        c.requestMethod = "POST"
        c.doOutput = true
        c.connectTimeout = 5000
        c.readTimeout = 120_000
        c.setRequestProperty("Content-Type", "application/json")
        c.outputStream.use { it.write(body.toString().toByteArray()) }
        if (c.responseCode != 200) throw IOException("HTTP ${c.responseCode}: " + (c.errorStream?.bufferedReader()?.readText()?.take(300) ?: ""))
        val resp = c.inputStream.bufferedReader().readText()
        c.disconnect()
        val root = json.parseToJsonElement(resp).jsonObject
        root["choices"]!!.jsonArray[0].jsonObject["message"]!!.jsonObject["content"]!!.jsonPrimitive.content
    }

    fun stop() {
        process?.let { p ->
            p.destroy()
            if (!p.waitFor(3, java.util.concurrent.TimeUnit.SECONDS)) p.destroyForcibly()
        }
        process = null
    }
}

