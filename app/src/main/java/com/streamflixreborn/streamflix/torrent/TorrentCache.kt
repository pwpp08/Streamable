package com.streamflixreborn.streamflix.torrent

import android.util.Log
import com.streamflixreborn.streamflix.utils.NetworkClient
import okhttp3.Request
import org.libtorrent4j.TorrentInfo
import java.util.concurrent.TimeUnit

/**
 * Public torrent caches keep .torrent files by info hash. One HTTPS request there usually beats
 * asking peers for the file list (which can take minutes for older or quieter torrents).
 */
object TorrentCache {
    private const val TAG = "TorrentCache"
    private val URLS = listOf(
        "https://itorrents.net/torrent/{hash}.torrent",
        "https://itorrents.org/torrent/{hash}.torrent",
    )
    private val HEX40 = Regex("[0-9A-F]{40}")

    /** The .torrent file for [infoHash], checked to really be that torrent, or null. */
    fun fetch(infoHash: String, timeoutMs: Long): ByteArray? {
        val hash = infoHash.uppercase()
        if (!HEX40.matches(hash)) return null
        val client = NetworkClient.default.newBuilder().callTimeout(timeoutMs, TimeUnit.MILLISECONDS).build()
        val deadline = System.currentTimeMillis() + timeoutMs
        for (url in URLS) {
            if (System.currentTimeMillis() >= deadline) break
            val bytes = runCatching {
                client.newCall(Request.Builder().url(url.replace("{hash}", hash)).build()).execute().use { r ->
                    if (r.isSuccessful) r.body?.bytes() else null
                }
            }.onFailure { Log.w(TAG, "cache: ${it.message}") }.getOrNull() ?: continue
            if (bytes.size > 64 && bytes[0] == 'd'.code.toByte() && matches(bytes, hash)) return bytes
        }
        return null
    }

    private fun matches(bytes: ByteArray, hash: String): Boolean = runCatching {
        TorrentInfo.bdecode(bytes).infoHash().toHex().equals(hash, ignoreCase = true)
    }.getOrDefault(false)
}
