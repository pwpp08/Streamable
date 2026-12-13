package com.streamflixreborn.streamflix.fragments.player.engine

import android.net.Uri
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Some MKV files (many HdHub releases) keep their seek index (Cues) at the end and the header's
 * SeekHead only points to a second SeekHead there. The player doesn't follow that second step, so
 * the file can't be skipped through and every seek starts again from 0:00.
 *
 * Two small range requests find where the index is; the header's pointer is then rewritten in the
 * bytes as they are read (same length, so nothing else moves) to point at the index directly.
 */
object MkvSeekFix {
    private const val TAG = "MkvSeekFix"
    private const val HEAD_BYTES = 65_536
    private const val TAIL_BYTES = 4_096

    private const val EBML = 0x1A45DFA3L
    private const val SEGMENT = 0x18538067L
    private const val SEEK_HEAD = 0x114D9B74L
    private const val SEEK = 0x4DBBL
    private const val SEEK_ID = 0x53ABL
    private const val SEEK_POSITION = 0x53ACL
    private const val CUES = 0x1C53BB6BL
    private const val CLUSTER = 0x1F43B675L

    /** Bytes to put at [offset] (file position) instead of what the file has there. */
    class Patch(val edits: List<Pair<Long, ByteArray>>) {
        fun apply(position: Long, buffer: ByteArray, offset: Int, length: Int) {
            for ((at, bytes) in edits) {
                for (i in bytes.indices) {
                    val p = at + i - position
                    if (p in 0 until length) buffer[offset + p.toInt()] = bytes[i]
                }
            }
        }
    }

    /** What the header says: the Seek entry pointing to the second SeekHead. */
    class Plan(
        val segmentStart: Long,
        val tailSeekHeadAt: Long,
        val idAt: Long,
        val positionAt: Long,
        val positionLength: Int,
    )

    private class Element(val id: Long, val size: Long, val dataAt: Int)

    private fun vint(b: ByteArray, i: Int, keepMarker: Boolean): Pair<Long, Int>? {
        if (i >= b.size) return null
        val first = b[i].toInt() and 0xff
        if (first == 0) return null
        var length = 1
        var mask = 0x80
        while (first and mask == 0) {
            mask = mask shr 1
            length++
        }
        if (length > 8 || i + length > b.size) return null
        var value = (if (keepMarker) first else first and (mask - 1)).toLong()
        for (k in 1 until length) value = (value shl 8) or (b[i + k].toLong() and 0xff)
        return value to length
    }

    private fun element(b: ByteArray, i: Int): Element? {
        val (id, idLength) = vint(b, i, keepMarker = true) ?: return null
        val (size, sizeLength) = vint(b, i + idLength, keepMarker = false) ?: return null
        return Element(id, size, i + idLength + sizeLength)
    }

    private fun uint(b: ByteArray, at: Int, length: Int): Long {
        var v = 0L
        for (k in 0 until length) v = (v shl 8) or (b[at + k].toLong() and 0xff)
        return v
    }

    /** Seek entries of a SeekHead whose data starts at [start]: (id, id offset, position, position offset, position length). */
    private fun seekEntries(b: ByteArray, start: Int, size: Long): List<LongArray> {
        val out = ArrayList<LongArray>()
        var i = start
        val end = (start + size).coerceAtMost(b.size.toLong()).toInt()
        while (i < end) {
            val seek = element(b, i) ?: break
            if (seek.id == SEEK) {
                var j = seek.dataAt
                val seekEnd = (seek.dataAt + seek.size).toInt().coerceAtMost(end)
                var id = -1L; var idAt = -1L; var pos = -1L; var posAt = -1L; var posLen = 0L
                while (j < seekEnd) {
                    val child = element(b, j) ?: break
                    if (child.dataAt + child.size > b.size) break
                    when (child.id) {
                        SEEK_ID -> { id = uint(b, child.dataAt, child.size.toInt()); idAt = child.dataAt.toLong() }
                        SEEK_POSITION -> { pos = uint(b, child.dataAt, child.size.toInt()); posAt = child.dataAt.toLong(); posLen = child.size }
                    }
                    j = (child.dataAt + child.size).toInt()
                }
                if (id >= 0 && pos >= 0) out += longArrayOf(id, idAt, pos, posAt, posLen)
            }
            i = (seek.dataAt + seek.size).toInt()
        }
        return out
    }

