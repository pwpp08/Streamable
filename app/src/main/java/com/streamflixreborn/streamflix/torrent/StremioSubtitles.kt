package com.streamflixreborn.streamflix.torrent

import android.util.Log
import com.google.gson.JsonParser
import com.streamflixreborn.streamflix.models.Video
import com.streamflixreborn.streamflix.utils.LanguageMatcher
import com.streamflixreborn.streamflix.utils.NetworkClient
import com.streamflixreborn.streamflix.utils.UserPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Request
import java.util.Locale

/**
 * Subtitles from Stremio subtitle addons: Stremio's own OpenSubtitles addon is built in, and the viewer can paste
 * more links (Settings > Sources). The answers are turned into ordinary sideloaded subtitles, so they are in the
 * player's subtitle menu from the first frame, with no search step. Links may carry the viewer's settings, so
 * they are never logged.
 */
object StremioSubtitles {
    private const val TAG = "StremioSubtitles"
    const val BUILTIN = "https://opensubtitles-v3.strem.io"
    private const val TIMEOUT_MS = 4_000L
    private const val PER_LANGUAGE = 4
    private const val MAX_TOTAL = 60

    /** The links the viewer pasted, one per line. */
    fun pasted(text: String = UserPreferences.subtitleAddons): List<String> =
        text.lines().mapNotNull(StremioAddons::normalize).distinct()

    suspend fun fetch(type: Video.Type): List<Video.Subtitle> = coroutineScope {
        val imdb = TorrentImdb.resolve(type) ?: return@coroutineScope emptyList()
        val path = when (type) {
            is Video.Type.Movie -> "movie/$imdb"
            is Video.Type.Episode -> "series/$imdb:${type.season.number}:${type.number}"
        }
        val bases = (listOf(BUILTIN) + pasted()).distinct()
        val client = NetworkClient.default
        val perAddon = bases.map { base ->
            async(Dispatchers.IO) {
                val name = if (base == BUILTIN) "OpenSubtitles" else runCatching { StremioAddons.nameOf(base) }.getOrDefault("Addon")
                val items = withTimeoutOrNull(TIMEOUT_MS) {
                    runCatching {
                        client.newCall(Request.Builder().url("$base/subtitles/$path.json").build()).execute().use { r ->
                            if (r.isSuccessful) parse(r.body?.string().orEmpty()) else emptyList()
                        }
                    }.onFailure { Log.w(TAG, "a subtitle addon did not answer (${it.javaClass.simpleName})") }.getOrNull()
                }.orEmpty()
                name to items
            }
        }.awaitAll()
        // The viewer's own addons first, then the built-in one.
        val ordered = perAddon.drop(1) + perAddon.take(1)
        val seen = HashSet<String>()
        val perLanguage = HashMap<String, Int>()
        val out = ArrayList<Video.Subtitle>()
        for ((name, items) in ordered) {
            for ((lang, url) in items) {
                if (!seen.add(url)) continue
                val key = lang.lowercase()
                if ((perLanguage.merge(key, 1, Int::plus) ?: 1) > PER_LANGUAGE) continue
                out += Video.Subtitle(label = labelFor(lang, name, perLanguage[key] ?: 1), file = url)
                if (out.size >= MAX_TOTAL) return@coroutineScope out
            }
        }
        Log.d(TAG, "${out.size} subtitles from ${bases.size} addons")
        out
    }

    /** (language code, link) pairs of a subtitles answer. */
    internal fun parse(json: String): List<Pair<String, String>> {
        val array = runCatching { JsonParser.parseString(json).asJsonObject.getAsJsonArray("subtitles") }.getOrNull() ?: return emptyList()
        return array.mapNotNull { e ->
            val o = e.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
            val url = o.get("url")?.takeIf { it.isJsonPrimitive }?.asString?.takeIf { it.startsWith("http", true) } ?: return@mapNotNull null
            val lang = o.get("lang")?.takeIf { it.isJsonPrimitive }?.asString ?: "und"
            lang to url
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
