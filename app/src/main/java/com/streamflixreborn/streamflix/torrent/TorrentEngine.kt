package com.streamflixreborn.streamflix.torrent

import android.util.Log
import com.streamflixreborn.streamflix.StreamFlixApp
import org.libtorrent4j.Priority
import org.libtorrent4j.SessionHandle
import org.libtorrent4j.SessionManager
import org.libtorrent4j.SessionParams
import org.libtorrent4j.SettingsPack
import org.libtorrent4j.Sha1Hash
import org.libtorrent4j.TorrentFlags
import org.libtorrent4j.TorrentHandle
import org.libtorrent4j.TorrentInfo
import org.libtorrent4j.swig.settings_pack
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InterruptedIOException
import java.io.RandomAccessFile
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * Not retried by the player's load policy (like a missing file), so playback fails over to the
 * next server straight away.
 */
class TorrentUnavailableException(message: String) : FileNotFoundException(message)

/**
 * Streams one file of one torrent at a time. The session starts lazily, downloads only a window
 * of pieces around the playback position (urgent ones with deadlines) and is torn down, files
 * deleted, shortly after the last reader closes. Memory is kept low for 1 GB devices: capped
 * connections and peer list, no UPnP/LSD, small upload rate, no seeding.
 */
object TorrentEngine {
    private const val TAG = "TorrentEngine"
    // Like Stremio's server: a torrent gets time to find its peers instead of being dropped after a few
    // seconds. The viewer sees the progress (peers, speed, buffered) and can try another stream.
    private const val METADATA_TIMEOUT_MS = 120_000L
    private const val CACHE_TIMEOUT_MS = 4_000L
    private const val STALL_TIMEOUT_MS = 180_000L
    private const val IDLE_STOP_MS = 30_000L
    private const val TAIL_BYTES = 3L shl 20
    private const val STATS_INTERVAL_MS = 4_000L
    private const val UPLOAD_LIMIT_BPS = 128 * 1024

    /** Phones get a full-strength session; a 1 GB projector keeps the light one. */
    private val strong: Boolean by lazy {
        runCatching {
            val am: android.app.ActivityManager = StreamFlixApp.instance.getSystemService(android.app.ActivityManager::class.java)
            val lowRam = am.isLowRamDevice
            !lowRam && am.memoryClass >= 192
        }.getOrDefault(false)
    }
    private val MAX_CONNECTIONS get() = if (strong) 200 else 45
    private val WINDOW_AHEAD_BYTES get() = if (strong) 120L shl 20 else 40L shl 20
    private val URGENT_BYTES get() = if (strong) 16L shl 20 else 8L shl 20

    /** What the player shows under its spinner while a torrent loads. */
    data class Progress(val findingPeers: Boolean, val seconds: Int, val peers: Int, val bytesPerSecond: Long, val bufferedPercent: Int)

    @Volatile private var opening: Pair<TorrentHandle, Long>? = null

    fun progress(): Progress? {
        opening?.let { (h, since) ->
            val st = runCatching { h.status() }.getOrNull()
            return Progress(true, ((System.currentTimeMillis() - since) / 1000).toInt(), st?.numPeers() ?: 0, st?.downloadRate()?.toLong() ?: 0L, 0)
        }
        val a = synchronized(lock) { active } ?: return null
        val st = a.status() ?: return null
        return Progress(false, 0, st.numPeers(), st.downloadRate().toLong(), a.bufferedPercent())
    }
    private val VIDEO_EXT = setOf("mkv", "mp4", "m4v", "avi", "mov", "webm", "ts")

