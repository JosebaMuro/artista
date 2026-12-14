package app.artista.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.artista.core.ArtistaController
import app.artista.core.Aspect
import app.artista.core.DeviceKind
import app.artista.core.Phase
import app.artista.core.Rgba
import app.artista.core.Support
import app.artista.core.TierState
import app.artista.core.UiState
import app.artista.core.formatBytes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Platform hooks the shared UI needs. */
class UiHooks(
    /** Decode an image file; maxSide > 0 asks for a thumbnail. */
    val loadImage: (path: String, maxSide: Int) -> ImageBitmap?,
    val copyText: (String) -> Unit,
    val share: ((path: String) -> Unit)? = null,
    val openFolder: ((path: String) -> Unit)? = null,
    val appVersion: String = "",
    /** Turns decoded avatar frames into images. */
    val pixelsToImage: (Rgba) -> ImageBitmap,
    /** Lets the user choose a file; the callback gets a readable local path. */
    val pickFile: ((kind: PickKind, onPicked: (String) -> Unit) -> Unit)? = null,
)

private enum class Tab(val label: String) { CREATE("Crear"), AVATARS("Avatares"), MODELS("Modelos"), GALLERY("Galería"), SETTINGS("Ajustes") }

private val ArtistaColors = darkColorScheme(
    primary = Color(0xFFE8B86D),
    onPrimary = Color(0xFF2B1D05),
    secondary = Color(0xFF9CC9B8),
    background = Color(0xFF121212),
    surface = Color(0xFF1C1B1A),
    surfaceVariant = Color(0xFF2A2826),
)

@Composable
fun ArtistaApp(controller: ArtistaController, hooks: UiHooks) {
    val state by controller.state.collectAsState()
    var tab by remember { mutableStateOf(Tab.CREATE) }
    var viewer by remember { mutableStateOf<String?>(null) }

    MaterialTheme(colorScheme = ArtistaColors) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            if (state.phase == Phase.STARTING) {
                Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Artista", style = MaterialTheme.typography.headlineLarge, color = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.height(16.dp))
                    CircularProgressIndicator()
                    Spacer(Modifier.height(12.dp))
                    Text(state.startupMessage)
                }
                return@Surface
            }
            Column(Modifier.fillMaxSize()) {
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    HeaderAvatar(state, controller, hooks) { tab = Tab.AVATARS }
                    Text("Artista", fontWeight = FontWeight.Bold, fontSize = 20.sp, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(end = 8.dp))
                    Tab.entries.forEach { t -> FilterChip(selected = tab == t, onClick = { tab = t }, label = { Text(t.label) }) }
                }
                HorizontalDivider()
                Box(Modifier.fillMaxSize()) {
                    when (tab) {
                        Tab.CREATE -> CreateScreen(state, controller, hooks, onOpen = { viewer = it }, goToModels = { tab = Tab.MODELS }, makeAvatar = { p ->
                            controller.createAvatarFromImage(p, "", controller.avatarMaker.defaultFormat(), false); tab = Tab.AVATARS
                        })
                        Tab.AVATARS -> AvatarsScreen(state, controller, hooks)
                        Tab.MODELS -> ModelsScreen(state, controller)
                        Tab.GALLERY -> GalleryScreen(state, hooks) { viewer = it }
                        Tab.SETTINGS -> SettingsScreen(state, controller, hooks)
                    }
                }
            }
            state.error?.let { err ->
                AlertDialog(
                    onDismissRequest = controller::dismissError,
                    confirmButton = { TextButton(onClick = controller::dismissError) { Text("Vale") } },
                    title = { Text("Aviso") },
                    text = { Text(err) },
                )
            }
            viewer?.let { path ->
                ImageViewer(path, hooks, makeAvatar = if (state.busy) null else ({
                    controller.createAvatarFromImage(path, "", controller.avatarMaker.defaultFormat(), false); viewer = null; tab = Tab.AVATARS
                })) { viewer = null }
            }
        }
    }
}

