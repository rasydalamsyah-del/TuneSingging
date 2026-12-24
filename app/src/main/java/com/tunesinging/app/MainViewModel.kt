package com.tunesinging.app

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.tunesinging.app.audio.AiKaraoke
import com.tunesinging.app.audio.AudioDecoder
import com.tunesinging.app.audio.AudioFocus
import com.tunesinging.app.audio.ExportFormat
import com.tunesinging.app.audio.LyricsClient
import com.tunesinging.app.audio.LyricsHit
import com.tunesinging.app.audio.Exporter
import com.tunesinging.app.audio.MixPlayer
import com.tunesinging.app.audio.PcmFileSource
import com.tunesinging.app.audio.Peaks
import com.tunesinging.app.audio.RecordingSession
import com.tunesinging.app.audio.SAMPLE_RATE
import com.tunesinging.app.dsp.CueClicker
import com.tunesinging.app.dsp.KeyDetector
import com.tunesinging.app.dsp.Lrc
import com.tunesinging.app.dsp.Lyrics
import com.tunesinging.app.dsp.MelodyCompare
import com.tunesinging.app.dsp.MelodyReport
import com.tunesinging.app.dsp.MixEngine
import com.tunesinging.app.dsp.MixParams
import com.tunesinging.app.dsp.PitchAnalyzer
import com.tunesinging.app.dsp.PitchReport
import com.tunesinging.app.dsp.Preset
import com.tunesinging.app.dsp.Presets
import com.tunesinging.app.dsp.SongKey
import com.tunesinging.app.dsp.VocalChain
import com.tunesinging.app.dsp.VocalParams
import com.tunesinging.app.dsp.WavReader
import com.tunesinging.app.dsp.WavWriter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val ctx: Context get() = getApplication()
    private val sessionDir = File(app.filesDir, "session").apply { mkdirs() }
    val exportDir = File(app.filesDir, "exports").apply { mkdirs() }
    private val musicFile = File(sessionDir, "music.pcm")
    private val aiMusicFile = File(sessionDir, "music_ai.pcm")
    private val aiVocalFile = File(sessionDir, "music_ai_vocal.pcm")
    private val takeFile = File(sessionDir, "take.wav")
    private val prefs = app.getSharedPreferences("session", Context.MODE_PRIVATE)

    // ---- music
    var musicName by mutableStateOf<String?>(null); private set
    var musicFrames by mutableLongStateOf(0L); private set
    var musicPeaks by mutableStateOf(FloatArray(0)); private set
    var songKey by mutableStateOf<SongKey?>(null); private set
    var analyzingKey by mutableStateOf(false); private set
    /** Use the key/tuning detected from the imported song for pitch correction. */
    var followSongKey by mutableStateOf(prefsFollow(app))
        private set
    var pitchReport by mutableStateOf<PitchReport?>(null); private set
    /** The imported music is already a karaoke/instrumental track: no vocal removal is applied. */
    var musicInstrumental by mutableStateOf(false); private set
    /** Use the AI-separated accompaniment instead of the original song. */
    var useAiKaraoke by mutableStateOf(false); private set
    var aiKaraokeReady by mutableStateOf(false); private set
    var melodyReport by mutableStateOf<MelodyReport?>(null); private set

    // ---- lyrics (fetched when needed, kept in memory only)
    var lyrics by mutableStateOf<Lyrics?>(null); private set
    var lyricsTitle by mutableStateOf<String?>(null); private set
    var lyricsOffsetMs by mutableLongStateOf(0L); private set
    var lyricsHits by mutableStateOf<List<LyricsHit>>(emptyList()); private set
    var lyricsSearching by mutableStateOf(false); private set
    var lyricsSearchError by mutableStateOf<String?>(null); private set
    /** Music time used to highlight the current lyric line. */
    var lyricsClockMs by mutableLongStateOf(0L); private set
    /** Count-in 3-2-1 before lines that follow a pause. */
    var cueEnabled by mutableStateOf(app.getSharedPreferences("session", Context.MODE_PRIVATE).getBoolean("cueEnabled", true)); private set
    /** Audible tick for the count-in, only when headphones are connected. */
    var cueClickEnabled by mutableStateOf(app.getSharedPreferences("session", Context.MODE_PRIVATE).getBoolean("cueClick", false)); private set
    private val clicker = CueClicker(SAMPLE_RATE)

    // ---- backing track preview (music alone, no recording)
    var musicPlayer by mutableStateOf<MixPlayer?>(null); private set
    var musicPlaying by mutableStateOf(false); private set
    var musicPos by mutableLongStateOf(0L); private set
    private var musicPlayerJob: Job? = null

    // ---- busy / messages
    var busyText by mutableStateOf<String?>(null); private set
    var busyProgress by mutableFloatStateOf(0f); private set
    var message by mutableStateOf<String?>(null)

    // ---- recording
    var recording by mutableStateOf(false); private set
    var recLevel by mutableFloatStateOf(0f); private set
    var recElapsedMs by mutableLongStateOf(0L); private set
    var monitorEnabled by mutableStateOf(false)
    var monitorLevel by mutableFloatStateOf(0.8f)
    var rawMic by mutableStateOf(false)
    private var session: RecordingSession? = null
    private var recJob: Job? = null

    // ---- take
    var take by mutableStateOf<FloatArray?>(null); private set
    var takePeaks by mutableStateOf(FloatArray(0)); private set
    var latencyFrames by mutableLongStateOf(0L); private set
    var latencyMeasured by mutableStateOf(true); private set

    // ---- processing
    var vocal by mutableStateOf(Presets.suaraRudi.vocal); private set
    var mix by mutableStateOf(Presets.suaraRudi.mix); private set
    var presetName by mutableStateOf(Presets.suaraRudi.name); private set
    var processed by mutableStateOf<FloatArray?>(null); private set
    var processedFor by mutableStateOf<VocalParams?>(null); private set
    val processedStale: Boolean get() = processed == null || processedFor != vocal

    // ---- preview player
    var player by mutableStateOf<MixPlayer?>(null); private set
    var playing by mutableStateOf(false); private set
    var playPos by mutableLongStateOf(0L); private set
    private var playerJob: Job? = null

    // Pause preview when another app (e.g. a call) takes the audio output.
    // Recording is not stopped on focus loss so a notification sound can't ruin a take.
    private val focus = AudioFocus(app) { viewModelScope.launch(Dispatchers.Main) { player?.pause(); musicPlayer?.pause() } }

    // ---- results
    var exports by mutableStateOf<List<File>>(emptyList()); private set

    private fun restoreSession() {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                if (musicFile.exists() && musicFile.length() > 0) {
                    val name = prefs.getString("musicName", null)
                    val peaks = Peaks.ofPcm(musicFile)
                    withContext(Dispatchers.Main) {
                        musicInstrumental = prefs.getBoolean("musicInstrumental", false)
                        aiKaraokeReady = aiMusicFile.exists() && aiMusicFile.length() > 0
                        useAiKaraoke = aiKaraokeReady && prefs.getBoolean("useAi", false)
                        musicName = name ?: "Musik"
                        musicFrames = musicFile.length() / 4
                        musicPeaks = peaks
                    }
                    analyzeSongKey(announce = false)
                }
                if (takeFile.exists() && takeFile.length() > 44) {
                    val wav = WavReader.read(takeFile)
                    if (wav.sampleRate == SAMPLE_RATE && wav.channels == 1) {
                        val lat = prefs.getLong("latency", 0L)
                        val ok = prefs.getBoolean("latencyOk", true)
                        withContext(Dispatchers.Main) { setTake(wav.samples, lat, ok) }
                    }
                }
            }
        }
    }

    private fun runBusy(text: String, block: suspend (progress: (Float) -> Unit) -> Unit) {
        if (busyText != null) return
        busyText = text
        busyProgress = 0f
        viewModelScope.launch {
            try {
                withContext(Dispatchers.Default) {
                    block { p -> viewModelScope.launch(Dispatchers.Main) { busyProgress = p } }
                }
            } catch (e: Throwable) {
                message = e.message ?: e.javaClass.simpleName
            } finally {
                busyText = null
            }
        }
    }

    // ================= Music =================
    fun importMusic(uri: Uri) {
        stopPreview()
        runBusy("Membaca musik…") { progress ->
            val name = AudioDecoder.displayName(ctx, uri)
            val tmp = File(sessionDir, "music.tmp")
            aiMusicFile.delete(); aiVocalFile.delete()
            val r = AudioDecoder.decodeToStereoPcm(ctx, uri, tmp, progress)
            if (!tmp.renameTo(musicFile)) { tmp.copyTo(musicFile, overwrite = true); tmp.delete() }
            val peaks = Peaks.ofPcm(musicFile)
            val instrumental = looksInstrumental(name)
            prefs.edit().putString("musicName", name).putBoolean("musicInstrumental", instrumental).putBoolean("useAi", false).apply()
            withContext(Dispatchers.Main) {
                musicInstrumental = instrumental
                useAiKaraoke = false
                aiKaraokeReady = false
                melodyReport = null
                if (instrumental) mix = mix.copy(vocalRemoval = 0f)
                musicName = name
                musicFrames = r.frames
                musicPeaks = peaks
                songKey = null
                pitchReport = null
                rebuildPlayer()
            }
            analyzeSongKey(announce = true)
        }
    }

    /** Detects key + tuning of the music; with [followSongKey] the auto-tune uses them. */
    private suspend fun analyzeSongKey(announce: Boolean) {
        if (!musicFile.exists()) return
        withContext(Dispatchers.Main) { analyzingKey = true }
        try {
            val k = PcmFileSource(musicFile).use { KeyDetector.analyze(it, SAMPLE_RATE) }
            withContext(Dispatchers.Main) {
                songKey = k
                if (followSongKey) applySongKeyToVocal(k, enableTune = announce)
                if (announce) message = "Kunci lagu terdeteksi: ${k.name}" + tuningText(k) + if (followSongKey) ". Auto-Tune mengikuti kunci ini." else ""
            }
        } catch (e: Exception) {
            withContext(Dispatchers.Main) { if (announce) message = "Kunci lagu tidak bisa dideteksi" }
        } finally {
            withContext(Dispatchers.Main) { analyzingKey = false }
        }
    }

    private fun applySongKeyToVocal(k: SongKey, enableTune: Boolean) {
        var v = vocal.copy(tuneKey = k.tonic, tuneScale = k.scale, tuneRefCents = k.tuningCents)
        // a moderate, natural correction so the voice moves toward the song without sounding robotic
        if (enableTune && !v.tuneEnabled) v = v.copy(tuneEnabled = true, tuneStrength = 0.5f, tuneSpeedMs = 90f)
        vocal = v
    }

    fun changeFollowSongKey(on: Boolean) {
        followSongKey = on
        prefs.edit().putBoolean("followSongKey", on).apply()
        val k = songKey
        if (on && k != null) applySongKeyToVocal(k, enableTune = false)
        else if (!on) vocal = vocal.copy(tuneRefCents = 0f)
    }

    /** Measures how close the recorded singing is to the song's key and to the notes playing in the music. */
    fun analyzePitch() {
        val t = take ?: run { message = "Rekam atau impor suara dulu"; return }
        val v = vocal
        val k = if (musicName != null) songKey else null
        val shift = latencyFrames + (mix.offsetMs / 1000f * SAMPLE_RATE).toLong()
        runBusy("Mengecek nada…") { progress ->
            val r = PitchAnalyzer.analyze(t, SAMPLE_RATE, v.tuneKey, v.tuneScale, v.tuneRefCents, k, shift, progress)
            withContext(Dispatchers.Main) {
                pitchReport = r
                if (r == null) message = "Nada belum terbaca, coba rekaman yang lebih panjang"
            }
        }
    }

    fun removeMusic() {
        stopPreview()
        musicFile.delete(); aiMusicFile.delete(); aiVocalFile.delete()
        prefs.edit().remove("musicName").remove("useAi").remove("musicInstrumental").apply()
        useAiKaraoke = false; aiKaraokeReady = false; musicInstrumental = false; melodyReport = null
        musicName = null; musicFrames = 0; musicPeaks = FloatArray(0); songKey = null
        vocal = vocal.copy(tuneRefCents = 0f)
        rebuildPlayer()
    }

    /** Imports an existing vocal recording instead of recording a new one. */
    fun importVocal(uri: Uri) {
        stopPreview()
        runBusy("Membaca rekaman vokal…") { progress ->
            val v = AudioDecoder.decodeToMono(ctx, uri, File(sessionDir, "vocal.tmp"), progress)
            saveTake(v, 0, true)
            withContext(Dispatchers.Main) {
                setTake(v, 0, true)
                message = "Vokal diimpor (${formatTime(v.size * 1000L / SAMPLE_RATE)})"
            }
        }
    }

    // ================= Karaoke sources =================
    private fun looksInstrumental(name: String): Boolean {
        val n = name.lowercase()
        return listOf("karaoke", "karoke", "instrumental", "minus one", "minusone", "minus-one", "backing track", "no vocal", "tanpa vokal", "inst.", "(inst)")
            .any { n.contains(it) }
    }

    /** What is actually played under the voice. */
    private fun playbackMusic(): File? = when {
        musicName == null || !musicFile.exists() -> null
        useAiKaraoke && aiMusicFile.exists() -> aiMusicFile
        else -> musicFile
    }

    /** The mix as used by the audio engine: no extra vocal removal on an instrumental or AI track. */
    private fun effectiveMix(): MixParams = if (musicInstrumental || useAiKaraoke) mix.copy(vocalRemoval = 0f) else mix

    fun changeInstrumental(on: Boolean) {
        musicInstrumental = on
        prefs.edit().putBoolean("musicInstrumental", on).apply()
        if (on && useAiKaraoke) changeUseAi(false)
        player?.let { engineFor(it)?.params = effectiveMix() }
        musicPlayer?.let { engineFor(it)?.params = effectiveMix() }
    }

    fun changeUseAi(on: Boolean) {
        if (on && !aiKaraokeReady) return
        useAiKaraoke = on
        prefs.edit().putBoolean("useAi", on).apply()
        rebuildPlayer()
    }

    val aiModelDownloaded: Boolean get() = AiKaraoke.isModelReady(ctx)

    /** Downloads the model once (about 39 MB) and separates the vocals from the imported song on the phone. */
    fun makeAiKaraoke() {
        if (musicName == null || !musicFile.exists()) { message = "Pilih musik dulu"; return }
        stopPreview()
        runBusy(if (AiKaraoke.isModelReady(ctx)) "Memisahkan vokal dengan AI…" else "Mengunduh model AI (${AiKaraoke.DOWNLOAD_MB} MB)…") { progress ->
            val needDownload = !AiKaraoke.isModelReady(ctx)
            if (needDownload) AiKaraoke.ensureModel(ctx) { progress(it * 0.3f) }
            val base = if (needDownload) 0.3f else 0f
            val tmpA = File(sessionDir, "music_ai.tmp"); val tmpV = File(sessionDir, "music_ai_vocal.tmp")
            val t0 = System.nanoTime()
            try {
                AiKaraoke.separate(ctx, musicFile, tmpA, tmpV) { progress(base + (1 - base) * it) }
            } catch (e: Throwable) { tmpA.delete(); tmpV.delete(); throw e }
            if (!tmpA.renameTo(aiMusicFile)) { tmpA.copyTo(aiMusicFile, true); tmpA.delete() }
            if (!tmpV.renameTo(aiVocalFile)) { tmpV.copyTo(aiVocalFile, true); tmpV.delete() }
            val sec = (System.nanoTime() - t0) / 1_000_000_000
            prefs.edit().putBoolean("useAi", true).apply()
            withContext(Dispatchers.Main) {
                aiKaraokeReady = true
                useAiKaraoke = true
                if (musicInstrumental) { musicInstrumental = false; prefs.edit().putBoolean("musicInstrumental", false).apply() }
                rebuildPlayer()
                message = "Karaoke AI siap (diproses $sec detik)"
            }
        }
    }

    /** Compares the take with the original singer (AI-separated vocal), note by note, on the music timeline. */
    fun compareWithSinger() {
        val t = take ?: run { message = "Rekam dulu sambil musik diputar"; return }
        if (!aiVocalFile.exists()) { message = "Buat karaoke AI dulu, supaya suara penyanyi aslinya bisa dipisahkan"; return }
        val shift = latencyFrames + (mix.offsetMs / 1000f * SAMPLE_RATE).toLong()
        runBusy("Membandingkan dengan penyanyi asli…") { progress ->
            val ref = PcmFileSource(aiVocalFile).use { src ->
                val n = src.frames.toInt(); val out = FloatArray(n); val buf = FloatArray(16384 * 2); var pos = 0
                while (pos < n) { val c = minOf(16384, n - pos); src.read(pos.toLong(), buf, c); for (i in 0 until c) out[pos + i] = (buf[2 * i] + buf[2 * i + 1]) * 0.5f; pos += c }
                out
            }
            val r = MelodyCompare.compare(t, ref, SAMPLE_RATE, shift, progress)
            withContext(Dispatchers.Main) { melodyReport = r }
        }
    }

    // ================= Lyrics =================
    fun guessLyricsQuery(): Pair<String, String> = musicName?.let { Lrc.guessTitleArtist(it) } ?: ("" to "")

    fun searchLyrics(title: String, artist: String) {
        if (title.isBlank()) { lyricsSearchError = "Isi judul lagu dulu"; return }
        lyricsSearching = true; lyricsSearchError = null; lyricsHits = emptyList()
        viewModelScope.launch {
            try {
                val hits = withContext(Dispatchers.IO) { LyricsClient.search(title, artist) }
                    .filter { !it.instrumental && (it.hasSynced || !it.plain.isNullOrBlank()) }
                lyricsHits = hits
                if (hits.isEmpty()) lyricsSearchError = "Lirik tidak ketemu. Coba judul lain, tempel lirik sendiri, atau buka file .lrc."
            } catch (e: Exception) {
                lyricsSearchError = e.message ?: "Gagal mencari lirik"
            } finally { lyricsSearching = false }
        }
    }

    fun pickLyrics(hit: LyricsHit) {
        val l = hit.toLyrics() ?: return
        lyrics = l; lyricsTitle = "${hit.track} - ${hit.artist}"; onLyricsSet()
        lyricsHits = emptyList()
        message = if (l.synced) "Lirik bertanda waktu dipasang" else "Lirik dipasang (tanpa tanda waktu, tidak bergulir otomatis)"
    }

    fun pasteLyrics(text: String) {
        if (text.isBlank()) return
        val l = Lrc.parse(text, "Tempelan")
        lyrics = l; lyricsTitle = "Lirik tempelan"; onLyricsSet()
        message = if (l.synced) "Lirik bertanda waktu dipasang" else "Lirik dipasang tanpa tanda waktu"
    }

    fun openLrc(uri: Uri) {
        viewModelScope.launch {
            try {
                val text = withContext(Dispatchers.IO) {
                    ctx.contentResolver.openInputStream(uri)?.use { inp ->
                        val bytes = inp.readBytes()
                        if (bytes.size > 512 * 1024) throw IllegalArgumentException("File lirik terlalu besar")
                        String(bytes, Charsets.UTF_8)
                    } ?: ""
                }
                val l = Lrc.parse(text, "File")
                if (l.lines.isEmpty()) { message = "File itu tidak berisi lirik"; return@launch }
                lyrics = l; lyricsTitle = AudioDecoder.displayName(ctx, uri); onLyricsSet()
                message = if (l.synced) "Lirik dari file dipasang" else "File tidak punya tanda waktu, lirik ditampilkan tanpa bergulir"
            } catch (e: Exception) { message = e.message ?: "Gagal membuka file lirik" }
        }
    }

    private fun offsetKey() = "lyricsOffset:" + (musicName ?: "-")

    private fun setLyricsOffset(ms: Long) {
        lyricsOffsetMs = ms.coerceIn(-60_000, 60_000)
        prefs.edit().putLong(offsetKey(), lyricsOffsetMs).apply()
        updateCues()
    }

    /** Called whenever new lyrics are set: restore the timing saved for this song. */
    private fun onLyricsSet() {
        lyricsOffsetMs = prefs.getLong(offsetKey(), 0L)
        updateCues()
    }

    fun nudgeLyrics(deltaMs: Long) = setLyricsOffset(lyricsOffsetMs + deltaMs)

    /** "This line starts now": aligns line [index] with the music that is playing at this moment. */
    fun syncLineNow(index: Int) {
        val l = lyrics ?: return
        if (!l.synced || index !in l.lines.indices) return
        if (!(musicPlaying || playing || recording)) { message = "Putar musiknya dulu, lalu ketuk saat baris itu mulai"; return }
        setLyricsOffset(l.lines[index].timeMs - lyricsClockMs)
        message = "Lirik disesuaikan: baris itu mulai di ${formatTime(lyricsClockMs)}"
    }

    fun resetLyricsOffset() = setLyricsOffset(0)

    fun clearLyrics() { lyrics = null; lyricsTitle = null; lyricsOffsetMs = 0; updateCues() }

    fun changeCueEnabled(on: Boolean) { cueEnabled = on; prefs.edit().putBoolean("cueEnabled", on).apply(); updateCues() }

    fun changeCueClick(on: Boolean) { cueClickEnabled = on; prefs.edit().putBoolean("cueClick", on).apply(); updateCues() }

    fun headphonesConnected(): Boolean {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
        val heads = setOf(
            android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET, android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, android.media.AudioDeviceInfo.TYPE_USB_HEADSET,
            android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO
        ) + if (android.os.Build.VERSION.SDK_INT >= 31) setOf(android.media.AudioDeviceInfo.TYPE_BLE_HEADSET) else emptySet()
        return am.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS).any { it.type in heads }
    }

    /** Line starts (music frames) that get a count-in, for the audible tick. */
    private fun updateCues() {
        val l = lyrics
        clicker.cues = if (l == null || !cueEnabled) LongArray(0)
        else l.cueLines().map { ((l.lines[it].timeMs - lyricsOffsetMs).coerceAtLeast(0) * SAMPLE_RATE / 1000) }.toLongArray()
        // the tick goes to the headphones only, so it can never end up in the recorded voice
        clicker.enabled = cueEnabled && cueClickEnabled && headphonesConnected()
    }

    // ================= Backing track preview =================
    private fun rebuildMusicPlayer() {
        musicPlayer?.release()
        musicPlayerJob?.cancel()
        musicPlayer = null; musicPlaying = false; musicPos = 0
        val f = playbackMusic() ?: return
        val src = PcmFileSource(f)
        val e = MixEngine(SAMPLE_RATE, null, src, 0).apply { params = effectiveMix(); clicker = this@MainViewModel.clicker }
        val p = MixPlayer(e) { src.close() }
        engines[p] = e
        musicPlayer = p
        musicPlayerJob = viewModelScope.launch {
            launch { p.playing.collect { musicPlaying = it; if (it) focus.acquire() else if (!recording && !playing) focus.release() } }
            launch { p.position.collect { musicPos = it; if (!recording && !playing) lyricsClockMs = it * 1000 / SAMPLE_RATE } }
        }
    }

    val musicTotalFrames: Long get() = musicFrames

    /** The music file or its source may have changed: start the preview player afresh. */
    private fun rebuildMusicPlayerIfNeeded() {
        musicPlayer?.let { engines.remove(it) }
        rebuildMusicPlayer()
    }

    fun toggleMusic() {
        if (musicPlayer == null) rebuildMusicPlayer()
        val p = musicPlayer ?: return
        if (p.playing.value) p.pause() else { player?.pause(); updateCues(); p.play() }
    }

    fun stopMusic() { musicPlayer?.let { it.pause(); it.seek(0) }; lyricsClockMs = 0 }

    fun restartMusic() {
        if (musicPlayer == null) rebuildMusicPlayer()
        val p = musicPlayer ?: return
        player?.pause(); updateCues()
        p.seek(0); p.play()
    }

    fun seekMusic(fraction: Float) {
        if (musicPlayer == null) rebuildMusicPlayer()
        val p = musicPlayer ?: return
        p.seek((fraction * p.totalFrames).toLong())
        lyricsClockMs = (fraction * p.totalFrames).toLong() * 1000 / SAMPLE_RATE
    }

    // ================= Recording =================
    fun startRecording() {
        if (recording || busyText != null) return
        stopPreview()
        updateCues()
        val s = RecordingSession(
            ctx, playbackMusic(),
            mixParams = { effectiveMix() }, monitor = monitorEnabled, monitorLevel = { monitorLevel }, rawMic = rawMic,
            clicker = clicker
        )
        try {
            s.start()
        } catch (e: Exception) {
            message = e.message ?: "Tidak bisa mulai merekam"
            return
        }
        session = s
        focus.acquire()
        recording = true
        recElapsedMs = 0
        recJob = viewModelScope.launch {
            while (isActive && recording) {
                recLevel = s.level.value
                recElapsedMs = s.elapsedMs.value
                lyricsClockMs = s.musicPositionMs.value
                if (s.autoStopped.value) { stopRecording(); message = "Batas 15 menit tercapai, rekaman dihentikan" }
                delay(50)
            }
        }
    }

    fun stopRecording() {
        val s = session ?: return
        session = null
        recording = false
        recJob?.cancel()
        recLevel = 0f
        focus.release()
        runBusy("Menyimpan rekaman…") { _ ->
            val t = s.stop() ?: throw IllegalStateException("Tidak ada suara yang terekam")
            saveTake(t.voice, t.latencyFrames, t.latencyMeasured)
            withContext(Dispatchers.Main) {
                setTake(t.voice, t.latencyFrames, t.latencyMeasured)
                mix = mix.copy(offsetMs = 0f)
                message = "Rekaman tersimpan (${formatTime(t.voice.size * 1000L / SAMPLE_RATE)}). Buka Studio untuk menghaluskan suara."
            }
        }
    }

    private fun saveTake(v: FloatArray, latency: Long, ok: Boolean) {
        WavWriter(takeFile, SAMPLE_RATE, 1).use { it.write(v) }
        prefs.edit().putLong("latency", latency).putBoolean("latencyOk", ok).apply()
    }

    private fun setTake(v: FloatArray, latency: Long, ok: Boolean) {
        take = v
        pitchReport = null
        melodyReport = null
        takePeaks = Peaks.ofMono(v)
        latencyFrames = latency
        latencyMeasured = ok
        processed = null
        processedFor = null
        rebuildPlayer()
    }

    // ================= Processing =================
    fun updateVocal(f: (VocalParams) -> VocalParams) { vocal = f(vocal); presetName = "Kustom" }

    fun updateMix(f: (MixParams) -> MixParams) {
        mix = f(mix)
        player?.let { engineFor(it)?.params = effectiveMix() }
        musicPlayer?.let { engineFor(it)?.params = effectiveMix() }
    }

    fun applyPreset(p: Preset) {
        val k = songKey
        vocal = if (followSongKey && k != null) p.vocal.copy(tuneKey = k.tonic, tuneScale = k.scale, tuneRefCents = k.tuningCents) else p.vocal
        mix = p.mix.copy(offsetMs = mix.offsetMs, voiceDb = mix.voiceDb, musicDb = mix.musicDb)
        presetName = p.name
        player?.let { engineFor(it)?.params = effectiveMix() }
        process()
    }

    fun process() {
        val t = take ?: run { message = "Rekam atau impor suara dulu"; return }
        stopPreview()
        val params = vocal
        runBusy("Menghaluskan suara…") { progress ->
            val out = VocalChain.process(t, SAMPLE_RATE, params, progress)
            withContext(Dispatchers.Main) {
                processed = out
                processedFor = params
                rebuildPlayer()
            }
        }
    }

    // ================= Preview =================
    private val engines = HashMap<MixPlayer, MixEngine>()
    private fun engineFor(p: MixPlayer): MixEngine? = engines[p]

    private fun newEngine(): Pair<MixEngine, PcmFileSource?> {
        val src = playbackMusic()?.let { PcmFileSource(it) }
        val voice = processed ?: take
        val e = MixEngine(SAMPLE_RATE, voice, src, latencyFrames)
        e.params = effectiveMix()
        return e to src
    }

    private fun rebuildPlayer() {
        rebuildMusicPlayerIfNeeded()
        player?.let { old -> engines.remove(old); old.release() }
        playerJob?.cancel()
        playing = false
        playPos = 0
        if (take == null && musicName == null) { player = null; return }
        val (engine, src) = newEngine()
        val p = MixPlayer(engine) { src?.close() }
        engines[p] = engine
        player = p
        playerJob = viewModelScope.launch {
            launch { p.playing.collect { playing = it; if (it) focus.acquire() else if (!recording && !musicPlaying) focus.release() } }
            launch { p.position.collect { playPos = it; if (!recording && playing) lyricsClockMs = it * 1000 / SAMPLE_RATE } }
        }
    }

    fun togglePlay() {
        val p = player ?: return
        if (p.playing.value) p.pause() else { musicPlayer?.pause(); p.play() }
    }

    fun seek(fraction: Float) {
        val p = player ?: return
        p.seek((fraction * p.totalFrames).toLong())
    }

    val totalFrames: Long get() = player?.totalFrames ?: 0L

    fun stopPreview() { player?.pause(); musicPlayer?.pause() }

    // ================= Export =================
    fun export(format: ExportFormat, publish: Boolean) {
        if (take == null) { message = "Belum ada rekaman"; return }
        stopPreview()
        val needProcess = processedStale
        val params = vocal
        val mixNow = effectiveMix()
        runBusy("Menyiapkan lagu…") { progress ->
            var voice = processed
            if (needProcess || voice == null) {
                voice = VocalChain.process(take!!, SAMPLE_RATE, params) { progress(it * 0.4f) }
                val v = voice
                withContext(Dispatchers.Main) { processed = v; processedFor = params; rebuildPlayer() }
            }
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val base = "TuneSinging_$stamp"
            val src = playbackMusic()?.let { PcmFileSource(it) }
            try {
                val engine = MixEngine(SAMPLE_RATE, voice, src, latencyFrames).apply { this.params = mixNow }
                val wav = File(if (format == ExportFormat.WAV) exportDir else ctx.cacheDir, "$base.wav")
                Exporter.renderWav(engine, wav) { progress(0.4f + it * (if (format == ExportFormat.WAV) 0.6f else 0.3f)) }
                val final = if (format == ExportFormat.M4A) {
                    val m4a = File(exportDir, "$base.m4a")
                    try { Exporter.encodeM4a(wav, m4a) { progress(0.7f + it * 0.3f) } } finally { wav.delete() }
                    m4a
                } else wav
                val uri = if (publish) Exporter.publish(ctx, final, format) else null
                withContext(Dispatchers.Main) {
                    refreshExports()
                    message = if (uri != null) "Tersimpan: Music/TuneSinging/${final.name}" else "Tersimpan di aplikasi: ${final.name}"
                }
            } finally { src?.close() }
        }
    }

    fun refreshExports() {
        exports = exportDir.listFiles()?.filter { it.isFile && (it.name.endsWith(".wav") || it.name.endsWith(".m4a")) }
            ?.sortedByDescending { it.lastModified() } ?: emptyList()
    }

    fun deleteExport(f: File) { f.delete(); refreshExports() }

    init {
        refreshExports()
        restoreSession()
    }

    override fun onCleared() {
        session?.stop()
        player?.release()
        musicPlayer?.release()
        focus.release()
        super.onCleared()
    }

    companion object {
        private fun prefsFollow(app: Application) =
            app.getSharedPreferences("session", Context.MODE_PRIVATE).getBoolean("followSongKey", true)

        fun tuningText(k: SongKey): String =
            if (kotlin.math.abs(k.tuningCents) < 5f) "" else " (stem %+d sen dari A=440)".format(k.tuningCents.toInt())

        fun formatTime(ms: Long): String {
            val s = (ms / 1000).coerceAtLeast(0)
            return "%d:%02d".format(s / 60, s % 60)
        }
    }
}
