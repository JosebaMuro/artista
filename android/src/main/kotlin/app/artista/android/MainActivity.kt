package app.artista.android

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.BitmapFactory
import android.os.Bundle
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import app.artista.ArtistaApplication
import app.artista.ui.ArtistaApp
import app.artista.ui.UiHooks
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.io.File

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val controller = (application as ArtistaApplication).controller
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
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
                val send = Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM, uri)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                startActivity(Intent.createChooser(send, "Compartir imagen"))
            },
            appVersion = version,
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