@Composable
private fun CreateScreen(state: UiState, c: ArtistaController, hooks: UiHooks, onOpen: (String) -> Unit, goToModels: () -> Unit, makeAvatar: (String) -> Unit) {
    val tier = state.selectedTier
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedTextField(
            value = state.userPrompt,
            onValueChange = c::setPrompt,
            modifier = Modifier.fillMaxWidth(),
            label = { Text("¿Qué quieres ver? (en cualquier idioma)") },
            minLines = 3,
            enabled = !state.busy,
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Switch(checked = state.enhanceEnabled, onCheckedChange = c::setEnhance, enabled = !state.busy)
            Spacer(Modifier.size(8.dp))
            Column(Modifier.weight(1f)) {
                Text("Mejorar el prompt con el agente")
                Text(
                    if (state.agentAvailable) "Traduce y detalla tu idea para el modelo elegido (local, sin internet)."
                    else "Agente no disponible en esta compilación; se usan reglas básicas.",
                    style = MaterialTheme.typography.bodySmall, color = Color.Gray,
                )
            }
            if (state.enhanceEnabled) OutlinedButton(onClick = c::enhanceOnly, enabled = !state.busy && state.userPrompt.isNotBlank()) { Text("Ver prompt") }
        }
        state.enhanced?.takeIf { state.enhancedFor == state.userPrompt }?.let { e ->
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                Column(Modifier.padding(12.dp)) {
                    Text(if (e.byLlm) "Prompt del agente (puedes editarlo)" else "Prompt (reglas básicas, puedes editarlo)", style = MaterialTheme.typography.labelMedium)
                    OutlinedTextField(value = e.prompt, onValueChange = c::editEnhanced, modifier = Modifier.fillMaxWidth(), enabled = !state.busy, textStyle = MaterialTheme.typography.bodySmall)
                    Text("Formato sugerido: ${e.aspect.label}", style = MaterialTheme.typography.bodySmall, color = Color.Gray)
                }
            }
        }

        Text("Modelo", style = MaterialTheme.typography.labelLarge)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
            state.tiers.forEach { t ->
                FilterChip(
                    selected = t.tier.id == state.selectedTierId,
                    onClick = { c.selectTier(t.tier.id) },
                    enabled = !state.busy,
                    label = { Text(t.tier.name + if (t.downloaded) "" else " ↓") },
                )
            }
        }
        Text("Formato", style = MaterialTheme.typography.labelLarge)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
            FilterChip(selected = state.aspectOverride == null, onClick = { c.setAspect(null) }, label = { Text("Auto") }, enabled = !state.busy)
            listOf(Aspect.SQUARE, Aspect.PORTRAIT, Aspect.LANDSCAPE, Aspect.TALL, Aspect.WIDE).forEach { a ->
                FilterChip(selected = state.aspectOverride == a, onClick = { c.setAspect(a) }, label = { Text("${a.ratioW}:${a.ratioH}") }, enabled = !state.busy)
            }
        }

        if (tier != null && !tier.downloaded) {
            Card(Modifier.fillMaxWidth()) {
                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("El modelo ${tier.tier.name} no está descargado (${formatBytes(tier.tier.totalBytes)}).", Modifier.weight(1f))
                    TextButton(onClick = goToModels) { Text("Ir a Modelos") }
                }
            }
        }

        if (state.busy) {
            val p = state.progress
            Text(p?.let { if (it.steps > 0) "${it.stage}: paso ${it.step} de ${it.steps}" else it.stage } ?: "Trabajando…")
            if (p != null && p.steps > 0) LinearProgressIndicator(progress = { p.fraction }, modifier = Modifier.fillMaxWidth())
            else LinearProgressIndicator(Modifier.fillMaxWidth())
            OutlinedButton(onClick = c::cancel) { Text("Cancelar") }
        } else {
            Button(
                onClick = { c.generate() },
                enabled = tier?.downloaded == true && state.userPrompt.isNotBlank(),
                modifier = Modifier.fillMaxWidth().height(52.dp),
            ) { Text("Generar imagen", fontSize = 17.sp) }
        }

        state.lastImage?.let { path ->
            val bmp = rememberImage(path, 0, hooks)
            if (bmp != null) {
                Image(
                    bmp, contentDescription = "Imagen generada",
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { onOpen(path) },
                    contentScale = ContentScale.FillWidth,
                )
            }
            state.lastInfo?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Color.Gray) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
                OutlinedButton(onClick = { c.generate() }, enabled = !state.busy && tier?.downloaded == true) { Text("Otra variación") }
                OutlinedButton(onClick = { makeAvatar(path) }, enabled = !state.busy) { Text("Crear avatar") }
                hooks.share?.let { s -> OutlinedButton(onClick = { s(path) }) { Text("Compartir") } }
                hooks.openFolder?.let { o -> OutlinedButton(onClick = { o(path) }) { Text("Abrir carpeta") } }
            }
        }
    }
}

