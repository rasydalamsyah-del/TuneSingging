package com.tunesinging.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tunesinging.app.MainViewModel

/** Lyrics card: search (LRCLIB), paste or open .lrc, and the scrolling, highlighted lyrics. */
@Composable
fun LyricsCard(vm: MainViewModel, height: Dp = 260.dp, showTools: Boolean = true) {
    var searchOpen by remember { mutableStateOf(false) }
    var pasteOpen by remember { mutableStateOf(false) }
    val openLrc = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { vm.openLrc(it) } }
    val l = vm.lyrics
    SectionCard(if (l == null) "Lirik" else "Lirik • ${vm.lyricsTitle ?: ""}") {
        if (l == null) {
            Text("Cari lirik lagu supaya bisa dibaca sambil bernyanyi. Baris yang sedang dinyanyikan akan menyala.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            val t = vm.lyricsClockMs + vm.lyricsOffsetMs
            val idx = l.indexAt(t)
            val cue = if (vm.cueEnabled) l.cueAt(t) else null
            val running = vm.recording || vm.musicPlaying || vm.playing
            val state = rememberLazyListState()
            LaunchedEffect(idx) { if (idx >= 0) state.animateScrollToItem((idx - 1).coerceAtLeast(0)) }
            // the count-in floats over the list, so the lyrics never jump
            Box(Modifier.fillMaxWidth()) {
                LazyColumn(state = state, modifier = Modifier.fillMaxWidth().heightIn(max = height)) {
                    itemsIndexed(l.lines) { i, line ->
                        val current = i == idx
                        Text(
                            line.text.ifBlank { "♪" },
                            modifier = Modifier.fillMaxWidth()
                                .clickable(enabled = l.synced && running) { vm.syncLineNow(i) }
                                .padding(vertical = 4.dp),
                            textAlign = TextAlign.Center,
                            fontSize = if (current) 24.sp else 19.sp,
                            lineHeight = if (current) 30.sp else 25.sp,
                            fontWeight = if (current) FontWeight.Bold else FontWeight.Normal,
                            color = when {
                                !l.synced -> MaterialTheme.colorScheme.onSurface
                                current -> MaterialTheme.colorScheme.primary
                                i < idx -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                                else -> MaterialTheme.colorScheme.onSurface
                            }
                        )
                    }
                }
                val beforeStart = idx < 0 && l.synced && l.lines.isNotEmpty() && running && cue == null
                if ((cue != null || beforeStart) && running) {
                    Surface(
                        modifier = Modifier.align(Alignment.TopCenter).padding(top = 4.dp),
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.95f),
                        shadowElevation = 4.dp
                    ) {
                        Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            if (cue != null) {
                                Text("${(cue.msLeft + 999) / 1000}", fontSize = 52.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.tertiary)
                                Text("Siap-siap: ${l.lines[cue.index].text}", textAlign = TextAlign.Center, style = MaterialTheme.typography.titleMedium)
                            } else {
                                val left = (l.lines[0].timeMs - t).coerceAtLeast(0)
                                Text("Lirik mulai dalam ${MainViewModel.formatTime(left + 999)}", style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.secondary)
                            }
                        }
                    }
                }
            }
            if (l.synced) {
                Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    TextButton(onClick = { vm.nudgeLyrics(-500) }) { Text("−0,5") }
                    TextButton(onClick = { vm.nudgeLyrics(-100) }) { Text("−0,1") }
                    TextButton(onClick = { vm.nudgeLyrics(100) }) { Text("+0,1") }
                    TextButton(onClick = { vm.nudgeLyrics(500) }) { Text("+0,5") }
                    if (vm.lyricsOffsetMs != 0L) TextButton(onClick = { vm.resetLyricsOffset() }) { Text("Reset") }
                }
                Text(
                    (if (vm.lyricsOffsetMs == 0L) "Waktu lirik asli. " else "Lirik digeser %+.1f detik (tersimpan untuk lagu ini). ".format(vm.lyricsOffsetMs / 1000f)) +
                        "Tekan + kalau lirik telat, − kalau terlalu cepat. Atau putar musik lalu ketuk baris lirik tepat saat baris itu mulai dinyanyikan.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (showTools) {
                    OutlinedButton(onClick = { vm.syncLineNow(0) }, enabled = running, modifier = Modifier.padding(top = 4.dp)) {
                        Text("Ketuk saat baris pertama mulai")
                    }
                    SwitchRow("Aba-aba 3-2-1 sebelum masuk", vm.cueEnabled, sub = "Hitungan muncul sebelum baris pertama dan setelah jeda musik") { vm.changeCueEnabled(it) }
                    if (vm.cueEnabled) SwitchRow("Bunyi klik aba-aba", vm.cueClickEnabled,
                        sub = "Hanya terdengar lewat earphone, jadi tidak ikut terekam. Tanpa earphone aba-aba tampil di layar saja.") { vm.changeCueClick(it) }
                }
            } else {
                Text("Lirik ini tidak punya tanda waktu, jadi tidak bergulir sendiri.", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (l.source == "LRCLIB") Text("Lirik dari LRCLIB (lrclib.net)", style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (showTools) {
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { searchOpen = true }) { Text("Cari lirik") }
                TextButton(onClick = { pasteOpen = true }) { Text("Tempel") }
                TextButton(onClick = { openLrc.launch(arrayOf("*/*")) }) { Text("Buka .lrc") }
                if (l != null) TextButton(onClick = { vm.clearLyrics() }) { Text("Hapus") }
            }
        }
    }
    if (searchOpen) LyricsSearchDialog(vm) { searchOpen = false }
    if (pasteOpen) PasteLyricsDialog({ vm.pasteLyrics(it); pasteOpen = false }) { pasteOpen = false }
}

