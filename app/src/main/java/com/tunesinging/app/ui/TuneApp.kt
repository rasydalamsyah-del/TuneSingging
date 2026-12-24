@file:OptIn(ExperimentalMaterial3Api::class)

package com.tunesinging.app.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaPlayer
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.tunesinging.app.MainViewModel
import com.tunesinging.app.MainViewModel.Companion.formatTime
import com.tunesinging.app.audio.ExportFormat
import com.tunesinging.app.audio.SAMPLE_RATE
import com.tunesinging.app.dsp.MusicScale
import com.tunesinging.app.dsp.PitchAnalyzer
import com.tunesinging.app.dsp.Presets
import com.tunesinging.app.dsp.ScaleType
import java.io.File

@Composable
fun TuneApp(vm: MainViewModel) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val snack = remember { SnackbarHostState() }
    LaunchedEffect(vm.message) {
        vm.message?.let { snack.showSnackbar(it); vm.message = null }
    }
    val view = LocalView.current
    DisposableEffect(vm.recording) {
        view.keepScreenOn = vm.recording
        onDispose { view.keepScreenOn = false }
    }
    Scaffold(
        topBar = { TopAppBar(title = { Text("TuneSinging", fontWeight = FontWeight.Bold) }) },
        snackbarHost = { SnackbarHost(snack) },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(selected = tab == 0, onClick = { tab = 0 }, icon = { Icon(Icons.Filled.Mic, null) }, label = { Text("Rekam") })
                NavigationBarItem(selected = tab == 1, onClick = { if (!vm.recording) tab = 1 }, icon = { Icon(Icons.Filled.GraphicEq, null) }, label = { Text("Studio") })
                NavigationBarItem(selected = tab == 2, onClick = { if (!vm.recording) { tab = 2; vm.refreshExports() } }, icon = { Icon(Icons.AutoMirrored.Filled.QueueMusic, null) }, label = { Text("Hasil") })
            }
        }
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            vm.busyText?.let { t ->
                Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.primaryContainer).padding(12.dp)) {
                    Text("$t ${(vm.busyProgress * 100).toInt()}%", color = MaterialTheme.colorScheme.onPrimaryContainer)
                    Spacer(Modifier.height(6.dp))
                    LinearProgressIndicator(progress = { vm.busyProgress }, modifier = Modifier.fillMaxWidth())
                }
            }
            when (tab) {
                0 -> RecordScreen(vm) { tab = 1 }
                1 -> StudioScreen(vm)
                else -> ResultsScreen(vm)
            }
        }
    }
}

