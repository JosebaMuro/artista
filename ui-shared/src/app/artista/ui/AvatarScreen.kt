package app.artista.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.artista.core.ArtistaController
import app.artista.core.Avatar
import app.artista.core.AvatarStore
import app.artista.core.ClipFormat
import app.artista.core.UiState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** What a file picker should offer. */
enum class PickKind { IMAGE, PACK, CLIP }

/** Decoded clips kept in memory, so switching states or tabs does not decode them again. */
private object ClipCache {
    private val map = object : LinkedHashMap<String, Pair<List<ImageBitmap>, List<Int>>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<List<ImageBitmap>, List<Int>>>?) = size > 24
    }
    @Synchronized fun get(k: String) = map[k]
    @Synchronized fun put(k: String, v: Pair<List<ImageBitmap>, List<Int>>) { map[k] = v }
}

/** An avatar playing the clip of one state in a loop (the still while it loads). */
@Composable
fun AvatarView(controller: ArtistaController, avatar: Avatar, state: String, size: Dp, hooks: UiHooks, modifier: Modifier = Modifier) {
    val px = (size.value * 2).toInt().coerceIn(64, 480)
    val key = "${avatar.id}:${avatar.rev}:$state:$px"
    val clip by produceState(ClipCache.get(key), key) {
        if (value == null) {
            value = withContext(Dispatchers.IO) {
                runCatching {
                    controller.avatarClip(avatar, state, px)?.let { c -> c.frames.map(hooks.pixelsToImage) to c.delaysMs }
                }.getOrNull()
            }?.also { ClipCache.put(key, it) }
        }
    }
    var frame by remember(key) { mutableIntStateOf(0) }
    val c = clip
    LaunchedEffect(key, c) {
        if (c == null || c.first.size < 2) return@LaunchedEffect
        while (true) {
            delay(c.second[frame % c.second.size].toLong().coerceAtLeast(16))
            frame = (frame + 1) % c.first.size
        }
    }
    Box(modifier.size(size).clip(RoundedCornerShape(size / 5)).background(Color.DarkGray), contentAlignment = Alignment.Center) {
        if (c != null && c.first.isNotEmpty()) Image(c.first[frame % c.first.size], avatar.name, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else Text(avatar.name.take(1).uppercase(), color = Color.LightGray)
    }
}

@Composable
internal fun AvatarsScreen(state: UiState, c: ArtistaController, hooks: UiHooks) {
    var name by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }
    var aiPoses by remember { mutableStateOf(false) }
    var format by remember(state.avatarFormats) { mutableStateOf(state.avatarFormats.first()) }
    var pickFromGallery by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<String?>(null) }
    var confirmDelete by remember { mutableStateOf<Avatar?>(null) }
    val tier = state.selectedTier

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Avatares", style = MaterialTheme.typography.titleLarge)
        Text(
            "El sistema de Infinito Avatares: una imagen fija y un clip en bucle por estado (en reposo, pensando, creando algo, ¡hecho!…). " +
                "El avatar elegido acompaña a Artista y cambia según lo que hace. Se importan y exportan como paquetes Muse, compatibles con Infinito.",
            style = MaterialTheme.typography.bodySmall, color = Color.Gray,
        )

        if (state.busy) {
            val p = state.progress
            Text(p?.let { if (it.steps > 0) "${it.stage}: paso ${it.step} de ${it.steps}" else it.stage } ?: "Trabajando…")
            if (p != null && p.steps > 0) LinearProgressIndicator(progress = { p.fraction }, modifier = Modifier.fillMaxWidth())
            else LinearProgressIndicator(Modifier.fillMaxWidth())
            OutlinedButton(onClick = c::cancel) { Text("Cancelar") }
        }

        if (state.avatarNotes.isNotEmpty() || state.lastExport != null) {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    state.avatarNotes.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        state.lastExport?.let { path ->
                            hooks.share?.let { s -> OutlinedButton(onClick = { s(path) }) { Text("Compartir") } }
                            hooks.openFolder?.let { o -> OutlinedButton(onClick = { o(path) }) { Text("Abrir carpeta") } }
                        }
                        TextButton(onClick = c::dismissAvatarNotes) { Text("Vale") }
                    }
                }
            }
        }

        // ---------- New avatar ----------
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Nuevo avatar", fontWeight = FontWeight.Bold)
                OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), label = { Text("Nombre (opcional)") }, singleLine = true, enabled = !state.busy)
                OutlinedTextField(
                    description, { description = it }, Modifier.fillMaxWidth(), minLines = 2, enabled = !state.busy,
                    label = { Text("Descríbelo y Artista dibuja el retrato") },
                    placeholder = { Text("una exploradora pelirroja con gafas de aviador, sonriente") },
                )
                Button(
                    onClick = { c.createAvatarFromPrompt(description, name, format, aiPoses) },
                    enabled = !state.busy && description.isNotBlank() && tier?.downloaded == true,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(if (tier?.downloaded == true) "Crear con ${tier.tier.name}" else "Descarga un modelo para crear con Artista") }
                Text("O anima una imagen que ya tienes:", style = MaterialTheme.typography.bodySmall, color = Color.Gray)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
                    state.lastImage?.let { path ->
                        OutlinedButton(onClick = { c.createAvatarFromImage(path, name, format, aiPoses) }, enabled = !state.busy) { Text("Última imagen") }
                    }
                    OutlinedButton(onClick = { pickFromGallery = true }, enabled = !state.busy && state.gallery.isNotEmpty()) { Text("De la galería") }
                    hooks.pickFile?.let { pick ->
                        OutlinedButton(onClick = { pick(PickKind.IMAGE) { p -> c.createAvatarFromImage(p, name, format, aiPoses) } }, enabled = !state.busy) { Text("Desde un archivo") }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Switch(aiPoses, { aiPoses = it }, enabled = !state.busy)
                    Spacer(Modifier.width(8.dp))
                    Column(Modifier.weight(1f)) {
                        Text("Poses con IA")
                        Text(
                            "Artista dibuja con ${tier?.tier?.name ?: "el modelo elegido"} una pose distinta para «pensando», «creando algo» y «¡hecho!» a partir de la imagen. " +
                                "Más lento; sin esta opción se anima la misma imagen, sin IA.",
                            style = MaterialTheme.typography.bodySmall, color = Color.Gray,
                        )
                    }
                }
                if (state.avatarFormats.size > 1) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("Clips:", style = MaterialTheme.typography.labelLarge)
                        state.avatarFormats.forEach { f -> FilterChip(selected = format == f, onClick = { format = f }, label = { Text(f.label) }, enabled = !state.busy) }
                    }
                }
                hooks.pickFile?.let { pick ->
                    HorizontalDivider()
                    OutlinedButton(onClick = { pick(PickKind.PACK) { p -> c.importAvatar(p) } }, enabled = !state.busy) { Text("Importar paquete (Infinito / Muse .zip)") }
                }
            }
        }

        // ---------- My avatars ----------
        if (state.avatars.isEmpty()) {
            Text("Aún no tienes avatares.", color = Color.Gray)
        }
        state.avatars.forEach { a ->
            AvatarCard(a, state, c, hooks, editing == a.id, format, aiPoses,
                onEdit = { editing = if (editing == a.id) null else a.id },
                onDelete = { confirmDelete = a })
        }
        Spacer(Modifier.height(24.dp))
    }

    if (pickFromGallery) {
        AlertDialog(
            onDismissRequest = { pickFromGallery = false },
            confirmButton = { TextButton(onClick = { pickFromGallery = false }) { Text("Cerrar") } },
            title = { Text("Elige una imagen") },
            text = {
                LazyVerticalGrid(GridCells.Adaptive(96.dp), Modifier.heightIn(max = 420.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(state.gallery, key = { it }) { path ->
                        val bmp by produceState<ImageBitmap?>(null, path) { value = withContext(Dispatchers.IO) { runCatching { hooks.loadImage(path, 256) }.getOrNull() } }
                        Box(Modifier.aspectRatio(1f).clip(RoundedCornerShape(8.dp)).background(Color.DarkGray).clickable {
                            pickFromGallery = false
                            c.createAvatarFromImage(path, name, format, aiPoses)
                        }) { bmp?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) } }
                    }
                }
            },
        )
    }
    confirmDelete?.let { a ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            confirmButton = { TextButton(onClick = { c.deleteAvatar(a.id); confirmDelete = null; if (editing == a.id) editing = null }) { Text("Borrar") } },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("Cancelar") } },
            title = { Text("¿Borrar «${a.name}»?") },
            text = { Text("Se borran su imagen y sus clips. Si quieres conservarlo, expórtalo antes.") },
        )
    }
}

