package app.artista

import android.app.Application
import android.content.Intent
import app.artista.android.AndroidPlatform
import app.artista.android.WorkService
import app.artista.core.ArtistaController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class ArtistaApplication : Application() {
    lateinit var controller: ArtistaController
        private set

    override fun onCreate() {
        super.onCreate()
        controller = ArtistaController(AndroidPlatform(this))
        controller.start()
        // Keep the process alive (foreground service) while downloading or generating.
        CoroutineScope(SupervisorJob() + Dispatchers.Main).launch {
            controller.state
                .map { s -> s.busy || s.tiers.any { it.download != null } }
                .distinctUntilChanged()
                .collect { active ->
                    val i = Intent(this@ArtistaApplication, WorkService::class.java)
                    if (active) runCatching { startForegroundService(i) } else stopService(i)
                }
        }
    }
}