@Composable
private fun RecordScreen(vm: MainViewModel, goStudio: () -> Unit) {
    val ctx = LocalContext.current
    val pickMusic = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { vm.importMusic(it) } }
    val pickVocal = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { vm.importVocal(it) } }
    val micPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) vm.startRecording() else vm.message = "Izin mikrofon diperlukan untuk merekam"
    }
    val busy = vm.busyText != null
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp)) {
        if (!vm.recording) SectionCard("Musik pengiring") {
            Text(vm.musicName?.let { "$it • ${formatTime(vm.musicFrames * 1000 / SAMPLE_RATE)}" } ?: "Belum ada musik. Pilih lagu instrumental/karaoke (MP3, M4A, WAV, OGG, FLAC).",
                style = MaterialTheme.typography.bodyMedium)
            if (vm.musicName != null) {
                val k = vm.songKey
                Text(
                    when {
                        vm.analyzingKey -> "Mendeteksi kunci lagu…"
                        k != null -> "Kunci lagu: ${k.name}${MainViewModel.tuningText(k)}"
                        else -> "Kunci lagu belum terdeteksi"
                    },
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary
                )
            }
            if (vm.musicPeaks.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                val mt = vm.musicTotalFrames.coerceAtLeast(1)
                val mf = (vm.musicPos.toFloat() / mt).coerceIn(0f, 1f)
                Waveform(vm.musicPeaks, color = MaterialTheme.colorScheme.secondary, progress = mf)
                Slider(value = mf, onValueChange = { vm.seekMusic(it) }, enabled = !busy)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    FilledIconButton(onClick = { vm.toggleMusic() }, enabled = !busy) {
                        Icon(if (vm.musicPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow, if (vm.musicPlaying) "Jeda musik" else "Putar musik")
                    }
                    IconButton(onClick = { vm.stopMusic() }, enabled = !busy) { Icon(Icons.Filled.Stop, "Stop musik") }
                    IconButton(onClick = { vm.restartMusic() }, enabled = !busy) { Icon(Icons.Filled.Replay, "Ulang dari awal") }
                    Spacer(Modifier.width(8.dp))
                    Text("${formatTime(vm.musicPos * 1000 / SAMPLE_RATE)} / ${formatTime(mt * 1000 / SAMPLE_RATE)}", style = MaterialTheme.typography.bodyMedium)
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { pickMusic.launch(arrayOf("audio/*")) }, enabled = !busy && !vm.recording) {
                    Icon(Icons.Filled.LibraryMusic, null); Spacer(Modifier.width(6.dp)); Text(if (vm.musicName == null) "Pilih musik" else "Ganti")
                }
                if (vm.musicName != null) OutlinedButton(onClick = { vm.removeMusic() }, enabled = !busy && !vm.recording) { Text("Hapus") }
            }
            if (vm.musicName != null) {
                LabeledSlider("Volume musik", vm.mix.musicDb, -30f..6f, dbText(vm.mix.musicDb)) { v -> vm.updateMix { it.copy(musicDb = v) } }
                SwitchRow("Musik ini sudah karaoke", vm.musicInstrumental, enabled = !vm.recording && !busy,
                    sub = "Untuk file karaoke/instrumental yang sudah tanpa vokal. Musik dipakai apa adanya.") { vm.changeInstrumental(it) }
                if (!vm.musicInstrumental) {
                    Spacer(Modifier.height(4.dp))
                    Text("Karaoke AI", style = MaterialTheme.typography.labelLarge)
                    Text(
                        if (vm.aiKaraokeReady) "Vokal sudah dipisahkan dari lagu ini dengan AI (Spleeter)."
                        else "AI memisahkan suara penyanyi dari lagu, jauh lebih bersih dari trik biasa. Diproses di HP, butuh sekitar 1 menit." +
                            if (!vm.aiModelDownloaded) " Model ${com.tunesinging.app.audio.AiKaraoke.DOWNLOAD_MB} MB diunduh sekali dari GitHub." else "",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (vm.aiKaraokeReady) {
                        SwitchRow("Pakai karaoke AI", vm.useAiKaraoke, enabled = !vm.recording && !busy) { vm.changeUseAi(it) }
                    } else {
                        Button(onClick = { vm.makeAiKaraoke() }, enabled = !busy && !vm.recording) { Text("Buat karaoke AI") }
                    }
                    if (!vm.useAiKaraoke) {
                        SwitchRow("Kurangi vokal asli (cepat)", vm.mix.vocalRemoval > 0f, sub = "Trik karaoke biasa: suara di tengah dikurangi, bass dan cymbal tetap") { on ->
                            vm.updateMix { it.copy(vocalRemoval = if (on) 1f else 0f) }
                        }
                    }
                }
            }
        }

        LyricsCard(vm, height = if (vm.recording) 340.dp else 220.dp, showTools = !vm.recording)

        SectionCard("Rekam suara") {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(formatTime(vm.recElapsedMs), fontSize = 40.sp, fontWeight = FontWeight.Light)
                Spacer(Modifier.height(8.dp))
                val lvl = vm.recLevel
                LinearProgressIndicator(
                    progress = { lvl.coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth().height(8.dp),
                    color = if (lvl > 0.95f) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.secondary
                )
                if (lvl > 0.95f) Text("Terlalu keras, jauhkan mic sedikit", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(16.dp))
                FilledIconButton(
                    onClick = {
                        if (vm.recording) vm.stopRecording()
                        else if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) vm.startRecording()
                        else micPerm.launch(Manifest.permission.RECORD_AUDIO)
                    },
                    enabled = !busy,
                    modifier = Modifier.size(88.dp),
                    shape = CircleShape,
                    colors = IconButtonDefaults.filledIconButtonColors(containerColor = if (vm.recording) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
                ) {
                    Icon(if (vm.recording) Icons.Filled.Stop else Icons.Filled.Mic, contentDescription = if (vm.recording) "Berhenti" else "Rekam", modifier = Modifier.size(44.dp))
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    if (vm.recording) "Sedang merekam… tekan untuk berhenti" else if (vm.musicName != null) "Pakai earphone supaya musik tidak ikut terekam" else "Tekan untuk mulai merekam",
                    style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(Modifier.height(8.dp))
            SwitchRow("Dengar suara sendiri", vm.monitorEnabled, enabled = !vm.recording, sub = "Suara kamu (dengan reverb) ikut terdengar di earphone. Hanya pakai earphone kabel, jeda bluetooth terlalu besar.") { vm.monitorEnabled = it }
            if (vm.monitorEnabled) LabeledSlider("Volume suara sendiri", vm.monitorLevel, 0f..1.5f, pctText(vm.monitorLevel)) { vm.monitorLevel = it }
            SwitchRow("Mic mentah", vm.rawMic, enabled = !vm.recording, sub = "Matikan olahan bawaan HP (AGC/peredam). Hasil lebih natural, dibersihkan di Studio.") { vm.rawMic = it }
        }

        if (vm.take != null && !vm.recording) {
            SectionCard("Rekaman terakhir") {
                Text("Durasi ${formatTime(vm.take!!.size * 1000L / SAMPLE_RATE)}" +
                    if (vm.musicName != null) " • jeda terukur ${vm.latencyFrames * 1000 / SAMPLE_RATE} ms" + (if (vm.latencyMeasured) "" else " (perkiraan)") else "",
                    style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(8.dp))
                Waveform(vm.takePeaks)
                Spacer(Modifier.height(8.dp))
                Button(onClick = goStudio, modifier = Modifier.fillMaxWidth()) { Text("Lanjut ke Studio") }
            }
        }

        SectionCard("Sudah punya rekaman vokal?") {
            Text("Impor file suara dari HP lalu haluskan di Studio.", style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.height(8.dp))
            OutlinedButton(onClick = { pickVocal.launch(arrayOf("audio/*")) }, enabled = !busy && !vm.recording) { Text("Impor vokal") }
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun StudioScreen(vm: MainViewModel) {
    val ctx = LocalContext.current
    val busy = vm.busyText != null
    var pendingFormat by remember { mutableStateOf<ExportFormat?>(null) }
    val storagePerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        pendingFormat?.let { vm.export(it, publish = ok) }
        pendingFormat = null
    }
    fun doExport(f: ExportFormat) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
        ) { pendingFormat = f; storagePerm.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE) }
        else vm.export(f, publish = true)
    }

    if (vm.take == null) {
        Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
            Text("Rekam atau impor suara dulu di tab Rekam.", textAlign = TextAlign.Center)
        }
        return
    }
    val v = vm.vocal
    val m = vm.mix
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp)) {
        // ---- Player
        SectionCard("Dengarkan") {
            val total = vm.totalFrames.coerceAtLeast(1)
            val frac = (vm.playPos.toFloat() / total).coerceIn(0f, 1f)
            Waveform(vm.takePeaks)
            Slider(value = frac, onValueChange = { vm.seek(it) })
            Row(verticalAlignment = Alignment.CenterVertically) {
                FilledIconButton(onClick = { vm.togglePlay() }, enabled = !busy) {
                    Icon(if (vm.playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, if (vm.playing) "Jeda" else "Putar")
                }
                Spacer(Modifier.width(12.dp))
                Text("${formatTime(vm.playPos * 1000 / SAMPLE_RATE)} / ${formatTime(total * 1000 / SAMPLE_RATE)}")
                Spacer(Modifier.weight(1f))
                Text(if (vm.processedStale) "Suara asli" else "Sudah dihaluskan", style = MaterialTheme.typography.labelMedium,
                    color = if (vm.processedStale) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.secondary)
            }
        }

        if (vm.lyrics != null) LyricsCard(vm, height = 150.dp, showTools = false)

        // ---- Presets
        Text("Preset", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp))
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(vertical = 6.dp)) {
            items(Presets.all) { p ->
                FilterChip(selected = vm.presetName == p.name, onClick = { vm.applyPreset(p) }, label = { Text(p.name) }, enabled = !busy)
            }
        }

        Button(
            onClick = { vm.process() }, enabled = !busy, modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
            colors = if (vm.processedStale) ButtonDefaults.buttonColors() else ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
        ) { Text(if (vm.processedStale) "Terapkan efek suara" else "Efek sudah diterapkan") }

        SectionCard("Pembersih suara") {
            LabeledSlider("Potong dengung bawah", v.lowCutHz, 40f..300f, "${v.lowCutHz.toInt()} Hz") { x -> vm.updateVocal { it.copy(lowCutHz = x) } }
            LabeledSlider("Peredam bising", v.noiseReduction, 0f..1f, pctText(v.noiseReduction)) { x -> vm.updateVocal { it.copy(noiseReduction = x) } }
            SwitchRow("Noise gate", v.gateEnabled, sub = "Membisukan jeda di antara kalimat") { x -> vm.updateVocal { it.copy(gateEnabled = x) } }
            if (v.gateEnabled) LabeledSlider("Ambang gate", v.gateThresholdDb, -70f..-20f, "${v.gateThresholdDb.toInt()} dB") { x -> vm.updateVocal { it.copy(gateThresholdDb = x) } }
            LabeledSlider("Potong desis atas", v.highCutHz, 3000f..20000f, if (v.highCutHz >= 18000f) "mati" else "${(v.highCutHz / 1000).toInt()} kHz") { x -> vm.updateVocal { it.copy(highCutHz = x) } }
        }

        SectionCard("Nada (Auto-Tune)") {
            SwitchRow("Koreksi nada", v.tuneEnabled, sub = "Menarik suara yang fals ke nada terdekat di kunci lagu") { x -> vm.updateVocal { it.copy(tuneEnabled = x) } }
            val sk = vm.songKey
            if (vm.musicName != null) {
                SwitchRow(
                    "Ikuti kunci lagu asli", vm.followSongKey,
                    sub = when {
                        vm.analyzingKey -> "Mendeteksi kunci lagu…"
                        sk != null -> "Terdeteksi ${sk.name}${MainViewModel.tuningText(sk)}, keyakinan ${(sk.confidence * 100).toInt()}%"
                        else -> "Kunci lagu belum terdeteksi"
                    }
                ) { vm.changeFollowSongKey(it) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Dropdown("Kunci: ${MusicScale.NOTE_NAMES[v.tuneKey]}", MusicScale.NOTE_NAMES.toList()) { i -> vm.updateVocal { it.copy(tuneKey = i) } }
                Dropdown("Tangga: ${v.tuneScale.label}", ScaleType.entries.map { it.label }) { i -> vm.updateVocal { it.copy(tuneScale = ScaleType.entries[i]) } }
            }
            LabeledSlider("Kekuatan", v.tuneStrength, 0f..1f, pctText(v.tuneStrength), enabled = v.tuneEnabled) { x -> vm.updateVocal { it.copy(tuneStrength = x) } }
            LabeledSlider("Kecepatan", v.tuneSpeedMs, 0f..200f, if (v.tuneSpeedMs < 5f) "robotik" else "${v.tuneSpeedMs.toInt()} ms", enabled = v.tuneEnabled) { x -> vm.updateVocal { it.copy(tuneSpeedMs = x) } }
            LabeledSlider("Geser nada", v.transpose, -12f..12f, "%+d semitone".format(v.transpose.toInt())) { x -> vm.updateVocal { it.copy(transpose = Math.round(x).toFloat()) } }
            Spacer(Modifier.height(4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { vm.analyzePitch() }, enabled = !busy) { Text("Cek nada saya") }
                if (vm.aiKaraokeReady) OutlinedButton(onClick = { vm.compareWithSinger() }, enabled = !busy) { Text("Bandingkan penyanyi asli") }
            }
            vm.melodyReport?.let { r ->
                Spacer(Modifier.height(8.dp))
                Text("Dibanding penyanyi asli (oktaf diabaikan)", style = MaterialTheme.typography.labelLarge)
                Text("${r.withinHalfSemitonePct.toInt()}% nada sama (selisih ≤ 50 sen) dari ${r.notes.count { it.cents != null }} nada yang kamu nyanyikan", style = MaterialTheme.typography.bodySmall)
                val miss = r.misses()
                if (miss.isEmpty()) Text("Tidak ada nada yang meleset jauh.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary)
                else miss.forEach { d ->
                    val c = d.cents!!.toInt()
                    Text("${formatTime((d.timeSec * 1000).toLong())}: penyanyi ${PitchAnalyzer.noteName(d.refMidi)}, kamu ${if (c > 0) "terlalu tinggi" else "terlalu rendah"} ${kotlin.math.abs(c)} sen",
                        style = MaterialTheme.typography.bodySmall)
                }
            }
            vm.pitchReport?.let { r ->
                Spacer(Modifier.height(8.dp))
                Text("Hasil cek nada (rekaman asli, kunci ${MusicScale.NOTE_NAMES[v.tuneKey]} ${v.tuneScale.label})", style = MaterialTheme.typography.labelLarge)
                Text("Wilayah nada ${PitchAnalyzer.noteName(r.lowestMidi)} sampai ${PitchAnalyzer.noteName(r.highestMidi)}, paling sering ${PitchAnalyzer.noteName(r.commonMidi)}", style = MaterialTheme.typography.bodySmall)
                Text("Tepat nada (selisih ≤ 25 sen): ${r.inTunePercent.toInt()}% • rata-rata meleset ${r.meanAbsCents.toInt()} sen", style = MaterialTheme.typography.bodySmall)
                if (r.matchSongPercent >= 0f) Text("Cocok dengan nada yang sedang berbunyi di lagu: ${r.matchSongPercent.toInt()}%", style = MaterialTheme.typography.bodySmall)
                Text(
                    when {
                        r.inTunePercent >= 80f -> "Nadamu sudah dekat dengan lagu. Kekuatan Auto-Tune 30-50% sudah cukup supaya tetap natural."
                        r.inTunePercent >= 55f -> "Sebagian nada meleset. Kekuatan 50-70% dengan kecepatan 60-90 ms akan merapikan tanpa terdengar robot."
                        else -> "Banyak nada meleset dari kunci. Cek apakah kunci lagunya benar, lalu coba kekuatan 70-90%."
                    },
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary
                )
            }
        }

        SectionCard("Warna suara") {
            LabeledSlider("Hangat (bass suara)", v.warmthDb, -6f..6f, dbText(v.warmthDb)) { x -> vm.updateVocal { it.copy(warmthDb = x) } }
            LabeledSlider("Kurangi bindeng", v.mudCutDb, -8f..2f, dbText(v.mudCutDb)) { x -> vm.updateVocal { it.copy(mudCutDb = x) } }
            LabeledSlider("Kejelasan", v.presenceDb, -6f..6f, dbText(v.presenceDb)) { x -> vm.updateVocal { it.copy(presenceDb = x) } }
            LabeledSlider("Kilau (udara)", v.airDb, -6f..6f, dbText(v.airDb)) { x -> vm.updateVocal { it.copy(airDb = x) } }
            LabeledSlider("Peredam desis \"s\"", v.deEss, 0f..1f, pctText(v.deEss)) { x -> vm.updateVocal { it.copy(deEss = x) } }
            LabeledSlider("Kompresor (volume rata)", v.compression, 0f..1f, pctText(v.compression)) { x -> vm.updateVocal { it.copy(compression = x) } }
            LabeledSlider("Saturasi hangat", v.saturation, 0f..1f, pctText(v.saturation)) { x -> vm.updateVocal { it.copy(saturation = x) } }
        }

        SectionCard("Mix & ruang (langsung terdengar)") {
            LabeledSlider("Volume suara", m.voiceDb, -18f..6f, dbText(m.voiceDb)) { x -> vm.updateMix { it.copy(voiceDb = x) } }
            if (vm.musicName != null) LabeledSlider("Volume musik", m.musicDb, -30f..6f, dbText(m.musicDb)) { x -> vm.updateMix { it.copy(musicDb = x) } }
            LabeledSlider("Reverb", m.reverbMix, 0f..0.6f, pctText(m.reverbMix / 0.6f)) { x -> vm.updateMix { it.copy(reverbMix = x) } }
            LabeledSlider("Ukuran ruang", m.reverbSize, 0f..1f, pctText(m.reverbSize)) { x -> vm.updateMix { it.copy(reverbSize = x) } }
            LabeledSlider("Redaman ruang", m.reverbDamp, 0f..1f, pctText(m.reverbDamp)) { x -> vm.updateMix { it.copy(reverbDamp = x) } }
            LabeledSlider("Echo", m.echoMix, 0f..0.5f, pctText(m.echoMix / 0.5f)) { x -> vm.updateMix { it.copy(echoMix = x) } }
            if (m.echoMix > 0f) {
                LabeledSlider("Jarak echo", m.echoMs, 60f..800f, "${m.echoMs.toInt()} ms") { x -> vm.updateMix { it.copy(echoMs = x) } }
                LabeledSlider("Pantulan echo", m.echoFeedback, 0f..0.8f, pctText(m.echoFeedback)) { x -> vm.updateMix { it.copy(echoFeedback = x) } }
            }
            LabeledSlider("Suara tebal (double)", m.doubler, 0f..1f, pctText(m.doubler)) { x -> vm.updateMix { it.copy(doubler = x) } }
            if (vm.musicName != null) {
                if (!vm.musicInstrumental && !vm.useAiKaraoke) {
                    LabeledSlider("Kurangi vokal asli lagu", m.vocalRemoval, 0f..1f, pctText(m.vocalRemoval)) { x -> vm.updateMix { it.copy(vocalRemoval = x) } }
                }
                LabeledSlider("Geser timing suara", m.offsetMs, -300f..300f, "%+d ms".format(m.offsetMs.toInt())) { x -> vm.updateMix { it.copy(offsetMs = x) } }
                Text("Kalau suara terdengar telat dari musik, geser ke kanan; kalau terlalu cepat, geser ke kiri. Earphone bluetooth biasanya butuh +150 sampai +250 ms.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }

        SectionCard("Simpan lagu") {
            Text("Disimpan ke folder Music/TuneSinging dan tab Hasil.", style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { doExport(ExportFormat.M4A) }, enabled = !busy) { Text("Simpan M4A") }
                OutlinedButton(onClick = { doExport(ExportFormat.WAV) }, enabled = !busy) { Text("Simpan WAV") }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun Dropdown(label: String, options: List<String>, onPick: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { open = true }) { Text(label) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEachIndexed { i, o -> DropdownMenuItem(text = { Text(o) }, onClick = { open = false; onPick(i) }) }
        }
    }
}

@Composable
private fun ResultsScreen(vm: MainViewModel) {
    val ctx = LocalContext.current
    var playingFile by remember { mutableStateOf<File?>(null) }
    val mp = remember { MediaPlayer() }
    DisposableEffect(Unit) { onDispose { runCatching { mp.release() } } }
    fun stop() { runCatching { mp.stop(); mp.reset() }; playingFile = null }
    fun play(f: File) {
        stop()
        vm.stopPreview()
        runCatching {
            mp.setDataSource(f.absolutePath)
            mp.setOnCompletionListener { playingFile = null }
            mp.prepare(); mp.start(); playingFile = f
        }.onFailure { vm.message = "Tidak bisa memutar ${f.name}" }
    }
    if (vm.exports.isEmpty()) {
        Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
            Text("Belum ada lagu yang disimpan. Simpan dari tab Studio.", textAlign = TextAlign.Center)
        }
        return
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(vm.exports, key = { it.absolutePath }) { f ->
            Card(Modifier.fillMaxWidth()) {
                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { if (playingFile == f) stop() else play(f) }) {
                        Icon(if (playingFile == f) Icons.Filled.Stop else Icons.Filled.PlayArrow, "Putar")
                    }
                    Column(Modifier.weight(1f)) {
                        Text(f.name, style = MaterialTheme.typography.bodyMedium)
                        Text("%.1f MB".format(f.length() / 1_048_576.0), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    IconButton(onClick = {
                        val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".fileprovider", f)
                        val send = Intent(Intent.ACTION_SEND).apply {
                            type = if (f.name.endsWith(".wav")) "audio/wav" else "audio/mp4"
                            putExtra(Intent.EXTRA_STREAM, uri)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        ctx.startActivity(Intent.createChooser(send, "Bagikan lagu"))
                    }) { Icon(Icons.Filled.Share, "Bagikan") }
                    IconButton(onClick = { if (playingFile == f) stop(); vm.deleteExport(f) }) { Icon(Icons.Filled.Delete, "Hapus", tint = Color(0xFFFF8A80)) }
                }
            }
        }
        item {
            Text("Menghapus di sini hanya menghapus salinan di aplikasi. Salinan di folder Music/TuneSinging tetap ada.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
