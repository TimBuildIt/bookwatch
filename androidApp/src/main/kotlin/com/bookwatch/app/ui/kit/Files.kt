package com.bookwatch.app.ui.kit

import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.bookwatch.app.Reader
import com.bookwatch.shared.schema.Attachment
import com.bookwatch.shared.schema.Tables
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Asks for pictures or files: [camera] takes one, [pick] chooses any number. */
class FilePicker(val camera: () -> Unit, val pick: () -> Unit)

@Composable
fun rememberFilePicker(onFiles: (List<Uri>) -> Unit): FilePicker {
    val core = LocalCore.current
    var shot by rememberSaveable { mutableStateOf<String?>(null) }
    val take = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok -> if (ok) shot?.let { onFiles(listOf(Uri.parse(it))) } }
    val choose = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { if (it.isNotEmpty()) onFiles(it) }
    return FilePicker(
        camera = {
            val uri = core.reader.share("photo-${System.currentTimeMillis()}.jpg", ByteArray(0)); shot = uri.toString()
            runCatching { take.launch(uri) }.onFailure { core.say("There is no camera app on this phone.") }
        },
        pick = { choose.launch(arrayOf("image/*", "application/pdf", "video/*")) },
    )
}

/** A small picture of a file; null while it loads or when it isn't a picture. */
@Composable
fun rememberPicture(a: Attachment, side: Int): Bitmap? {
    val core = LocalCore.current
    return produceState<Bitmap?>(null, a.id) {
        value = withContext(Dispatchers.IO) {
            val bytes = core.sync.open(a.companyId, a.id) ?: return@withContext null
            runCatching { if (a.mime == "application/pdf") core.reader.pages(bytes, 1, side).firstOrNull() else if (a.mime.startsWith("image/")) Reader.decode(bytes, side) else null }.getOrNull()
        }
    }.value
}

@Composable
fun FilesSection(table: String, id: String, company: String, project: String? = null, edit: Boolean = true) {
    val core = LocalCore.current; val nav = LocalNav.current
    val files by load("attachment", key = id) { it.store.list(Tables.attachment, "owner_id = ?", listOf(id)) }
    val picker = rememberFilePicker { uris -> core.act { uris.forEach { core.reader.attach(core.reader.load(it), company, table, id, project) } } }
    Section("Pictures and files") {
        Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
            files.orEmpty().forEach { a -> Thumb(a) { nav.open { Viewer(a, edit) } } }
        }
        if (edit) Row(Modifier.padding(top = 8.dp), Arrangement.spacedBy(8.dp)) { BigButton("Take a picture", onClick = picker.camera); BigButton("Add files", onClick = picker.pick) }
        else if (files?.isEmpty() == true) Note("None.")
    }
}

@Composable
fun Thumb(a: Attachment, onClick: () -> Unit) {
    val b = rememberPicture(a, 400)
    Box(Modifier.size(110.dp).border(1.dp, MaterialTheme.colorScheme.outlineVariant).clickable(onClick = onClick), Alignment.Center) {
        if (b != null) Image(b.asImageBitmap(), a.name, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) else Note(a.name, Modifier.padding(6.dp))
    }
}

/** One file, as large as the screen; two fingers zoom. */
@Composable
fun Viewer(a: Attachment, edit: Boolean) {
    val core = LocalCore.current; val nav = LocalNav.current; val context = LocalContext.current
    var deleting by remember { mutableStateOf(false) }
    PlainPage(a.name, actions = {
        IconButton({ core.act({ bytes: ByteArray -> context.startActivity(core.reader.openWith(a.name, a.mime, bytes, a.mime.startsWith("image/"))) }) { core.sync.open(a.companyId, a.id) ?: error("This file isn't on the phone and the server can't be reached.") } }) { Icon(Icons.Filled.Share, "Open or share") }
        if (edit) IconButton({ deleting = true }) { Icon(Icons.Filled.Delete, "Delete") }
    }) { pad ->
        val b = rememberPicture(a, 2400)
        var scale by remember { mutableFloatStateOf(1f) }
        var shift by remember { mutableStateOf(Offset.Zero) }
        Box(Modifier.padding(pad).fillMaxSize().clipToBounds().pointerInput(Unit) { detectTransformGestures { _, pan, zoom, _ -> scale = (scale * zoom).coerceIn(1f, 8f); shift = if (scale == 1f) Offset.Zero else shift + pan } }, Alignment.Center) {
            if (b != null) Image(b.asImageBitmap(), a.name, Modifier.fillMaxSize().graphicsLayer { scaleX = scale; scaleY = scale; translationX = shift.x; translationY = shift.y }, contentScale = ContentScale.Fit)
            else Text(if (a.mime.startsWith("video/")) "Tap the share button to play it." else "Loading…")
        }
    }
    if (deleting) ConfirmDeleteDialog("Delete ${a.name}?", "It's removed on every device.", { deleting = false; core.act({ nav.back() }) { core.store.delete(a) } }, { deleting = false })
}
