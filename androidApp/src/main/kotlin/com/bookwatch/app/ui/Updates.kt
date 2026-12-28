package com.bookwatch.app.ui

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.bookwatch.app.BuildConfig
import com.bookwatch.app.Core
import com.bookwatch.app.ui.kit.*
import com.bookwatch.shared.domain.todayIso
import com.bookwatch.shared.store.connections
import com.bookwatch.shared.sync.Release
import com.bookwatch.shared.sync.Updates
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/** What this phone remembers about versions: the last one whose news was shown, and the day GitHub was last asked. */
private class Seen(private val context: Context) {
    private val prefs = context.getSharedPreferences("updates", Context.MODE_PRIVATE)
    var checkedOn: String? get() = prefs.getString("checkedOn", null); set(v) = prefs.edit().putString("checkedOn", v).apply()
    fun remember() = prefs.edit().putString("version", BuildConfig.VERSION_NAME).apply()

    /** What is new since the version used before. Nothing after a fresh install. */
    fun news(): List<Release> {
        val before = prefs.getString("version", null)
        if (before == BuildConfig.VERSION_NAME) return emptyList()
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        val all = allVersions().filter { !Updates.isNewer(it.version, BuildConfig.VERSION_NAME) }
        return if (before != null) Updates.newer(all, before) else if (info.lastUpdateTime > info.firstInstallTime) all.take(1) else emptyList()
    }
}

private fun allVersions() = Updates.changelog(Updates::class.java.getResource(Updates.CHANGELOG)?.readText().orEmpty())

private suspend fun look(core: Core, seen: Seen): List<Release> = withContext(Dispatchers.IO) { withTimeout(15_000) { Updates.newer(Updates.published(core.http), BuildConfig.VERSION_NAME) } }.also { seen.checkedOn = todayIso() }

/** When the app opens: what's new, once after an update; otherwise, once a day, whether a newer version is out. */
@Composable
fun VersionNews() {
    val core = LocalCore.current; val context = LocalContext.current; val owner = LocalLifecycleOwner.current
    val seen = remember { Seen(context) }
    var news by remember { mutableStateOf(seen.news().also { if (it.isEmpty()) seen.remember() }) }
    var found by remember { mutableStateOf(emptyList<Release>()) }
    LaunchedEffect(owner) {
        owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            if (!core.settings.now.checkUpdates || seen.checkedOn == todayIso()) return@repeatOnLifecycle
            try { found = look(core, seen) } catch (e: Exception) {
                // Offline: the next time the app opens is early enough.
                if (e is CancellationException && e !is kotlinx.coroutines.TimeoutCancellationException) throw e
                android.util.Log.i("BookWatch", "No answer about new versions: $e")
            }
        }
    }
    if (news.isNotEmpty()) AlertDialog(
        onDismissRequest = { seen.remember(); news = emptyList() }, title = { Text("What's new in ${news.first().version}") }, text = { Notes(news) },
        confirmButton = { Button({ seen.remember(); news = emptyList() }, shape = MaterialTheme.shapes.small) { Text("Got it") } },
    ) else if (found.isNotEmpty()) UpdateDialog(found) { found = emptyList() }
}

@Composable
private fun UpdateDialog(newer: List<Release>, onClose: () -> Unit) {
    val uri = LocalUriHandler.current; val core = LocalCore.current; val latest = newer.first()
    val server = once("server") { it.store.connections().isNotEmpty() } == true
    AlertDialog(
        onDismissRequest = onClose, title = { Text("BookWatch ${latest.version} is available") },
        text = { Column { if (server) Note("Update your server first, then the app.", Modifier.padding(bottom = 6.dp)); Notes(newer) } },
        confirmButton = { Button({ onClose(); runCatching { uri.openUri(latest.apk ?: latest.page!!) }.onFailure { core.say("There is no app to open the download with.") } }, shape = MaterialTheme.shapes.small) { Text("Download") } },
        dismissButton = { TextButton(onClose) { Text("Later") } },
    )
}

/** The notes of several versions below each other; a single one needs no heading. */
@Composable
private fun Notes(list: List<Release>) = Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
    list.forEach { r -> if (list.size > 1) Text("Version ${r.version}", fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 8.dp)); Bullets(r) }
}

@Composable
private fun Bullets(r: Release) = r.notes.forEach { n ->
    Row(Modifier.padding(vertical = 3.dp)) { Text("•", Modifier.width(16.dp), fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary); Text(n, style = MaterialTheme.typography.bodyMedium) }
}

/** Version, updates, and what changed in every version so far. */
@Composable
fun AboutPage() = PlainPage("About BookWatch") { pad ->
    val core = LocalCore.current; val context = LocalContext.current; val uri = LocalUriHandler.current; val scope = rememberCoroutineScope(); val s by core.settings.settings.collectAsState()
    var busy by remember { mutableStateOf(false) }; var said by remember { mutableStateOf("") }; var found by remember { mutableStateOf(emptyList<Release>()) }
    val versions = remember { allVersions() }; var open by rememberSaveable { mutableStateOf(versions.firstOrNull()?.version.orEmpty()) }
    Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 6.dp)) {
        Section("BookWatch ${BuildConfig.VERSION_NAME}") {
            Note("Free software under the MIT license.")
            Row(Modifier.fillMaxWidth().clickable { core.settings.update { it.copy(checkUpdates = !it.checkUpdates) } }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) { Text("Tell me about new versions"); Note("Asks GitHub when the app opens, at most once a day. Nothing about you or your books is sent.") }
                Switch(s.checkUpdates, { v -> core.settings.update { it.copy(checkUpdates = v) } })
            }
            BigButton(if (busy) "Checking…" else "Check now", MaterialTheme.colorScheme.primary) {
                if (!busy) { busy = true; said = ""; scope.launch {
                    said = try { found = look(core, Seen(context)); if (found.isEmpty()) "You have the newest version." else "Version ${found.first().version} is available." } catch (e: Exception) {
                        if (e is CancellationException && e !is kotlinx.coroutines.TimeoutCancellationException) throw e
                        "GitHub can't be reached. Check that the phone is online and BookWatch may use the network."
                    }
                    busy = false
                } }
            }
            if (said.isNotEmpty()) Note(said, Modifier.padding(top = 6.dp))
            TextButton({ runCatching { uri.openUri("https://github.com/TimBuildIt/bookwatch") } }) { Text("Source code and problem reports") }
        }
        Section("What changed") {
            versions.forEachIndexed { i, r ->
                if (i > 0) HorizontalDivider()
                Row(Modifier.fillMaxWidth().clickable { open = if (open == r.version) "" else r.version }.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Version ${r.version}" + if (r.version == BuildConfig.VERSION_NAME) " (this one)" else "", Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                    Icon(if (open == r.version) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown, if (open == r.version) "Hide" else "Show")
                }
                if (open == r.version) Column(Modifier.padding(bottom = 8.dp)) { Bullets(r) }
            }
        }
    }
    if (found.isNotEmpty()) UpdateDialog(found) { found = emptyList() }
}