    /** Null when the header already points at the index (or isn't this layout). */
    fun plan(head: ByteArray): Plan? {
        val ebml = element(head, 0)?.takeIf { it.id == EBML } ?: return null
        val segment = element(head, (ebml.dataAt + ebml.size).toInt())?.takeIf { it.id == SEGMENT } ?: return null
        var i = segment.dataAt
        while (i < head.size) {
            val e = element(head, i) ?: return null
            if (e.id == CLUSTER || e.id == CUES) return null
            if (e.id == SEEK_HEAD) {
                val entries = seekEntries(head, e.dataAt, e.size)
                if (entries.any { it[0] == CUES }) return null
                val next = entries.firstOrNull { it[0] == SEEK_HEAD && it[4] in 1..8 } ?: return null
                if (next[1] < 0) return null
                return Plan(
                    segmentStart = segment.dataAt.toLong(),
                    tailSeekHeadAt = segment.dataAt + next[2],
                    idAt = next[1],
                    positionAt = next[3],
                    positionLength = next[4].toInt(),
                )
            }
            i = (e.dataAt + e.size).toInt()
        }
        return null
    }

    /** [tail]: the bytes from [Plan.tailSeekHeadAt]. */
    fun patch(plan: Plan, tail: ByteArray): Patch? {
        val e = element(tail, 0)?.takeIf { it.id == SEEK_HEAD } ?: return null
        val cues = seekEntries(tail, e.dataAt, e.size).firstOrNull { it[0] == CUES } ?: return null
        val position = cues[2]
        if (plan.positionLength < 8 && position >= (1L shl (8 * plan.positionLength))) return null
        val positionBytes = ByteArray(plan.positionLength) { k -> (position shr (8 * (plan.positionLength - 1 - k))).toByte() }
        val idBytes = byteArrayOf(0x1C, 0x53, 0xBB.toByte(), 0x6B)
        return Patch(listOf(plan.idAt to idBytes, plan.positionAt to positionBytes))
    }

    private val found = ConcurrentHashMap<String, Patch>()
    private val checked: MutableSet<String> = ConcurrentHashMap.newKeySet()

    private fun range(client: OkHttpClient, url: String, headers: Map<String, String>, from: Long, length: Int): ByteArray? {
        val request = Request.Builder().url(url).apply {
            headers.forEach { (k, v) -> header(k, v) }
            header("Range", "bytes=$from-${from + length - 1}")
        }.build()
        return client.newCall(request).execute().use { r ->
            if (r.code != 206) return null
            val bytes = r.body?.byteStream()?.use { input ->
                val buffer = ByteArray(length)
                var read = 0
                while (read < length) {
                    val n = input.read(buffer, read, length - read)
                    if (n < 0) break
                    read += n
                }
                buffer.copyOf(read)
            }
            bytes
        }
    }

    /** Blocking (the player's loader thread); looked up once per link. */
    fun patchFor(client: OkHttpClient, url: String, headers: Map<String, String>): Patch? {
        found[url]?.let { return it }
        if (!checked.add(url)) return null
        return runCatching {
            val quick = client.newBuilder().callTimeout(6, TimeUnit.SECONDS).build()
            val head = range(quick, url, headers, 0, HEAD_BYTES) ?: return null
            val plan = plan(head) ?: return null
            val tail = range(quick, url, headers, plan.tailSeekHeadAt, TAIL_BYTES) ?: return null
            patch(plan, tail)?.also {
                found[url] = it
                Log.i(TAG, "seek index is at the end of the file; pointing the player to it")
            }
        }.onFailure { Log.w(TAG, "could not check the file (${it.javaClass.simpleName})") }.getOrNull()
    }
}

/** Applies [MkvSeekFix] to the bytes of the main video file. */
@OptIn(UnstableApi::class)
class MkvSeekFixDataSource(
    private val upstream: DataSource,
    private val client: OkHttpClient,
    private val mainFile: () -> String?,
    private val headers: () -> Map<String, String>,
) : DataSource {
    private var patch: MkvSeekFix.Patch? = null
    private var position = 0L

    override fun addTransferListener(transferListener: TransferListener) = upstream.addTransferListener(transferListener)

    override fun open(dataSpec: DataSpec): Long {
        val url = dataSpec.uri.toString()
        patch = if (url.startsWith("http", true) && url == mainFile()) MkvSeekFix.patchFor(client, url, headers()) else null
        position = dataSpec.position
        return upstream.open(dataSpec)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val n = upstream.read(buffer, offset, length)
        if (n > 0) {
            patch?.apply(position, buffer, offset, n)
            position += n
        }
        return n
    }

    override fun getUri(): Uri? = upstream.uri

    override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders

    override fun close() = upstream.close()
}
