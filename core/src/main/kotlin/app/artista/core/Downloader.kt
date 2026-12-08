package app.artista.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URI
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext

data class DownloadProgress(val fileName: String, val downloaded: Long, val total: Long, val bytesPerSecond: Long) {
    val fraction: Float get() = if (total > 0) (downloaded.toFloat() / total).coerceIn(0f, 1f) else 0f
}

/** Resumable HTTP downloader with SHA-256 verification. Only image models are ever downloaded. */
class Downloader(private val userAgent: String = "Artista/0.1 (+https://github.com/JosebaMuro/artista)") {

    fun isComplete(dir: File, file: ModelFile): Boolean {
        val f = File(dir, file.fileName)
        return f.isFile && f.length() == file.sizeBytes && File(dir, file.fileName + ".ok").isFile
    }

    fun isTierReady(dir: File, tier: ModelTier) = tier.files.all { isComplete(dir, it) }

    fun deleteTier(dir: File, tier: ModelTier) {
        // Files may be shared between tiers in the future; only delete files no other ready tier uses.
        val keep = Catalog.all.filter { it.id != tier.id && isTierReady(dir, it) }
            .flatMap { t -> t.files.map { it.fileName } }.toSet()
        tier.files.filter { it.fileName !in keep }.forEach {
            File(dir, it.fileName).delete()
            File(dir, it.fileName + ".part").delete()
            File(dir, it.fileName + ".ok").delete()
        }
    }

    suspend fun download(dir: File, file: ModelFile, onProgress: (DownloadProgress) -> Unit) = withContext(Dispatchers.IO) {
        dir.mkdirs()
        if (isComplete(dir, file)) return@withContext
        val target = File(dir, file.fileName)
        val part = File(dir, file.fileName + ".part")
        val freeBytes = dir.usableSpace
        val needed = file.sizeBytes - (if (part.exists()) part.length() else 0L)
        if (freeBytes in 1 until needed + 200_000_000L) {
            throw IOException("No hay espacio suficiente: faltan ${formatBytes(needed)} y quedan ${formatBytes(freeBytes)} libres.")
        }

        var attempt = 0
        while (true) {
            try {
                fetch(file, part, onProgress)
                break
            } catch (e: IOException) {
                coroutineContext.ensureActive()
                if (++attempt >= 5) throw e
                Thread.sleep(2000L * attempt)
            }
        }

        if (part.length() != file.sizeBytes) {
            throw IOException("Descarga incompleta de ${file.fileName}: ${part.length()} de ${file.sizeBytes} bytes.")
        }
        onProgress(DownloadProgress(file.fileName + " (verificando)", file.sizeBytes, file.sizeBytes, 0))
        val digest = sha256(part)
        if (!digest.equals(file.sha256, ignoreCase = true)) {
            part.delete()
            throw IOException("El archivo ${file.fileName} está dañado (SHA-256 no coincide). Vuelve a descargarlo.")
        }
        target.delete()
        if (!part.renameTo(target)) throw IOException("No se pudo mover ${part.name}")
        File(dir, file.fileName + ".ok").writeText(digest)
    }

    private suspend fun fetch(file: ModelFile, part: File, onProgress: (DownloadProgress) -> Unit) {
        val start = if (part.exists()) part.length() else 0L
        if (start == file.sizeBytes) return
        if (start > file.sizeBytes) part.delete()

        var url = URI(file.url).toURL()
        var conn: HttpURLConnection
        var redirects = 0
        while (true) {
            conn = url.openConnection() as HttpURLConnection
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 30_000
            conn.readTimeout = 60_000
            conn.setRequestProperty("User-Agent", userAgent)
            if (start > 0) conn.setRequestProperty("Range", "bytes=$start-")
            val code = conn.responseCode
            if (code in 300..399) {
                val loc = conn.getHeaderField("Location") ?: throw IOException("Redirección sin destino")
                url = url.toURI().resolve(loc).toURL()
                conn.disconnect()
                if (++redirects > 10) throw IOException("Demasiadas redirecciones")
                continue
            }
            if (code != 200 && code != 206) throw IOException("HTTP $code al descargar ${file.fileName}")
            break
        }

        val resume = conn.responseCode == 206
        RandomAccessFile(part, "rw").use { raf ->
            var pos = if (resume) start else 0L
            raf.setLength(pos)
            raf.seek(pos)
            conn.inputStream.use { input ->
                val buf = ByteArray(1 shl 20)
                var lastReport = 0L
                var windowStart = System.nanoTime()
                var windowBytes = 0L
                var speed = 0L
                while (true) {
                    coroutineContext.ensureActive()
                    val n = input.read(buf)
                    if (n < 0) break
                    raf.write(buf, 0, n)
                    pos += n
                    windowBytes += n
                    val now = System.nanoTime()
                    if (now - windowStart > 1_000_000_000L) {
                        speed = windowBytes * 1_000_000_000L / (now - windowStart)
                        windowStart = now
                        windowBytes = 0
                    }
                    if (now - lastReport > 250_000_000L) {
                        lastReport = now
                        onProgress(DownloadProgress(file.fileName, pos, file.sizeBytes, speed))
                    }
                }
            }
        }
        conn.disconnect()
    }

    companion object {
        fun sha256(f: File): String {
            val md = MessageDigest.getInstance("SHA-256")
            f.inputStream().buffered(1 shl 20).use { input ->
                val buf = ByteArray(1 shl 20)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    md.update(buf, 0, n)
                }
            }
            return md.digest().joinToString("") { "%02x".format(it) }
        }
    }
}

fun formatBytes(b: Long): String = when {
    b >= 1_073_741_824L -> "%.1f GB".format(b / 1_073_741_824.0)
    b >= 1_048_576L -> "%.0f MB".format(b / 1_048_576.0)
    else -> "${b / 1024} KB"
}
