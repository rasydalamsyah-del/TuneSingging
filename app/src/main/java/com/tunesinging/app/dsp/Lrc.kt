package com.tunesinging.app.dsp

/** One lyric line; [timeMs] < 0 for unsynced (plain) lyrics. */
data class LyricLine(val timeMs: Long, val text: String)

/** A count-in before a lyric line that follows a pause: [msLeft] until line [index] starts. */
data class LyricCue(val index: Int, val msLeft: Long)

data class Lyrics(val lines: List<LyricLine>, val synced: Boolean, val source: String) {
    /**
     * Lines that start a new sung section and get a count-in: the first sung line, a line
     * after an instrumental marker (an empty LRC line), and a line whose gap to the
     * previous one is clearly longer than this song's normal line-to-line gap. Slow
     * songs have long gaps between every line, so a fixed threshold would cue them all.
     */
    fun cueLines(minGapMs: Long = 6000): List<Int> = if (synced) cueCache(minGapMs) else emptyList()

    private val cueMemo = HashMap<Long, List<Int>>()

    private fun cueCache(minGapMs: Long): List<Int> = cueMemo.getOrPut(minGapMs) {
        val sung = lines.indices.filter { lines[it].text.isNotBlank() && lines[it].text != "♪" }
        if (sung.isEmpty()) return@getOrPut emptyList()
        val normal = ArrayList<Long>()
        for (k in 1 until sung.size) {
            val a = sung[k - 1]; val b = sung[k]
            if (b == a + 1) normal.add(lines[b].timeMs - lines[a].timeMs)
        }
        val median = if (normal.isEmpty()) 4000L else normal.sorted()[normal.size / 2]
        val threshold = maxOf(minGapMs, (median * 1.6).toLong())
        val out = ArrayList<Int>()
        out.add(sung[0])
        for (k in 1 until sung.size) {
            val a = sung[k - 1]; val b = sung[k]
            val gap = lines[b].timeMs - lines[a].timeMs
            val marker = (a + 1 until b).lastOrNull()
            val afterMarker = marker != null && lines[b].timeMs - lines[marker].timeMs >= 2500
            if (afterMarker || gap >= threshold) out.add(b)
        }
        out
    }

    /** The count-in that is running at lyric time [ms], if any (within [leadMs] before a cue line). */
    fun cueAt(ms: Long, leadMs: Long = 3000, gapMs: Long = 6000): LyricCue? {
        if (!synced || lines.isEmpty()) return null
        val cues = cueLines(gapMs)
        // first cue line that has not started yet
        var lo = 0; var hi = cues.size
        while (lo < hi) { val m = (lo + hi) ushr 1; if (lines[cues[m]].timeMs <= ms) lo = m + 1 else hi = m }
        if (lo >= cues.size) return null
        val next = cues[lo]
        // only if no other sung line comes before it (the singer is not mid-phrase)
        val cur = indexAt(ms)
        if (cur >= 0 && (cur + 1 until next).any { lines[it].text.isNotBlank() && lines[it].text != "♪" }) return null
        val left = lines[next].timeMs - ms
        return if (left in 1..leadMs) LyricCue(next, left) else null
    }

    /** Index of the line being sung at [ms] (music time), or -1 before the first line. */
    fun indexAt(ms: Long): Int {
        if (!synced || lines.isEmpty()) return -1
        var lo = 0; var hi = lines.size - 1; var ans = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (lines[mid].timeMs <= ms) { ans = mid; lo = mid + 1 } else hi = mid - 1
        }
        return ans
    }
}

/** Parser for the LRC lyrics format: "[mm:ss.xx] text", several stamps per line, [offset:±ms]. */
object Lrc {
    private val stamp = Regex("""\[(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?]""")
    private val offsetTag = Regex("""\[offset:\s*([+-]?\d+)\s*]""", RegexOption.IGNORE_CASE)
    private val metaTag = Regex("""^\[[a-zA-Z]+:.*]$""")

    fun parse(text: String, source: String = "LRC"): Lyrics {
        val offset = offsetTag.find(text)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
        val out = ArrayList<LyricLine>()
        var anyStamp = false
        for (raw in text.lines()) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            val stamps = stamp.findAll(line).toList()
            if (stamps.isEmpty() || stamps.first().range.first != 0) {
                if (metaTag.matches(line)) continue
                out.add(LyricLine(-1, line))
                continue
            }
            // text follows the last leading timestamp
            var end = 0
            for (m in stamps) { if (m.range.first == end) end = m.range.last + 1 else break }
            val body = line.substring(end).trim()
            for (m in stamps) {
                if (m.range.last >= end) break
                val min = m.groupValues[1].toLong()
                val sec = m.groupValues[2].toLong()
                val fracStr = m.groupValues[3]
                val frac = when (fracStr.length) { 0 -> 0L; 1 -> fracStr.toLong() * 100; 2 -> fracStr.toLong() * 10; else -> fracStr.take(3).toLong() }
                // LRC offset: positive values make lyrics appear sooner
                out.add(LyricLine((min * 60_000 + sec * 1000 + frac - offset).coerceAtLeast(0), body))
                anyStamp = true
            }
        }
        return if (anyStamp) {
            Lyrics(out.filter { it.timeMs >= 0 }.sortedBy { it.timeMs }, true, source)
        } else {
            Lyrics(out.map { LyricLine(-1, it.text) }, false, source)
        }
    }

    fun plain(text: String, source: String): Lyrics =
        Lyrics(text.lines().map { it.trim() }.filter { it.isNotEmpty() }.map { LyricLine(-1, it) }, false, source)

    /** Guesses title and artist from a file name like "Artist - Title (Lirik Lagu).mp3". */
    fun guessTitleArtist(fileName: String): Pair<String, String> {
        var n = fileName.substringBeforeLast('.').replace('_', ' ')
        n = n.replace(Regex("""\(.*?\)|\[.*?]"""), " ")
        n = n.replace(Regex("""(?i)\b(lirik lagu|lirik|lyrics?|official|video|audio|karaoke|karoke|instrumental|minus one|hd|mp3)\b"""), " ")
        n = n.replace(Regex("""\s+"""), " ").trim()
        val parts = n.split(" - ", " – ", " — ").map { it.trim() }.filter { it.isNotEmpty() }
        return when {
            parts.size >= 2 -> {
                // usually "Artist - Title"; if the second part looks like a single name, swap
                parts[1] to parts[0]
            }
            else -> n to ""
        }
    }
}
