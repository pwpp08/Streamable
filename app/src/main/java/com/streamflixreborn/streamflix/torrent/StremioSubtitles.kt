package com.streamflixreborn.streamflix.torrent

import android.net.Uri
import android.util.Log
import androidx.core.net.toUri
import com.google.gson.JsonParser
import com.streamflixreborn.streamflix.fragments.player.engine.SubtitleFileParser
import com.streamflixreborn.streamflix.fragments.player.engine.SubtitleMatch
import com.streamflixreborn.streamflix.models.Video
import com.streamflixreborn.streamflix.utils.LanguageMatcher
import com.streamflixreborn.streamflix.utils.NetworkClient
import com.streamflixreborn.streamflix.utils.UserPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Request
import java.io.ByteArrayInputStream
import java.io.File
import java.net.URLEncoder
import java.nio.charset.Charset
import java.util.Locale
import java.util.zip.GZIPInputStream

/**
 * Subtitles from Stremio subtitle addons: Stremio's own OpenSubtitles addon is built in, and the viewer can paste
 * more links (Settings > Sources). Tracks are kept in the player's subtitle catalog and downloaded on demand rather
 * than stuffed into ExoPlayer's MediaItem, so playback starts immediately even with hundreds of subtitles.
 * Links may carry the viewer's settings, so they are never logged.
 */
object StremioSubtitles {
    private const val TAG = "StremioSubtitles"
    const val BUILTIN = "https://opensubtitles-v3.strem.io"
    private const val TIMEOUT_MS = 6_000L
    private const val PER_LANGUAGE = 150
    private const val MAX_TOTAL = 600

    data class Track(
        val id: String,
        val lang: String,
        val iso1: String?,
        val url: String,
        val addon: String,
        val label: String,
        val hashMatched: Boolean = false,
        val releaseName: String? = null,
    )

    internal data class RawItem(
        val id: String,
        val lang: String,
        val url: String,
        val releaseName: String? = null,
    )

    /** The links the viewer pasted, one per line. */
    fun pasted(text: String = UserPreferences.subtitleAddons): List<String> =
        text.lines().mapNotNull(StremioAddons::normalize).distinct()

    /** Builds the Stremio subtitle URL, with optional hash/size/filename extra params. */
    internal fun buildUrl(
        base: String,
        path: String,
        videoHash: String? = null,
        videoSize: Long? = null,
        filename: String? = null,
    ): String {
        val extras = buildList {
            videoHash?.takeIf { it.isNotBlank() }?.let { add("videoHash=${encode(it)}") }
            videoSize?.takeIf { it > 0L }?.let { add("videoSize=$it") }
            filename?.takeIf { it.isNotBlank() }?.let { add("filename=${encode(it)}") }
        }
        return if (extras.isEmpty()) {
            "$base/subtitles/$path.json"
        } else {
            "$base/subtitles/$path/${extras.joinToString("&")}.json"
        }
    }

    private fun encode(value: String): String =
        URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    suspend fun fetchTracks(
        type: Video.Type,
        videoHash: String? = null,
        videoSize: Long? = null,
        filename: String? = null,
    ): List<Track> = coroutineScope {
        val imdb = TorrentImdb.resolve(type) ?: return@coroutineScope emptyList()
        val path = when (type) {
            is Video.Type.Movie -> "movie/$imdb"
            is Video.Type.Episode -> "series/$imdb:${type.season.number}:${type.number}"
        }
        val hasExtra = !videoHash.isNullOrBlank() || (videoSize != null && videoSize > 0L) || !filename.isNullOrBlank()
        val bases = (listOf(BUILTIN) + pasted()).distinct()
        val client = NetworkClient.default
        val perAddon = bases.map { base ->
            async(Dispatchers.IO) {
                val name = if (base == BUILTIN) "OpenSubtitles" else runCatching { StremioAddons.nameOf(base) }.getOrDefault("Addon")
                val result = withTimeoutOrNull(TIMEOUT_MS) {
                    var usedHash = false
                    var items = if (hasExtra) {
                        val extraUrl = buildUrl(base, path, videoHash, videoSize, filename)
                        val fetched = fetchRaw(client, extraUrl)
                        if (fetched.isNotEmpty() && !videoHash.isNullOrBlank()) usedHash = true
                        fetched
                    } else {
                        emptyList()
                    }
                    if (items.isEmpty()) {
                        items = fetchRaw(client, buildUrl(base, path))
                        usedHash = false
                    }
                    items to usedHash
                }
                Triple(name, result?.first.orEmpty(), result?.second == true)
            }
        }.awaitAll()

        // The viewer's own addons first, then the built-in one.
        val ordered = perAddon.drop(1) + perAddon.take(1)
        val seen = HashSet<String>()
        val perLanguage = HashMap<String, Int>()
        val out = ArrayList<Track>()
        for ((name, items, usedHash) in ordered) {
            for (item in items) {
                if (!seen.add(item.url)) continue
                val key = item.lang.lowercase(Locale.ROOT)
                val number = perLanguage.merge(key, 1, Int::plus) ?: 1
                if (number > PER_LANGUAGE) continue
                val iso1 = LanguageMatcher.normalize(item.lang)
                val label = labelFor(item.lang, name, number)
                val id = "stremio:${item.id.ifBlank { item.url.hashCode().toString() }}"
                out += Track(
                    id = id,
                    lang = item.lang,
                    iso1 = iso1,
                    url = item.url,
                    addon = name,
                    label = label,
                    hashMatched = usedHash,
                    releaseName = item.releaseName,
                )
                if (out.size >= MAX_TOTAL) return@coroutineScope out
            }
        }
        Log.d(TAG, "${out.size} subtitle tracks from ${bases.size} addons (hash=$hasExtra)")
        out
    }