    internal val DEFAULT_TRACKERS = listOf(
        "udp://tracker.opentrackr.org:1337/announce",
        "udp://open.tracker.cl:1337/announce",
        "udp://tracker.torrent.eu.org:451/announce",
        "udp://exodus.desync.com:6969/announce",
        "udp://open.stealth.si:80/announce",
        "udp://tracker.dler.org:6969/announce",
        "udp://tracker.openbittorrent.com:6969/announce",
        "udp://opentracker.i2p.rocks:6969/announce",
        "udp://tracker.internetwarriors.net:1337/announce",
        "udp://tracker.leechers-paradise.org:6969/announce",
        "udp://explodie.org:6969/announce",
        "udp://tracker.moeking.me:6969/announce",
        "udp://tracker.tiny-vps.com:6969/announce",
        "udp://9.rarbg.com:2810/announce",
        "http://tracker.openbittorrent.com:80/announce",
        "udp://tracker.cyberia.is:6969/announce",
    )

    private val lock = Any()
    private var session: SessionManager? = null
    private var active: Active? = null
    private var idleStop: ScheduledFuture<*>? = null
    private var statsTask: ScheduledFuture<*>? = null
    private val scheduler = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "torrent-scheduler").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
        }
    }

    private fun baseDir() = File(StreamFlixApp.instance.cacheDir, "torrent")

    /** Removes leftovers of a previous process (call at app start). */
    fun cleanStaleFiles() {
        runCatching { baseDir().deleteRecursively() }
    }

    /** Opens the chosen file of [spec]; blocks while the metadata is fetched. */
    @Throws(IOException::class)
    fun open(spec: TorrentSpec): Reader {
        synchronized(lock) {
            idleStop?.cancel(false)
            idleStop = null
            val current = active
            if (current != null && current.hash == spec.infoHash) {
                return current.newReader()
            }
            if (current != null) stopActive("switching torrent")
        }
        // Metadata fetch happens outside the lock so a cancelled open does not block others.
        val prepared = prepare(spec)
        synchronized(lock) {
            val existing = active
            if (existing != null && existing.hash == spec.infoHash) {
                prepared.discard()
                return existing.newReader()
            }
            if (existing != null) stopActive("replaced")
            active = prepared
            startStats()
            return prepared.newReader()
        }
    }

    /**
     * Fetches the metadata and waits for the first piece so a later [open] starts at once.
     * True when the swarm delivered data within [timeoutMs] after the metadata.
     */
    fun prewarm(spec: TorrentSpec, timeoutMs: Long = 25_000L): Boolean {
        val reader = try { open(spec) } catch (e: IOException) { return false }
        return try { reader.awaitStart(timeoutMs) } finally { reader.close() }
    }

    private fun ensureSession(): SessionManager = synchronized(lock) {
        session?.let { return it }
        val pack = SettingsPack().apply {
            connectionsLimit(MAX_CONNECTIONS)
            uploadRateLimit(UPLOAD_LIMIT_BPS)
            activeDownloads(1)
            activeSeeds(0)
            alertQueueSize(256)
            setEnableLsd(false)
            setBoolean(settings_pack.bool_types.enable_upnp.swigValue(), false)
            setBoolean(settings_pack.bool_types.enable_natpmp.swigValue(), false)
            if (strong) {
                setInteger(settings_pack.int_types.max_peerlist_size.swigValue(), 3000)
                setInteger(settings_pack.int_types.aio_threads.swigValue(), 4)
                setInteger(settings_pack.int_types.connection_speed.swigValue(), 40)
                setInteger(settings_pack.int_types.max_out_request_queue.swigValue(), 1500)
                setInteger(settings_pack.int_types.max_allowed_in_request_queue.swigValue(), 500)
                setInteger(settings_pack.int_types.unchoke_slots_limit.swigValue(), 8)
                setInteger(settings_pack.int_types.max_queued_disk_bytes.swigValue(), 16 shl 20)
            } else {
                setInteger(settings_pack.int_types.max_peerlist_size.swigValue(), 400)
                setInteger(settings_pack.int_types.aio_threads.swigValue(), 2)
                // Low-RAM / weak-CPU tuning: few half-open connects, short request queues, few upload slots.
                setInteger(settings_pack.int_types.connection_speed.swigValue(), 8)
                setInteger(settings_pack.int_types.max_out_request_queue.swigValue(), 60)
                setInteger(settings_pack.int_types.max_allowed_in_request_queue.swigValue(), 100)
                setInteger(settings_pack.int_types.unchoke_slots_limit.swigValue(), 4)
                setInteger(settings_pack.int_types.max_queued_disk_bytes.swigValue(), 2 shl 20)
            }
            setInteger(settings_pack.int_types.checking_mem_usage.swigValue(), 64)
            setInteger(settings_pack.int_types.send_buffer_watermark.swigValue(), 256 * 1024)
            setEnableDht(true)
            setDhtBootstrapNodes(
                "router.bittorrent.com:6881,router.utorrent.com:6881,dht.transmissionbt.com:6881,dht.libtorrent.org:25401",
            )
        }
        val sm = SessionManager(false)
        sm.start(SessionParams(pack))
        Log.i(TAG, "session started (connections<=$MAX_CONNECTIONS, upload<=${UPLOAD_LIMIT_BPS / 1024} KB/s)")
        session = sm
        sm
    }

    private fun prepare(spec: TorrentSpec): Active {
        val sm = ensureSession()
        val dir = File(baseDir(), spec.infoHash).apply { deleteRecursively(); mkdirs() }
        val magnet = buildString {
            append("magnet:?xt=urn:btih:").append(spec.infoHash)
            (spec.trackers + DEFAULT_TRACKERS).distinct().forEach {
                append("&tr=").append(java.net.URLEncoder.encode(it, "UTF-8"))
            }
        }
        val started = System.currentTimeMillis()
        Log.i(TAG, "adding ${spec.infoHash} (dht nodes=${sm.dhtNodes()})")
        // The magnet is added as the torrent itself: the peers that send the metadata stay connected and
        // send the film too, instead of being dropped and found again.
        val hash = Sha1Hash.parseHex(spec.infoHash)
        sm.find(hash)?.takeIf { it.isValid }?.let { old -> runCatching { sm.remove(old, SessionHandle.DELETE_FILES) } }
        // The file list from a public cache when it has it (a second, instead of waiting for peers to send it).
        val cached = TorrentCache.fetch(spec.infoHash, CACHE_TIMEOUT_MS)?.let { runCatching { TorrentInfo.bdecode(it) }.getOrNull() }
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException("torrent open interrupted")
        if (cached != null) {
            val idx = chooseFile(cached, spec.fileIdx)
            val priorities = Array(cached.numFiles()) { if (it == idx) Priority.DEFAULT else Priority.IGNORE }
            sm.download(cached, dir, null, priorities, null, TorrentFlags.SEQUENTIAL_DOWNLOAD)
            Log.i(TAG, "file list from the cache in ${System.currentTimeMillis() - started} ms")
        } else {
            sm.download(magnet, dir, TorrentFlags.SEQUENTIAL_DOWNLOAD)
        }
        val handle = waitForHandle(sm, hash) ?: throw TorrentUnavailableException("Torrent could not be added")
        if (cached != null) {
            (spec.trackers + DEFAULT_TRACKERS).distinct().forEach { url -> runCatching { handle.addTracker(org.libtorrent4j.AnnounceEntry(url)) } }
            runCatching { handle.forceReannounce() }
            runCatching { handle.forceDHTAnnounce() }
        }
        opening = handle to started
        try {
            while (!handle.status().hasMetadata()) {
                if (Thread.currentThread().isInterrupted) {
                    runCatching { sm.remove(handle, SessionHandle.DELETE_FILES) }
                    throw InterruptedIOException("torrent open interrupted")
                }
                if (System.currentTimeMillis() - started > METADATA_TIMEOUT_MS) {
                    Log.w(TAG, "no metadata after ${(System.currentTimeMillis() - started) / 1000}s, peers=${handle.status().numPeers()} dht nodes=${sm.dhtNodes()}")
                    runCatching { sm.remove(handle, SessionHandle.DELETE_FILES) }
                    scheduleIdleStopIfUnused()
                    throw TorrentUnavailableException("No peers found for this torrent")
                }
                try {
                    Thread.sleep(200)
                } catch (e: InterruptedException) {
                    runCatching { sm.remove(handle, SessionHandle.DELETE_FILES) }
                    throw InterruptedIOException("torrent open interrupted")
                }
            }
        } finally {
            opening = null
        }
        val info = handle.torrentFile() ?: throw TorrentUnavailableException("Torrent metadata unreadable")
        val fileIdx = chooseFile(info, spec.fileIdx)
        Log.i(
            TAG,
            "metadata in ${System.currentTimeMillis() - started} ms: '${info.name()}' ${info.numFiles()} files, " +
                "piece ${info.pieceLength() / 1024} KB, playing #$fileIdx ${info.files().filePath(fileIdx)} " +
                "(${info.files().fileSize(fileIdx) shr 20} MB)",
        )
        handle.prioritizeFiles(Array(info.numFiles()) { if (it == fileIdx) Priority.DEFAULT else Priority.IGNORE })
        return Active(spec.infoHash, handle, info, fileIdx, dir)
    }

    private fun waitForHandle(sm: SessionManager, hash: Sha1Hash): TorrentHandle? {
        repeat(50) {
            sm.find(hash)?.takeIf { it.isValid }?.let { return it }
            Thread.sleep(100)
        }
        return null
    }

    private fun chooseFile(info: TorrentInfo, requested: Int?): Int {
        if (requested != null && requested in 0 until info.numFiles()) return requested
        val fs = info.files()
        val videos = (0 until info.numFiles()).filter { VIDEO_EXT.contains(fs.filePath(it).substringAfterLast('.', "").lowercase()) }
        return (videos.ifEmpty { (0 until info.numFiles()).toList() }).maxByOrNull { fs.fileSize(it) } ?: 0
    }

    private fun scheduleIdleStopIfUnused() {
        synchronized(lock) {
            if (active != null) return
            idleStop?.cancel(false)
            idleStop = scheduler.schedule({ stopIfIdle() }, IDLE_STOP_MS, TimeUnit.MILLISECONDS)
        }
    }

    private fun stopIfIdle() {
        synchronized(lock) {
            val a = active
            if (a != null && a.readers > 0) return
            stopActive("idle")
            stopSession()
        }
    }

    /** Stops everything now and deletes the downloaded data. */
    fun shutdown() {
        synchronized(lock) {
            idleStop?.cancel(false)
            stopActive("shutdown")
            stopSession()
        }
    }

    private fun stopActive(reason: String) {
        val a = active ?: return
        active = null
        statsTask?.cancel(false)
        statsTask = null
        Log.i(TAG, "stopping ${a.hash} ($reason)")
        a.close(session)
    }

    private fun stopSession() {
        val sm = session ?: return
        session = null
        runCatching { sm.stop() }
        runCatching { baseDir().deleteRecursively() }
        Log.i(TAG, "session stopped, files removed")
    }

    private fun startStats() {
        statsTask?.cancel(false)
        statsTask = scheduler.scheduleWithFixedDelay({
            synchronized(lock) { active?.logStats() }
        }, STATS_INTERVAL_MS, STATS_INTERVAL_MS, TimeUnit.MILLISECONDS)
    }

    private fun readerClosed() {
        synchronized(lock) {
            val a = active ?: return
            if (a.readers > 0) return
            idleStop?.cancel(false)
            idleStop = scheduler.schedule({ stopIfIdle() }, IDLE_STOP_MS, TimeUnit.MILLISECONDS)
        }
    }

    /** One torrent file being streamed. Shared by readers; piece scheduling follows the latest read. */
    internal class Active(
        val hash: String,
        val handle: TorrentHandle,
        val info: TorrentInfo,
        val fileIdx: Int,
        val dir: File,
    ) {
        @Volatile var readers = 0
        private val fs = info.files()
        private val pieceLen = info.pieceLength()
        val fileOffset = fs.fileOffset(fileIdx)
        val fileSize = fs.fileSize(fileIdx)
        val file = File(dir, fs.filePath(fileIdx))
        private val firstPiece = (fileOffset / pieceLen).toInt()
        private val lastPiece = ((fileOffset + fileSize - 1) / pieceLen).toInt()
        private val aheadPieces = maxOf(8, (WINDOW_AHEAD_BYTES / pieceLen).toInt())
        private val urgentPieces = maxOf(3, (URGENT_BYTES / pieceLen).toInt())
        private val tailStart = maxOf(firstPiece, ((fileOffset + fileSize - TAIL_BYTES) / pieceLen).toInt())
        private var tailRequested = false
        private var winStart = -1
        private var winEnd = -2
        private var lastUrgentPiece = -1
        private var lastUrgentAt = 0L
        @Volatile var lastReadPos = 0L

        init {
            // Nothing downloads except what the player asks for.
            handle.prioritizePieces(Array(info.numPieces()) { Priority.IGNORE })
            // The head is needed before the first frame; the tail (mkv cues / mp4 moov) only after
            // the head arrived, so the first piece gets every peer's bandwidth.
            for (k in 0 until 2) {
                if (firstPiece + k <= lastPiece) {
                    handle.piecePriority(firstPiece + k, Priority.DEFAULT)
                    handle.setPieceDeadline(firstPiece + k, 300 * (k + 1))
                }
            }
            Log.i(TAG, "pieces ${info.numPieces()}, file pieces $firstPiece..$lastPiece, window ${aheadPieces} pieces")
        }

        fun newReader(): Reader {
            readers++
            return Reader(this)
        }

        fun pieceAt(position: Long): Int = ((fileOffset + position) / pieceLen).toInt()

        fun pieceEndPosition(piece: Int): Long = (piece + 1).toLong() * pieceLen - fileOffset

        /** Keep the download window and urgent deadlines around [piece]. */
        @Synchronized
        fun schedule(piece: Int, waiting: Boolean) {
            val desiredEnd = minOf(lastPiece, piece + aheadPieces)
            if (piece < winStart || piece > winEnd + 1) {
                // Seek: drop the old window and restart sequential download from here.
                for (p in maxOf(winStart, firstPiece)..winEnd) {
                    if (!handle.havePiece(p) && p < lastPiece - (TAIL_BYTES / pieceLen).toInt()) handle.piecePriority(p, Priority.IGNORE)
                }
                handle.clearPieceDeadlines()
                winStart = piece
                winEnd = piece - 1
                lastUrgentPiece = -1
                runCatching { handle.setSequentialRange(piece) }
            }
            if (desiredEnd > winEnd) {
                for (p in (winEnd + 1)..desiredEnd) if (!handle.havePiece(p)) handle.piecePriority(p, Priority.LOW)
                winEnd = desiredEnd
            }
            if (!tailRequested && handle.havePiece(firstPiece)) {
                tailRequested = true
                for (p in tailStart..lastPiece) {
                    handle.piecePriority(p, Priority.DEFAULT)
                    handle.setPieceDeadline(p, 1_500 + 300 * (p - tailStart))
                }
            }
            val now = System.currentTimeMillis()
            if (piece != lastUrgentPiece || (waiting && now - lastUrgentAt > 2_500)) {
                lastUrgentPiece = piece
                lastUrgentAt = now
                for (k in 0 until urgentPieces) {
                    val p = piece + k
                    if (p <= lastPiece && !handle.havePiece(p)) {
                        handle.piecePriority(p, Priority.DEFAULT)
                        handle.setPieceDeadline(p, 250 * (k + 1))
                    }
                }
            }
        }

        fun logStats() {
            val st = runCatching { handle.status() }.getOrNull() ?: return
            val have = (firstPiece..lastPiece).count { handle.havePiece(it) }
            Log.i(
                TAG,
                "state=${st.state()} peers=${st.numPeers()} seeds=${st.numSeeds()} down=${st.downloadRate() / 1024} KB/s " +
                    "pieces=$have/${lastPiece - firstPiece + 1} readPos=${lastReadPos shr 20} MB dht=${session?.dhtNodes()}",
            )
        }

        fun status() = runCatching { handle.status() }.getOrNull()

        /** How much of the stretch just ahead of the playback position is already here. */
        fun bufferedPercent(): Int {
            val from = pieceAt(lastReadPos)
            val to = minOf(lastPiece, from + urgentPieces - 1)
            if (to < from) return 100
            val have = (from..to).count { handle.havePiece(it) }
            return have * 100 / (to - from + 1)
        }

        fun discard() = close(session)

        fun close(sm: SessionManager?) {
            runCatching { sm?.remove(handle, SessionHandle.DELETE_FILES) }
            runCatching { dir.deleteRecursively() }
        }
    }

    /** Sequential reader for one open of the data source. */
    class Reader internal constructor(private val a: Active) {
        private var raf: RandomAccessFile? = null
        @Volatile private var closed = false
        val fileSize: Long get() = a.fileSize
        val displayName: String get() = a.info.name()

        /** Blocks until the piece holding [position] is downloaded. Returns bytes read or -1 at the end. */
        @Throws(IOException::class)
        fun read(position: Long, target: ByteArray, offset: Int, length: Int): Int {
            if (position >= a.fileSize) return -1
            val piece = a.pieceAt(position)
            waitForPiece(piece)
            val n = minOf(length.toLong(), a.pieceEndPosition(piece) - position, a.fileSize - position).toInt()
            val f = raf ?: openFile().also { raf = it }
            f.seek(position)
            val read = f.read(target, offset, n)
            a.lastReadPos = position
            return read
        }

        /** Waits until the head of the file is on disk. */
        fun awaitStart(timeoutMs: Long): Boolean {
            val piece = a.pieceAt(0)
            val end = System.currentTimeMillis() + timeoutMs
            a.schedule(piece, waiting = false)
            while (!a.handle.havePiece(piece)) {
                if (closed || System.currentTimeMillis() > end) return false
                try { Thread.sleep(150) } catch (e: InterruptedException) { Thread.currentThread().interrupt(); return false }
                a.schedule(piece, waiting = true)
            }
            return true
        }

        private fun openFile(): RandomAccessFile {
            // libtorrent creates the file on the first write; the first piece is already here.
            repeat(50) {
                if (a.file.exists()) return RandomAccessFile(a.file, "r")
                Thread.sleep(100)
            }
            throw TorrentUnavailableException("Torrent file missing")
        }

        private fun waitForPiece(piece: Int) {
            a.schedule(piece, waiting = false)
            if (a.handle.havePiece(piece)) return
            val started = System.currentTimeMillis()
            var lastProgressAt = started
            var lastDone = -1L
            while (!a.handle.havePiece(piece)) {
                if (closed || Thread.currentThread().isInterrupted) throw InterruptedIOException("torrent read cancelled")
                try {
                    Thread.sleep(120)
                } catch (e: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw InterruptedIOException("torrent read cancelled")
                }
                a.schedule(piece, waiting = true)
                val st = a.status()
                val done = st?.totalDone() ?: -1L
                val now = System.currentTimeMillis()
                if (done != lastDone) {
                    lastDone = done
                    lastProgressAt = now
                }
                if (now - lastProgressAt > STALL_TIMEOUT_MS) {
                    Log.w(TAG, "stalled waiting for piece $piece (peers=${st?.numPeers()})")
                    throw TorrentUnavailableException("Torrent stalled: no data from peers")
                }
            }
            val waited = System.currentTimeMillis() - started
            if (waited > 1_500) Log.i(TAG, "waited ${waited} ms for piece $piece")
        }

        fun close() {
            if (closed) return
            closed = true
            runCatching { raf?.close() }
            raf = null
            synchronized(lock) { a.readers-- }
            readerClosed()
        }
    }
}
