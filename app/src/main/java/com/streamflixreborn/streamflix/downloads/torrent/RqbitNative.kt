package com.streamflixreborn.streamflix.downloads.torrent

import android.util.Log
import org.json.JSONObject
import java.io.File

/**
 * librqbit (the Rust engine Maglev uses), through our own small JNI bridge in `native/sf-torrent`.
 * Every native call answers a JSON object; [call] turns `"ok":false` into an exception.
 * When the library is missing (a build without it), [available] is false and downloads use libtorrent.
 */
object RqbitNative {
    private const val TAG = "RqbitNative"

    val available: Boolean by lazy {
        runCatching { System.loadLibrary("sftorrent") }
            .onFailure { Log.w(TAG, "librqbit engine not in this build: ${it.message}") }
            .isSuccess
    }

    @Volatile private var started = false

    data class FileEntry(val index: Int, val path: String, val length: Long)

    data class Stats(
        val state: String,
        val doneBytes: Long,
        val totalBytes: Long,
        val finished: Boolean,
        val error: String?,
        val peers: Int,
        val mbps: Double,
        /** Peers known (trackers/DHT) but not connected yet. */
        val peersSeen: Int = 0,
        val peersConnecting: Int = 0,
        /** Bytes downloaded per file of the torrent, in torrent order. */
        val fileProgress: List<Long> = emptyList(),
    )

    @Synchronized
    fun ensureStarted(dir: File) {
        if (started) return
        call(start(dir.absolutePath))
        started = true
    }

    /** Fetches the metadata of [magnet], saves the .torrent to [meta] and returns its files. */
    fun listFiles(magnet: String, meta: File, timeoutS: Int): List<FileEntry> {
        val answer = call(list(magnet, meta.absolutePath, timeoutS))
        return parseFiles(answer.toString())
    }

    fun addFile(meta: File, outDir: File, fileIdx: Int, trackers: List<String>): Long =
        call(add(meta.absolutePath, outDir.absolutePath, fileIdx, trackers.joinToString("\n"))).getLong("id")

    fun statsOf(id: Long): Stats = parseStats(call(stats(id)).getJSONObject("stats"))

    fun pauseTorrent(id: Long) { call(pause(id)) }
    fun unpauseTorrent(id: Long) { call(unpause(id)) }
    fun removeTorrent(id: Long, deleteFiles: Boolean) { runCatching { call(remove(id, deleteFiles)) } }

    internal fun parseFiles(json: String): List<FileEntry> {
        val files = JSONObject(json).getJSONArray("files")
        return (0 until files.length()).map { i ->
            val f = files.getJSONObject(i)
            FileEntry(i, f.getString("path"), f.getLong("len"))
        }
    }

    internal fun parseStats(s: JSONObject): Stats {
        val live = s.optJSONObject("live")
        val peerStats = live?.optJSONObject("snapshot")?.optJSONObject("peer_stats")
        val peers = peerStats?.optInt("live", 0) ?: 0
        val progress = s.optJSONArray("file_progress")
        val mbps = live?.optJSONObject("download_speed")?.optDouble("mbps", 0.0) ?: 0.0
        return Stats(
            state = s.optString("state"),
            doneBytes = s.optLong("progress_bytes"),
            totalBytes = s.optLong("total_bytes"),
            finished = s.optBoolean("finished"),
            error = s.optString("error").takeIf { it.isNotEmpty() && it != "null" },
            peers = peers,
            mbps = if (mbps.isNaN()) 0.0 else mbps,
            peersSeen = peerStats?.optInt("seen", 0) ?: 0,
            peersConnecting = peerStats?.optInt("connecting", 0) ?: 0,
            fileProgress = progress?.let { a -> (0 until a.length()).map { a.optLong(it) } }.orEmpty(),
        )
    }

    private fun call(raw: String?): JSONObject {
        val json = JSONObject(raw ?: error("no answer from the download engine"))
        if (!json.optBoolean("ok")) error(json.optString("error").ifEmpty { "download engine error" })
        return json
    }

    private external fun start(dir: String): String?
    private external fun list(magnet: String, metaPath: String, timeoutS: Int): String?
    private external fun add(metaPath: String, outDir: String, fileIdx: Int, trackers: String): String?
    private external fun stats(id: Long): String?
    private external fun pause(id: Long): String?
    private external fun unpause(id: Long): String?
    private external fun remove(id: Long, deleteFiles: Boolean): String?
}