@Composable
private fun AvatarCard(
    a: Avatar, state: UiState, c: ArtistaController, hooks: UiHooks, expanded: Boolean,
    format: ClipFormat, aiPoses: Boolean, onEdit: () -> Unit, onDelete: () -> Unit,
) {
    val inUse = state.botAvatarId == a.id
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AvatarView(c, a, if (inUse) state.avatarState else "idle", 88.dp, hooks)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(a.name, fontWeight = FontWeight.Bold)
                    a.source?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Color.Gray) }
                    Text("${a.states.size} clips", style = MaterialTheme.typography.bodySmall, color = Color.Gray)
                    if (inUse) Text("Acompaña a Artista", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
                if (inUse) OutlinedButton(onClick = { c.useAvatar(null) }) { Text("Quitar") }
                else Button(onClick = { c.useAvatar(a.id) }) { Text("Usar") }
                OutlinedButton(onClick = onEdit) { Text(if (expanded) "Cerrar editor" else "Editar") }
                OutlinedButton(onClick = { c.exportAvatar(a.id) }, enabled = !state.busy) { Text("Exportar") }
                TextButton(onClick = onDelete, enabled = !state.busy) { Text("Borrar") }
            }
            if (expanded) AvatarEditor(a, state, c, hooks, format, aiPoses)
        }
    }
}