@Composable
private fun LyricsSearchDialog(vm: MainViewModel, onClose: () -> Unit) {
    val guess = remember { vm.guessLyricsQuery() }
    var title by remember { mutableStateOf(guess.first) }
    var artist by remember { mutableStateOf(guess.second) }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Cari lirik") },
        text = {
            Column {
                OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text("Judul lagu") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(6.dp))
                OutlinedTextField(value = artist, onValueChange = { artist = it }, label = { Text("Penyanyi") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(8.dp))
                if (vm.lyricsSearching) Row { CircularProgressIndicator(Modifier.height(24.dp).width(24.dp)); Spacer(Modifier.width(8.dp)); Text("Mencari…") }
                vm.lyricsSearchError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                if (vm.lyricsHits.isNotEmpty()) {
                    Text("Pilih salah satu:", style = MaterialTheme.typography.labelLarge)
                    LazyColumn(Modifier.heightIn(max = 260.dp)) {
                        itemsIndexed(vm.lyricsHits.take(15)) { _, h ->
                            Column(Modifier.fillMaxWidth().clickable { vm.pickLyrics(h); onClose() }.padding(vertical = 8.dp)) {
                                Text(h.track, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                                Text("${h.artist} • ${MainViewModel.formatTime(h.durationSec * 1000L)} • ${if (h.hasSynced) "bergulir" else "teks saja"}",
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            HorizontalDivider()
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { vm.searchLyrics(title, artist) }, enabled = !vm.lyricsSearching) { Text("Cari") } },
        dismissButton = { TextButton(onClick = onClose) { Text("Tutup") } }
    )
}

@Composable
private fun PasteLyricsDialog(onDone: (String) -> Unit, onClose: () -> Unit) {
    var text by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Tempel lirik") },
        text = {
            Column {
                Text("Tempel lirik biasa, atau format LRC seperti [00:12.30] baris lirik supaya bisa bergulir.", style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(6.dp))
                OutlinedTextField(value = text, onValueChange = { text = it }, modifier = Modifier.fillMaxWidth().heightIn(min = 160.dp, max = 320.dp))
            }
        },
        confirmButton = { TextButton(onClick = { onDone(text) }, enabled = text.isNotBlank()) { Text("Pasang") } },
        dismissButton = { TextButton(onClick = onClose) { Text("Batal") } }
    )
}
