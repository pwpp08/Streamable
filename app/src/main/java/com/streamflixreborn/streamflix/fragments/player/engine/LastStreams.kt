package com.streamflixreborn.streamflix.fragments.player.engine

import android.content.Context
import com.streamflixreborn.streamflix.models.Video
import com.streamflixreborn.streamflix.providers.Provider
import org.json.JSONObject

/**
 * The exact stream each film / episode played last time, so resuming starts it straight away
 * (Stremio-style) instead of asking every addon first. Stored only on this device: addon links can
 * carry the viewer's addon configuration, so they are never logged or synced.
 */
object LastStreams {
    private const val PREFS = "player_last_streams"
    private const val KEY_MAP = "map"
    private const val MAX_ENTRIES = 300

    fun key(provider: Provider?, videoType: Video.Type): String? {
        val providerName = provider?.name ?: return null
        return when (videoType) {
            is Video.Type.Movie -> "$providerName|movie:${videoType.id}"
            is Video.Type.Episode -> "$providerName|episode:${videoType.id}"
        }
    }

    fun get(context: Context, key: String?): Video.Server? = saved(context, key)?.server

    /** A saved stream and whether the viewer picked it by hand (rather than the app falling back to it). */
    class Saved(val server: Video.Server, val byHand: Boolean)

    fun saved(context: Context, key: String?): Saved? {
        key ?: return null
        val entry = read(context).optJSONObject(key) ?: return null
        val server = fromJson(entry) ?: return null
        return Saved(server, entry.optBoolean("hand", false))
    }

    @Synchronized
    fun put(context: Context, key: String?, server: Video.Server, video: Video?, byHand: Boolean = false) {
        key ?: return
        val map = read(context)
        map.remove(key)
        map.put(key, toJson(server, video).put("at", System.currentTimeMillis()).put("hand", byHand))
        if (map.length() > MAX_ENTRIES) {
            val oldest = map.keys().asSequence().toList()
                .sortedBy { map.optJSONObject(it)?.optLong("at") ?: 0L }
            oldest.take(map.length() - MAX_ENTRIES).forEach { map.remove(it) }
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_MAP, map.toString()).apply()
    }

    @Synchronized
    fun forget(context: Context, key: String?) {
        key ?: return
        val map = read(context)
        if (map.remove(key) == null) return
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_MAP, map.toString()).apply()
    }

    internal fun toJson(server: Video.Server, video: Video?): JSONObject = JSONObject()
        .put("id", server.id)
        .put("name", server.name)
        .put("src", server.src)
        .apply {
            // Only addon streams carry their link; torrents (src) and provider servers (id) resolve again.
            if (video != null && server.id.startsWith("addon:")) {
                put("source", video.source)
                video.type?.let { put("type", it) }
                video.headers?.takeIf { it.isNotEmpty() }?.let { put("headers", JSONObject(it as Map<*, *>)) }
            }
        }

    internal fun fromJson(entry: JSONObject): Video.Server? {
        val id = entry.optString("id").takeIf { it.isNotEmpty() } ?: return null
        val server = Video.Server(id = id, name = entry.optString("name"), src = entry.optString("src"))
        val source = entry.optString("source")
        if (source.isNotEmpty()) {
            val headers = entry.optJSONObject("headers")?.let { h ->
                h.keys().asSequence().associateWith { h.optString(it) }
            }
            server.video = Video(source = source, headers = headers, type = entry.optString("type").ifEmpty { null })
        }
        return server
    }

    private fun read(context: Context): JSONObject {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_MAP, null) ?: return JSONObject()
        return runCatching { JSONObject(raw) }.getOrDefault(JSONObject())
    }
}