/** Like Infinito's editor: redo, change or remove each state's clip, change the still and rename. */
@Composable
private fun AvatarEditor(a: Avatar, state: UiState, c: ArtistaController, hooks: UiHooks, format: ClipFormat, aiPoses: Boolean) {
    var newName by remember(a.id) { mutableStateOf(a.name) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        HorizontalDivider()
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(newName, { newName = it }, Modifier.weight(1f), label = { Text("Nombre") }, singleLine = true, enabled = !state.busy)
            Spacer(Modifier.width(8.dp))
            OutlinedButton(onClick = { c.renameAvatar(a.id, newName) }, enabled = !state.busy && newName.isNotBlank() && newName != a.name) { Text("Guardar") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
            OutlinedButton(onClick = { c.reanimateAvatar(a.id, null, format, aiPoses) }, enabled = !state.busy) { Text("Rehacer todos") }
            hooks.pickFile?.let { pick ->
                OutlinedButton(onClick = { pick(PickKind.IMAGE) { p -> c.setAvatarStill(a.id, p) } }, enabled = !state.busy) { Text("Cambiar imagen") }
            }
        }
        Text("Estados", style = MaterialTheme.typography.labelLarge)
        AvatarStore.states.chunked(2).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { st -> StateCell(a, st, state, c, hooks, format, aiPoses, Modifier.weight(1f)) }
                if (row.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun StateCell(a: Avatar, st: String, state: UiState, c: ArtistaController, hooks: UiHooks, format: ClipFormat, aiPoses: Boolean, modifier: Modifier) {
    val own = a.states[st] != null
    val usedClip = a.clip(st)
    val usesState = AvatarStore.states.firstOrNull { a.states[it] == usedClip && a.states[it] != null }
    Column(modifier.background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(10.dp)).padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            AvatarView(c, a, st, 56.dp, hooks)
            Spacer(Modifier.width(8.dp))
            Column {
                Text(AvatarStore.label[st] ?: st, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium)
                Text(
                    when {
                        own -> "clip propio"
                        usesState != null -> "usa «${AvatarStore.label[usesState]}»"
                        else -> "usa la imagen"
                    },
                    style = MaterialTheme.typography.bodySmall, color = Color.Gray,
                )
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(2.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
            if (st != "connecting") TextButton(onClick = { c.reanimateAvatar(a.id, st, format, aiPoses && st in ArtistaController.AVATAR_POSES) }, enabled = !state.busy) { Text("Rehacer") }
            hooks.pickFile?.let { pick -> TextButton(onClick = { pick(PickKind.CLIP) { p -> c.setAvatarClip(a.id, st, p) } }, enabled = !state.busy) { Text("Cambiar") } }
            if (own) TextButton(onClick = { c.removeAvatarClip(a.id, st) }, enabled = !state.busy) { Text("Quitar") }
        }
    }
}

/** Small live avatar for the top bar. */
@Composable
internal fun HeaderAvatar(state: UiState, c: ArtistaController, hooks: UiHooks, onClick: () -> Unit) {
    val a = state.botAvatar ?: return
    Box(Modifier.padding(end = 8.dp).clip(CircleShape).clickable(onClick = onClick)) {
        AvatarView(c, a, state.avatarState, 40.dp, hooks)
    }
}
