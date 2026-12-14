package app.artista.android

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import app.artista.ArtistaApplication
import app.artista.android.AvatarMedia.toBitmap
import app.artista.ui.ArtistaApp
import app.artista.ui.PickKind
import app.artista.ui.UiHooks
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.io.File

class MainActivity : ComponentActivity() {
    private var onPicked: ((String) -> Unit)? = null

    /** The Storage Access Framework gives a content:// URI; the core wants a file, so copy it to the cache. */
    private val picker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        val cb = onPicked ?: return@registerForActivityResult
        onPicked = null
        if (uri == null) return@registerForActivityResult
        lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            try {
                val name = contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(0) else null
                }?.replace(Regex("[^A-Za-z0-9._ -]"), "_") ?: "archivo"
                val dir = File(cacheDir, "picked").apply { deleteRecursively(); mkdirs() }
                val dst = File(dir, name)
                contentResolver.openInputStream(uri)?.use { input -> dst.outputStream().use { input.copyTo(it) } }
                runOnUiThread { cb(dst.absolutePath) }
            } catch (e: Exception) {
                runOnUiThread { Toast.makeText(this@MainActivity, "No pude abrir el archivo: ${e.message}", Toast.LENGTH_LONG).show() }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val controller = (application as ArtistaApplication).controller
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        // Keep the screen on while generating: some phones throttle the GPU when the screen goes off.
        lifecycleScope.launch {
            controller.state.map { it.busy }.distinctUntilChanged().collect { busy ->
                if (busy) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }
        val version = runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull() ?: ""
        val hooks = UiHooks(
            loadImage = { path, maxSide -> decode(path, maxSide) },
            copyText = { text ->
                getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Artista", text))
                runOnUiThread { Toast.makeText(this, "Copiado", Toast.LENGTH_SHORT).show() }
            },
            share = { path ->
                val uri = FileProvider.getUriForFile(this, "app.artista.files", File(path))
                val zip = path.endsWith(".zip", true)
                val send = Intent(Intent.ACTION_SEND).setType(if (zip) "application/zip" else "image/png").putExtra(Intent.EXTRA_STREAM, uri)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                startActivity(Intent.createChooser(send, if (zip) "Compartir avatar" else "Compartir imagen"))
            },
            appVersion = version,
            pixelsToImage = { it.toBitmap().asImageBitmap() },
            pickFile = { kind, cb ->
                onPicked = cb
                picker.launch(
                    when (kind) {
                        PickKind.IMAGE -> arrayOf("image/*")
                        PickKind.PACK -> arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")
                        PickKind.CLIP -> arrayOf("video/*", "image/gif")
                    },
                )
            },
        )
        setContent { ArtistaApp(controller, hooks) }
    }

    private fun decode(path: String, maxSide: Int) = run {
        val opts = BitmapFactory.Options()
        if (maxSide > 0) {
            opts.inJustDecodeBounds = true
            BitmapFactory.decodeFile(path, opts)
            var sample = 1
            while (maxOf(opts.outWidth, opts.outHeight) / (sample * 2) >= maxSide) sample *= 2
            opts.inJustDecodeBounds = false
            opts.inSampleSize = sample
        }
        BitmapFactory.decodeFile(path, opts)?.asImageBitmap()
    }
}