@Composable
private fun ModelsScreen(state: UiState, c: ArtistaController) {
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Spacer(Modifier.height(8.dp))
            Text("Solo se descargan los modelos de imagen. El agente de prompt y los motores ya vienen dentro de la app.", style = MaterialTheme.typography.bodySmall, color = Color.Gray)
        }
        items(state.tiers, key = { it.tier.id }) { t -> TierCard(t, state, c) }
        item { Spacer(Modifier.height(24.dp)) }
    }
}

@Composable
private fun TierCard(t: TierState, state: UiState, c: ArtistaController) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(t.tier.name, fontWeight = FontWeight.Bold, fontSize = 18.sp, modifier = Modifier.weight(1f))
                if (t.recommended) Badge("Recomendado")
                if (t.tier.androidSupport == Support.EXPERIMENTAL && state.hardware?.os == app.artista.core.OsKind.ANDROID) Badge("Experimental")
            }
            Text(t.tier.description, style = MaterialTheme.typography.bodyMedium)
            Text("${formatBytes(t.tier.totalBytes)} · necesita ~${t.tier.minMemoryGb} GB de memoria · licencia ${t.tier.license}", style = MaterialTheme.typography.bodySmall, color = Color.Gray)
            if (!t.fitsDevice) Text("Puede que tu dispositivo no tenga memoria suficiente para este modelo.", color = Color(0xFFFFB4A9), style = MaterialTheme.typography.bodySmall)
            val d = t.download
            when {
                d != null -> {
                    LinearProgressIndicator(progress = { d.fraction }, modifier = Modifier.fillMaxWidth())
                    Text("${d.fileName}: ${formatBytes(d.downloaded)} de ${formatBytes(d.total)}" + if (d.bytesPerSecond > 0) " · ${formatBytes(d.bytesPerSecond)}/s" else "", style = MaterialTheme.typography.bodySmall)
                    OutlinedButton(onClick = { c.cancelDownload(t.tier.id) }) { Text("Pausar") }
                }
                t.downloaded -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { c.selectTier(t.tier.id) }, enabled = t.tier.id != state.selectedTierId) { Text(if (t.tier.id == state.selectedTierId) "En uso" else "Usar") }
                    OutlinedButton(onClick = { c.deleteTier(t.tier.id) }, enabled = !state.busy) { Text("Borrar") }
                }
                else -> Button(onClick = { c.download(t.tier.id) }) { Text("Descargar") }
            }
            t.downloadError?.let { Text(it, color = Color(0xFFFFB4A9), style = MaterialTheme.typography.bodySmall) }
        }
    }
}

@Composable
private fun Badge(text: String) {
    Text(
        text,
        modifier = Modifier.padding(start = 6.dp).background(MaterialTheme.colorScheme.primary.copy(alpha = 0.2f), RoundedCornerShape(6.dp)).padding(horizontal = 6.dp, vertical = 2.dp),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.primary,
    )
}