    private fun fetchRaw(client: okhttp3.OkHttpClient, url: String): List<RawItem> =
        runCatching {
            client.newCall(Request.Builder().url(url).build()).execute().use { r ->
                if (r.isSuccessful) parseItems(r.body?.string().orEmpty()) else emptyList()
            }
        }.onFailure { Log.w(TAG, "a subtitle addon did not answer (${it.javaClass.simpleName})") }
            .getOrDefault(emptyList())

    suspend fun fetch(type: Video.Type): List<Video.Subtitle> =
        fetchTracks(type).map { Video.Subtitle(label = it.label, file = it.url) }

    /**
     * Downloads a subtitle file on demand via OkHttp, decompresses gzip if needed, decodes UTF-8 or
     * legacy encodings to UTF-8, and optionally rescales SRT timestamps for PAL speed-up.
     */
    suspend fun download(
        url: String,
        fileNameHint: String = "subtitle.srt",
        fpsRatio: Double? = null,
    ): Uri = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(url).build()
        val rawBytes = NetworkClient.default.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IllegalStateException("HTTP ${response.code}")
            val bytes = response.body?.bytes() ?: throw IllegalStateException("Empty subtitle response")
            val isGzip = response.header("Content-Encoding").equals("gzip", ignoreCase = true) ||
                (bytes.size >= 2 && bytes[0] == 0x1F.toByte() && bytes[1] == 0x8B.toByte())
            if (isGzip) {
                runCatching {
                    GZIPInputStream(ByteArrayInputStream(bytes)).use { it.readBytes() }
                }.getOrDefault(bytes)
            } else {
                bytes
            }
        }
        val decoded = decodeSubtitleBytes(rawBytes)
        val ext = when {
            fileNameHint.endsWith(".vtt", ignoreCase = true) || decoded.trimStart().startsWith("WEBVTT", ignoreCase = true) -> "vtt"
            else -> "srt"
        }
        val content = if (fpsRatio != null && ext == "srt") {
            runCatching { SubtitleMatch.rescaleSrt(decoded, fpsRatio) }.getOrDefault(decoded)
        } else {
            decoded
        }
        val safeBase = fileNameHint
            .substringBeforeLast('.')
            .replace(Regex("[^A-Za-z0-9._-]+"), "_")
            .take(48)
            .ifBlank { "subtitle" }
        val file = File.createTempFile("stremio-$safeBase-", ".$ext")
        file.writeText(content, Charsets.UTF_8)
        file.toUri()
    }

    private fun decodeSubtitleBytes(bytes: ByteArray): String {
        val text = SubtitleFileParser.decode(bytes)
        if (text.isNotEmpty() && text.none { it == '\uFFFD' }) return text
        for (name in listOf("UTF-8", "Windows-1252", "Windows-1256", "Windows-1251", "ISO-8859-2")) {
            val candidate = runCatching { String(bytes, Charset.forName(name)) }.getOrNull() ?: continue
            if (candidate.none { it == '\uFFFD' }) return candidate
        }
        return text
    }

    /** (language code, link) pairs of a subtitles answer. */
    internal fun parse(json: String): List<Pair<String, String>> =
        parseItems(json).map { it.lang to it.url }

    internal fun parseItems(json: String): List<RawItem> {
        val array = runCatching { JsonParser.parseString(json).asJsonObject.getAsJsonArray("subtitles") }.getOrNull() ?: return emptyList()
        return array.mapNotNull { e ->
            val o = e.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
            val url = o.get("url")?.takeIf { it.isJsonPrimitive }?.asString?.takeIf { it.startsWith("http", true) } ?: return@mapNotNull null
            val lang = o.get("lang")?.takeIf { it.isJsonPrimitive }?.asString ?: "und"
            val id = o.get("id")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
            val releaseName = listOf("filename", "title", "label", "name")
                .firstNotNullOfOrNull { key -> o.get(key)?.takeIf { it.isJsonPrimitive }?.asString?.takeIf { it.isNotBlank() } }
            RawItem(id = id, lang = lang, url = url, releaseName = releaseName)
        }
    }

    /** Labels given to addon subtitles, so the player can tell them from the stream's own. */
    private val labels: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    fun isAddonLabel(label: String?): Boolean = label != null && label in labels

    private fun labelFor(lang: String, addon: String, number: Int): String {
        val iso1 = LanguageMatcher.normalize(lang)
        val language = iso1?.let { Locale(it).getDisplayLanguage(Locale.ENGLISH) }?.takeIf { it.isNotBlank() } ?: lang
        return ("$language ($addon)" + if (number > 1) " #$number" else "").also { labels += it }
    }
}
