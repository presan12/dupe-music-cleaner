package com.example.dupemusic

import android.content.Intent
import android.media.MediaPlayer
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

class MainActivity : ComponentActivity() {

    private var hasAccess by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            App(hasAccess) { openAccessSettings() }
        }
    }

    override fun onResume() {
        super.onResume()
        hasAccess = Environment.isExternalStorageManager()
    }

    private fun openAccessSettings() {
        val intent = Intent(
            Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
            Uri.parse("package:$packageName")
        )
        startActivity(intent)
    }
}

fun formatSize(bytes: Long): String =
    String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))

fun formatDuration(ms: Long): String {
    val s = ms / 1000
    return String.format(Locale.US, "%d:%02d", s / 60, s % 60)
}

@Composable
fun App(hasAccess: Boolean, onGrantAccess: () -> Unit) {
    val systemDark = isSystemInDarkTheme()
    var dark by remember { mutableStateOf(systemDark) }

    MaterialTheme(colorScheme = if (dark) darkColorScheme() else lightColorScheme()) {
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = MaterialTheme.colorScheme.background
        ) { inner ->
            Column(
                Modifier
                    .padding(inner)
                    .padding(16.dp)
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Dupe Music Cleaner",
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.weight(1f)
                    )
                    Text("Dark")
                    Spacer(Modifier.width(8.dp))
                    Switch(checked = dark, onCheckedChange = { dark = it })
                }
                Spacer(Modifier.height(12.dp))
                if (!hasAccess) AccessScreen(onGrantAccess) else CleanerScreen()
            }
        }
    }
}

@Composable
fun AccessScreen(onGrant: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            "To find and delete duplicate songs on your phone and SD card, " +
                "this app needs the \"All files access\" permission. " +
                "Tap the button, turn the switch on, then come back."
        )
        Button(onClick = onGrant) { Text("Grant file access") }
    }
}

@Composable
fun CleanerScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var scanning by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("Tap Scan to look for duplicate songs.") }
    var groups by remember { mutableStateOf<List<DupGroup>>(emptyList()) }
    val selected = remember { mutableStateMapOf<String, Boolean>() }
    var showConfirm by remember { mutableStateOf(false) }
    var playingPath by remember { mutableStateOf<String?>(null) }
    var player by remember { mutableStateOf<MediaPlayer?>(null) }

    fun stopPlayer() {
        player?.release()
        player = null
        playingPath = null
    }

    DisposableEffect(Unit) {
        onDispose { player?.release() }
    }

    fun togglePlay(path: String) {
        if (playingPath == path) {
            stopPlayer()
            return
        }
        stopPlayer()
        val mp = MediaPlayer()
        try {
            mp.setDataSource(path)
            mp.prepare()
            mp.setOnCompletionListener { stopPlayer() }
            mp.start()
            player = mp
            playingPath = path
        } catch (e: Exception) {
            mp.release()
            Toast.makeText(context, "Cannot play this file", Toast.LENGTH_SHORT).show()
        }
    }

    fun startScan() {
        stopPlayer()
        scanning = true
        groups = emptyList()
        selected.clear()
        status = "Starting scan..."
        scope.launch {
            val found = withContext(Dispatchers.IO) {
                Scanner.scan(context) { msg -> status = msg }
            }
            groups = found
            for (g in found) {
                val keeper = Scanner.best(g.songs)
                for (s in g.songs) selected[s.path] = s.path != keeper.path
            }
            scanning = false
            status = if (found.isEmpty()) "No duplicates found." else "Scan finished."
        }
    }

    val selectedSongs = groups.flatMap { it.songs }.filter { selected[it.path] == true }
    val savedBytes = selectedSongs.sumOf { it.size }

    Column(Modifier.fillMaxSize()) {
        Button(onClick = { startScan() }, enabled = !scanning) {
            Text(if (scanning) "Scanning..." else "Scan for duplicates")
        }
        Spacer(Modifier.height(8.dp))
        Text(status, style = MaterialTheme.typography.bodySmall)

        if (groups.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Text(
                "${groups.size} groups found. Ticked songs will be deleted " +
                    "(best quality copy is unticked by default).",
                style = MaterialTheme.typography.bodyMedium
            )
            Text(
                "${selectedSongs.size} songs selected, ${formatSize(savedBytes)} will be freed",
                style = MaterialTheme.typography.titleSmall
            )
            Spacer(Modifier.height(8.dp))
            Button(
                onClick = { showConfirm = true },
                enabled = selectedSongs.isNotEmpty()
            ) { Text("Delete selected") }
            Spacer(Modifier.height(8.dp))

            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                itemsIndexed(groups) { index, g ->
                    val keeper = Scanner.best(g.songs)
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(12.dp)) {
                            Text("Group ${index + 1}", style = MaterialTheme.typography.titleSmall)
                            g.songs.forEach { s ->
                                Row(
                                    Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Checkbox(
                                        checked = selected[s.path] == true,
                                        onCheckedChange = { wantDelete ->
                                            if (wantDelete) {
                                                val othersKept = g.songs.count {
                                                    it.path != s.path && selected[it.path] != true
                                                }
                                                if (othersKept == 0) {
                                                    Toast.makeText(
                                                        context,
                                                        "Keep at least one copy",
                                                        Toast.LENGTH_SHORT
                                                    ).show()
                                                } else {
                                                    selected[s.path] = true
                                                }
                                            } else {
                                                selected[s.path] = false
                                            }
                                        }
                                    )
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            s.name + if (s.path == keeper.path) "  (best quality)" else "",
                                            style = MaterialTheme.typography.bodyMedium
                                        )
                                        Text(
                                            "${s.bitrateKbps} kbps  |  ${formatDuration(s.durationMs)}  |  ${formatSize(s.size)}",
                                            style = MaterialTheme.typography.bodySmall
                                        )
                                        Text(
                                            File(s.path).parent ?: "",
                                            style = MaterialTheme.typography.bodySmall
                                        )
                                    }
                                    TextButton(onClick = { togglePlay(s.path) }) {
                                        Text(if (playingPath == s.path) "Stop" else "Play")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showConfirm) {
        AlertDialog(
            onDismissRequest = { showConfirm = false },
            title = { Text("Delete ${selectedSongs.size} songs?") },
            text = {
                Text(
                    "This permanently deletes the ticked files and frees " +
                        "${formatSize(savedBytes)}. It cannot be undone."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showConfirm = false
                    stopPlayer()
                    val toDelete = selectedSongs.map { it.path }
                    scope.launch {
                        val deleted = withContext(Dispatchers.IO) {
                            toDelete.filter { File(it).delete() }
                        }
                        if (deleted.isNotEmpty()) {
                            MediaScannerConnection.scanFile(
                                context, deleted.toTypedArray(), null, null
                            )
                        }
                        val gone = deleted.toSet()
                        groups = groups
                            .map { g -> DupGroup(g.songs.filter { it.path !in gone }) }
                            .filter { it.songs.size > 1 }
                        gone.forEach { selected.remove(it) }
                        Toast.makeText(
                            context,
                            "Deleted ${deleted.size} of ${toDelete.size} files",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }) { Text("Delete") }
            },
            dismissButton = {
                TextButton(onClick = { showConfirm = false }) { Text("Cancel") }
            }
        )
    }
}