@Composable
private fun GalleryScreen(state: UiState, hooks: UiHooks, onOpen: (String) -> Unit) {
    if (state.gallery.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("Aún no has generado imágenes.", color = Color.Gray) }
        return
    }
    LazyVerticalGrid(GridCells.Adaptive(140.dp), Modifier.fillMaxSize().padding(8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        items(state.gallery, key = { it }) { path ->
            val bmp = rememberImage(path, 384, hooks)
            Box(Modifier.aspectRatio(1f).clip(RoundedCornerShape(8.dp)).background(Color.DarkGray).clickable { onOpen(path) }) {
                if (bmp != null) Image(bmp, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            }
        }
    }
}

@Composable
private fun SettingsScreen(state: UiState, c: ArtistaController, hooks: UiHooks) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        val hw = state.hardware
        Text("Tu dispositivo", style = MaterialTheme.typography.titleMedium)
        if (hw != null) {
            Text("${hw.deviceName}\nCPU: ${hw.cpuName} (${hw.cpuCores} núcleos)\nRAM: ${"%.1f".format(hw.ramGb)} GB" +
                (if (hw.socModel.isNotEmpty()) "\nSoC: ${hw.socManufacturer} ${hw.socModel}" else "") +
                (if (hw.gpuName.isNotEmpty()) "\nGPU: ${hw.gpuName}" else ""), style = MaterialTheme.typography.bodyMedium)
        }
        HorizontalDivider()
        Text("Acelerador", style = MaterialTheme.typography.titleMedium)
        Text("En automático Artista prueba la GPU y, si falla, pasa a la CPU. Puedes forzar uno concreto.", style = MaterialTheme.typography.bodySmall, color = Color.Gray)
        ChoiceRow("Automático (recomendado)", state.backendOverride == null) { c.setBackendOverride(null) }
        state.devices.forEach { d ->
            val note = when {
                d.kind == DeviceKind.NPU -> " — experimental"
                d.isSoftware -> " — emulado, lento"
                else -> ""
            }
            ChoiceRow(d.label + note, state.backendOverride == d.name) { c.setBackendOverride(d.name) }
        }
        HorizontalDivider()
        Text("Informar de un problema", style = MaterialTheme.typography.titleMedium)
        Text("Copia el diagnóstico y pégalo en un issue de GitHub: github.com/JosebaMuro/artista/issues", style = MaterialTheme.typography.bodySmall, color = Color.Gray)
        OutlinedButton(onClick = { hooks.copyText(c.diagnostics()) }) { Text("Copiar diagnóstico") }
        Text("Registro", style = MaterialTheme.typography.titleMedium)
        Surface(color = Color.Black, shape = RoundedCornerShape(8.dp), modifier = Modifier.fillMaxWidth()) {
            Text(
                state.log.takeLast(60).joinToString("\n"),
                modifier = Modifier.padding(8.dp),
                fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = Color(0xFFB0B0B0),
            )
        }
        if (hooks.appVersion.isNotEmpty()) Text("Artista ${hooks.appVersion} · beta", style = MaterialTheme.typography.bodySmall, color = Color.Gray)
    }
}

@Composable
private fun ChoiceRow(text: String, selected: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(if (selected) "●" else "○", color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(end = 10.dp))
        Text(text)
    }
}

@Composable
private fun ImageViewer(path: String, hooks: UiHooks, makeAvatar: (() -> Unit)? = null, onClose: () -> Unit) {
    val bmp = rememberImage(path, 0, hooks)
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.95f)).clickable(onClick = onClose), contentAlignment = Alignment.Center) {
        if (bmp != null) Image(bmp, null, Modifier.fillMaxSize().padding(8.dp), contentScale = ContentScale.Fit)
        Row(Modifier.align(Alignment.BottomCenter).padding(16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            hooks.share?.let { s -> Button(onClick = { s(path) }) { Text("Compartir") } }
            hooks.openFolder?.let { o -> Button(onClick = { o(path) }) { Text("Abrir carpeta") } }
            makeAvatar?.let { m -> Button(onClick = m) { Text("Crear avatar") } }
            OutlinedButton(onClick = onClose) { Text("Cerrar") }
        }
    }
}

@Composable
private fun rememberImage(path: String, maxSide: Int, hooks: UiHooks): ImageBitmap? {
    val v by produceState<ImageBitmap?>(null, path, maxSide) {
        value = withContext(Dispatchers.IO) { runCatching { hooks.loadImage(path, maxSide) }.getOrNull() }
    }
    return v
}
