package app.artista.desktop

import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import app.artista.core.ArtistaController
import app.artista.ui.ArtistaApp
import app.artista.ui.UiHooks
import org.jetbrains.skia.Image
import java.awt.Desktop
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import java.io.File

fun main() {
    val controller = ArtistaController(DesktopPlatform())
    controller.start()
    val hooks = UiHooks(
        loadImage = { path, maxSide -> decode(path, maxSide) },
        copyText = { Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(it), null) },
        openFolder = { path ->
            runCatching { Desktop.getDesktop().open(File(path).parentFile) }
        },
        appVersion = System.getProperty("jpackage.app-version") ?: "dev",
    )
    application {
        Window(
            onCloseRequest = { controller.shutdown(); exitApplication() },
            title = "Artista",
            state = rememberWindowState(width = 1100.dp, height = 860.dp),
        ) {
            ArtistaApp(controller, hooks)
        }
    }
}

private fun decode(path: String, maxSide: Int) = run {
    val img = Image.makeFromEncoded(File(path).readBytes())
    if (maxSide <= 0 || maxOf(img.width, img.height) <= maxSide) return@run img.toComposeImageBitmap()
    val scale = maxSide.toFloat() / maxOf(img.width, img.height)
    val w = (img.width * scale).toInt().coerceAtLeast(1)
    val h = (img.height * scale).toInt().coerceAtLeast(1)
    val surface = org.jetbrains.skia.Surface.makeRasterN32Premul(w, h)
    surface.canvas.drawImageRect(img, org.jetbrains.skia.Rect.makeWH(w.toFloat(), h.toFloat()))
    surface.makeImageSnapshot().toComposeImageBitmap()
}
