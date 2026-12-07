package com.streamflixreborn.streamflix.fragments.player.engine

import com.streamflixreborn.streamflix.utils.NetworkClient
import com.streamflixreborn.streamflix.utils.OpenSubtitles
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Request
import java.util.Locale
import kotlin.math.abs

/**
 * Picks OpenSubtitles files that fit the file being played. Searching by title alone returns
 * subtitles made for other releases (a WEB version, a PAL DVD, an extended cut), which drift or
 * sit seconds off. In order of trust: the file's OpenSubtitles hash, then the release name and
 * frame rate.
 */
object SubtitleMatch {

    /** What is known about the playing file. */
    class Stream(
        val release: String?,
        val fps: Float?,
        val hash: String? = null,
        val size: Long? = null,
    )

    const val EXACT_PREFIX = "[exact match] "

    private val bluray = Regex("(?<![a-z0-9])(blu-?ray|bd-?rip|br-?rip|bdremux|remux|bd25|bd50|uhd)(?![a-z0-9])", RegexOption.IGNORE_CASE)
    private val web = Regex("(?<![a-z0-9])(web-?dl|web-?rip|web|amzn|nf|dsnp|hmax|atvp|itunes)(?![a-z0-9])", RegexOption.IGNORE_CASE)
    private val hdtv = Regex("(?<![a-z0-9])(hdtv|pdtv|tvrip)(?![a-z0-9])", RegexOption.IGNORE_CASE)
    private val dvd = Regex("(?<![a-z0-9])(dvd-?rip|dvd|dvdscr)(?![a-z0-9])", RegexOption.IGNORE_CASE)
    private val editions = Regex("(?<![a-z0-9])(extended|director.?s.?cut|unrated|uncut|theatrical|imax|remastered|special.?edition)(?![a-z0-9])", RegexOption.IGNORE_CASE)
    private val groupTag = Regex("-([A-Za-z0-9]{3,15})(?:\\.[a-z0-9]{2,4})?\\s*$")

    fun sourceOf(text: String?): String? = when {
        text.isNullOrBlank() -> null
        bluray.containsMatchIn(text) -> "bluray"
        web.containsMatchIn(text) -> "web"
        hdtv.containsMatchIn(text) -> "hdtv"
        dvd.containsMatchIn(text) -> "dvd"
        else -> null
    }

    fun editionOf(text: String?): String? =
        text?.let { editions.find(it)?.value?.lowercase(Locale.ROOT)?.replace(Regex("[^a-z]"), "") }

    fun groupOf(text: String?): String? =
        text?.lines()?.firstOrNull()?.let { groupTag.find(it.trim())?.groupValues?.get(1)?.lowercase(Locale.ROOT) }

    /** subtitle fps / video fps when they differ by a PAL speed-up (about 4 %), else null. */
    fun fpsRatio(subFps: String?, videoFps: Float?): Double? {
        val sub = subFps?.toDoubleOrNull()?.takeIf { it in 20.0..61.0 } ?: return null
        val video = videoFps?.toDouble()?.takeIf { it in 20.0..61.0 } ?: return null
        val ratio = sub / video
        return ratio.takeIf { abs(it - 1.0) in 0.03..0.06 }
    }

    fun isExact(subtitle: OpenSubtitles.Subtitle): Boolean =
        subtitle.matchedBy.equals("moviehash", ignoreCase = true)

    fun score(subtitle: OpenSubtitles.Subtitle, stream: Stream): Int {
        if (isExact(subtitle)) return 1_000
        val name = listOfNotNull(subtitle.subFileName, subtitle.movieReleaseName).joinToString(" ")
        var score = 0
        val wantSource = sourceOf(stream.release)
        val hasSource = sourceOf(name)
        if (wantSource != null && hasSource != null) score += if (wantSource == hasSource) 30 else -20
        val wantEdition = editionOf(stream.release)
        val hasEdition = editionOf(name)
        if (wantEdition != hasEdition && (wantEdition != null || hasEdition != null)) score -= 25
        val group = groupOf(stream.release)
        if (group != null && name.lowercase(Locale.ROOT).contains(group)) score += 40
        val subFps = subtitle.movieFPS?.toDoubleOrNull()?.takeIf { it > 0 }
        val videoFps = stream.fps?.takeIf { it > 0 }
        if (subFps != null && videoFps != null) {
            // A matching frame rate is a good sign; a PAL one gets corrected on download, so it only loses a little.
            score += if (abs(subFps - videoFps) < 0.05) 15 else if (fpsRatio(subtitle.movieFPS, videoFps) != null) -5 else -30
        }
        if (subtitle.subFromTrusted == "1") score += 5
        if (subtitle.subBad == "1") score -= 50
        return score
    }

