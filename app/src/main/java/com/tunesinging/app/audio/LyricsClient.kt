package com.tunesinging.app.audio

import com.tunesinging.app.dsp.Lrc
import com.tunesinging.app.dsp.Lyrics
import org.json.JSONArray
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** One search result from LRCLIB (https://lrclib.net), a free, open lyrics database. */
data class LyricsHit(
    val id: Long, val track: String, val artist: String, val album: String,
    val durationSec: Int, val instrumental: Boolean, val synced: String?, val plain: String?
) {
    val hasSynced: Boolean get() = !synced.isNullOrBlank()
    fun toLyrics(): Lyrics? = when {
        hasSynced -> Lrc.parse(synced!!, "LRCLIB")
        !plain.isNullOrBlank() -> Lrc.plain(plain, "LRCLIB")
        else -> null
    }
}

/** Fetches lyrics at the moment they are needed; nothing is bundled or stored by the app. */
object LyricsClient {
    private const val API = "https://lrclib.net/api/search"
    private const val UA = "TuneSinging/1.0 (https://github.com/rasydalamsyah-del/TuneSingging)"

    fun search(title: String, artist: String): List<LyricsHit> {
        val q = buildString {
            append(API).append("?track_name=").append(enc(title.trim()))
            if (artist.isNotBlank()) append("&artist_name=").append(enc(artist.trim()))
        }
        var hits = fetch(q)
        // a strict title+artist search can miss spelling variants; retry as free text
        if (hits.isEmpty()) hits = fetch(API + "?q=" + enc((title + " " + artist).trim()))
        // synced lyrics first, then closest title
        return hits.sortedWith(compareByDescending<LyricsHit> { it.hasSynced }.thenBy { if (it.track.equals(title.trim(), true)) 0 else 1 })
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    private fun fetch(url: String): List<LyricsHit> {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 10_000; conn.readTimeout = 15_000
            conn.setRequestProperty("User-Agent", UA)
            conn.setRequestProperty("Accept", "application/json")
            val code = conn.responseCode
            if (code == 404) return emptyList()
            if (code != 200) throw IOException("Layanan lirik sedang bermasalah (HTTP $code)")
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            return parse(body)
        } catch (e: java.net.UnknownHostException) {
            throw IOException("Tidak ada koneksi internet untuk mencari lirik")
        } catch (e: java.net.SocketTimeoutException) {
            throw IOException("Pencarian lirik terlalu lama, coba lagi")
        } finally {
            conn.disconnect()
        }
    }

    fun parse(json: String): List<LyricsHit> {
        val arr = JSONArray(json)
        val out = ArrayList<LyricsHit>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            fun str(k: String): String? = if (o.isNull(k)) null else o.optString(k, null)
            out.add(
                LyricsHit(
                    id = o.optLong("id"), track = str("trackName") ?: "", artist = str("artistName") ?: "",
                    album = str("albumName") ?: "", durationSec = o.optDouble("duration", 0.0).toInt(),
                    instrumental = o.optBoolean("instrumental", false),
                    synced = str("syncedLyrics"), plain = str("plainLyrics")
                )
            )
        }
        return out
    }
}
