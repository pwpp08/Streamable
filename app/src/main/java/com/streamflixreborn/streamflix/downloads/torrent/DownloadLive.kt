package com.streamflixreborn.streamflix.downloads.torrent

import android.content.Context
import android.media.MediaExtractor
import android.text.format.Formatter
import android.util.Log
import com.streamflixreborn.streamflix.R
import java.io.File

/** The live line of a running torrent download, and the check that a finished file really is a video. */
object DownloadLive {
    private const val TAG = "DownloadLive"

    /** "↓ 3.2 MB/s · 14 peers of 212 · 120 seeders · 6 min left" */
    fun line(
        context: Context,
        bytesPerSecond: Long,
        connected: Int,
        known: Int,
        seeders: Int,
        remainingBytes: Long,
    ): String = buildList {
        add(context.getString(R.string.download_live_speed, Formatter.formatShortFileSize(context, bytesPerSecond.coerceAtLeast(0))))
        add(
            if (known > connected) context.getString(R.string.download_live_peers_of, connected, known)
            else context.getString(R.string.download_live_peers, connected),
        )
        if (seeders > 0) add(context.getString(R.string.download_live_seeders, seeders))
        if (bytesPerSecond > 0 && remainingBytes > 0) add(eta(context, remainingBytes / bytesPerSecond))
    }.joinToString(" · ")

    /** "Finding the file list… 0:42" while the torrent's metadata is fetched. */
    fun searching(context: Context, elapsedS: Long): String =
        context.getString(R.string.download_live_metadata, "%d:%02d".format(elapsedS / 60, elapsedS % 60))

    private fun eta(context: Context, seconds: Long): String = when {
        seconds < 60 -> context.getString(R.string.download_live_eta_s, seconds)
        seconds < 3600 -> context.getString(R.string.download_live_eta_m, (seconds + 59) / 60)
        else -> context.getString(R.string.download_live_eta_h, seconds / 3600, (seconds % 3600) / 60)
    }

    /**
     * True when Android can read [file] as a video (container parses, a video track is there).
     * Formats Android's extractor does not know (AVI…) are not judged: true.
     */
    fun looksPlayable(file: File): Boolean {
        val ext = file.extension.lowercase()
        if (ext !in setOf("mkv", "mp4", "m4v", "webm", "mov")) return true
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(file.absolutePath)
            val mimes = (0 until extractor.trackCount).map { extractor.getTrackFormat(it).getString(android.media.MediaFormat.KEY_MIME).orEmpty() }
            Log.i(TAG, "${file.name}: ${file.length()} bytes, tracks $mimes")
            mimes.any { it.startsWith("video/") }
        } catch (e: Exception) {
            Log.w(TAG, "${file.name} (${file.length()} bytes) is not readable: ${e.message}")
            false
        } finally {
            extractor.release()
        }
    }
}