    /** Best fit first; exact (hash) matches are labelled so the viewer can see them. */
    fun rank(subtitles: List<OpenSubtitles.Subtitle>, stream: Stream): List<OpenSubtitles.Subtitle> =
        subtitles
            .sortedWith(
                compareByDescending<OpenSubtitles.Subtitle> { score(it, stream) }
                    .thenByDescending { it.subDownloadsCnt?.toLongOrNull() ?: 0L },
            )
            .map { s ->
                if (isExact(s) && s.subFileName?.startsWith(EXACT_PREFIX) == false) s.copy(subFileName = EXACT_PREFIX + s.subFileName) else s
            }

    private val srtTime = Regex("(\\d{1,2}):(\\d{2}):(\\d{2})[,.](\\d{3})")

    /** Stretches every SRT timestamp by [ratio]. */
    fun rescaleSrt(text: String, ratio: Double): String = srtTime.replace(text) { m ->
        val (h, min, s, ms) = m.destructured
        val total = ((h.toLong() * 3_600_000 + min.toLong() * 60_000 + s.toLong() * 1_000 + ms.toLong()) * ratio).toLong()
        String.format(
            Locale.ROOT, "%02d:%02d:%02d,%03d",
            total / 3_600_000, total / 60_000 % 60, total / 1_000 % 60, total % 1_000,
        )
    }

    /**
     * The OpenSubtitles hash of a file served over HTTP: its size plus the 64-bit little-endian sums
     * of its first and last 64 KB. Two small range requests; null for playlists, servers without
     * range support, or anything that takes longer than a few seconds.
     */
    suspend fun movieHash(url: String, headers: Map<String, String>?): Pair<String, Long>? = withContext(Dispatchers.IO) {
        if (!url.startsWith("http", true)) return@withContext null
        val path = url.substringBefore('?').lowercase(Locale.ROOT)
        if (path.endsWith(".m3u8") || path.endsWith(".mpd") || "/hls/" in path) return@withContext null
        withTimeoutOrNull(HASH_TIMEOUT_MS) {
            runCatching {
                val (head, size) = range(url, headers, 0, CHUNK - 1) ?: return@runCatching null
                if (size < CHUNK * 2) return@runCatching null
                val (tail, _) = range(url, headers, size - CHUNK, size - 1) ?: return@runCatching null
                compute(head, tail, size) to size
            }.getOrNull()
        }
    }

    private fun range(url: String, headers: Map<String, String>?, from: Long, to: Long): Pair<ByteArray, Long>? {
        val request = Request.Builder().url(url).apply {
            headers?.forEach { (k, v) -> header(k, v) }
            header("Range", "bytes=$from-$to")
        }.build()
        NetworkClient.default.newCall(request).execute().use { response ->
            if (response.code != 206) return null
            val total = response.header("Content-Range")?.substringAfterLast('/')?.toLongOrNull() ?: return null
            val bytes = response.body?.byteStream()?.use { input ->
                val buffer = ByteArray(CHUNK.toInt())
                var read = 0
                while (read < buffer.size) {
                    val n = input.read(buffer, read, buffer.size - read)
                    if (n < 0) break
                    read += n
                }
                if (read == buffer.size) buffer else null
            } ?: return null
            return bytes to total
        }
    }

    fun compute(head: ByteArray, tail: ByteArray, size: Long): String {
        var hash = size
        for (chunk in listOf(head, tail)) {
            var i = 0
            while (i + 8 <= chunk.size) {
                var word = 0L
                for (b in 7 downTo 0) word = (word shl 8) or (chunk[i + b].toLong() and 0xff)
                hash += word
                i += 8
            }
        }
        return String.format(Locale.ROOT, "%016x", hash)
    }

    private const val CHUNK = 65_536L
    private const val HASH_TIMEOUT_MS = 8_000L
}
