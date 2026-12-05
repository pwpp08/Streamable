package com.streamflixreborn.streamflix.downloads.torrent

import android.content.Context
import android.net.ConnectivityManager
import android.os.Environment
import android.util.Log
import com.streamflixreborn.streamflix.R
import com.streamflixreborn.streamflix.downloads.DownloadPreferences
import com.streamflixreborn.streamflix.downloads.mkv.MkvSubtitleMuxer
import com.streamflixreborn.streamflix.downloads.mkv.SrtParser
import com.streamflixreborn.streamflix.downloads.mp4.Mp4SubtitleMuxer
import com.streamflixreborn.streamflix.torrent.TorrentEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.libtorrent4j.Priority
import org.libtorrent4j.SessionManager
import org.libtorrent4j.SessionParams
import org.libtorrent4j.SettingsPack
import org.libtorrent4j.TorrentHandle
import org.libtorrent4j.TorrentInfo
import org.libtorrent4j.TorrentStatus
import org.libtorrent4j.swig.settings_pack
import org.libtorrent4j.swig.torrent_flags_t
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Downloads whole torrent files to the phone: one at a time, kept on disk across restarts, then
 * (optionally) a subtitle is bundled in and the finished file is put where other players can open it.
 */
object TorrentDownloader {
    private const val TAG = "TorrentDownloader"
    private const val METADATA_TIMEOUT_S = 45
    private const val RQBIT_METADATA_TIMEOUT_S = 90
    private const val RACE_MS = 45_000L
    const val ENGINE_LIBTORRENT = "libtorrent"
    const val ENGINE_RQBIT = "librqbit"
    private const val POLL_MS = 1_000L
    private val TORRENT_CACHES = listOf(
        "https://itorrents.net/torrent/{hash}.torrent",
        "https://itorrents.org/torrent/{hash}.torrent",
    )
    private const val NO_PROGRESS_LIMIT_MS = 10 * 60_000L
    private const val MAX_CONNECTIONS = 200
    private val VIDEO_EXT = setOf("mkv", "mp4", "m4v", "avi", "mov", "webm", "ts")

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jobs = ConcurrentHashMap<String, Job>()
    private val gate = Semaphore(1)
    private val sessionLock = Any()
    private var session: SessionManager? = null
    private var sessionUsers = 0

    private val app: Context get() = com.streamflixreborn.streamflix.StreamFlixApp.instance.applicationContext

    /**
     * Where downloads are kept while they run: the app's own internal storage. The shared storage (the one
     * other apps see) goes through a layer that some phones can't take heavy random writes on; the finished
     * file is copied there in one sequential pass at the end.
     */
    private fun workRoot(): File = File(app.noBackupFilesDir, "torrent-downloads").apply { mkdirs() }

    /** Where earlier versions kept the files (shared storage); only ever cleaned up. */
    private fun legacyRoot(): File? = app.getExternalFilesDir(null)?.let { File(it, "torrent-downloads") }

    // --- Commands ----------------------------------------------------------------------------

    fun enqueue(record: TorrentDownloadRecord) {
        val dir = File(workRoot(), safe(record.id)).apply { mkdirs() }
        TorrentDownloadStore.put(
            record.copy(state = TorrentDownloadState.QUEUED, workDir = dir.absolutePath, message = null),
        )
        launch(record.id)
    }

    fun pause(id: String) {
        TorrentDownloadStore.update(id) { it.copy(state = TorrentDownloadState.PAUSED, message = null) }
        jobs.remove(id)?.cancel()
        TorrentDownloadService.refresh(app)
    }

    fun resume(id: String) {
        val r = TorrentDownloadStore.get(id) ?: return
        if (r.state == TorrentDownloadState.COMPLETED || jobs.containsKey(id)) return
        TorrentDownloadStore.update(id) { it.copy(state = TorrentDownloadState.QUEUED, message = null) }
        launch(id)
    }

    fun retry(id: String) = resume(id)

    /** Starts the librqbit engine (and its DHT) ahead of a download, so the file list is found sooner. */
    fun warmUp() {
        if (!RqbitNative.available) return
        scope.launch { runCatching { RqbitNative.ensureStarted(workRoot()) } }
    }

    /** Deletes the download, its partial data and the finished file. */
    fun remove(id: String) {
        val r = TorrentDownloadStore.get(id)
        jobs.remove(id)?.cancel()
        TorrentDownloadStore.remove(id)
        scope.launch {
            if (r != null) {
                DownloadPublisher.delete(app, r.finalUri)
                r.workDir?.let { runCatching { File(it).deleteRecursively() } }
            }
            runCatching { File(workRoot(), safe(id)).deleteRecursively() }
            runCatching { legacyRoot()?.let { File(it, safe(id)).deleteRecursively() } }
            TorrentDownloadService.refresh(app)
        }
    }

    private fun launch(id: String) {
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                gate.withPermit { run(id) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                // Throwable on purpose: an out-of-memory or linkage error here must not take the app down.
                Log.w(TAG, "download $id failed", e)
                TorrentDownloadStore.update(id) {
                    it.copy(state = TorrentDownloadState.FAILED, message = e.message ?: app.getString(R.string.download_torrent_failed))
                }
            } finally {
                jobs.remove(id)
                TorrentDownloadService.refresh(app)
            }
        }
        jobs[id] = job
        job.start()
        TorrentDownloadService.refresh(app)
    }

    // --- The download itself -----------------------------------------------------------------

    private suspend fun run(id: String) {
        val record = TorrentDownloadStore.get(id) ?: return
        val dir = File(workRoot(), safe(id)).apply { mkdirs() }
        // A download started by an earlier version left its partial file on shared storage; it starts again here.
        runCatching { legacyRoot()?.let { File(it, safe(id)).deleteRecursively() } }
        waitForNetwork(id)
        TorrentDownloadStore.update(id) { it.copy(state = TorrentDownloadState.STARTING, message = null) }

        val rqbit = RqbitNative.available && record.engine != ENGINE_LIBTORRENT &&
            runCatching { withContext(Dispatchers.IO) { RqbitNative.ensureStarted(workRoot()) } }
                .onFailure { Log.w(TAG, "librqbit did not start: ${it.message}") }.isSuccess
        val libtorrent = record.engine != ENGINE_RQBIT || !rqbit
        val sm = if (libtorrent) acquireSession() else null
        val jobs = mutableListOf<EngineJob>()
        try {
            val trackers = (record.choice.trackers + TorrentEngine.DEFAULT_TRACKERS).distinct()
            val meta = metadata(id, record, dir, trackers, sm, rqbit)
            val info = TorrentInfo.bdecode(meta.readBytes())
            val fileIdx = chooseFile(info, record.choice.fileIdx)
            val total = info.files().fileSize(fileIdx)
            if (dir.usableSpace < total + (300L shl 20)) error(app.getString(R.string.download_torrent_no_space))

            if (sm != null) runCatching { withContext(Dispatchers.IO) { startLibtorrent(sm, info, fileIdx, total, File(dir, "lt"), trackers) } }
                .onSuccess { jobs += it }.onFailure { Log.w(TAG, "libtorrent did not start", it) }
            if (rqbit) runCatching {
                withContext(Dispatchers.IO) {
                    val out = File(dir, "rq").apply { mkdirs() }
                    RqJob(RqbitNative.addFile(meta, out, fileIdx, trackers), fileIdx, info.files().filePath(fileIdx), total, out)
                }
            }.onSuccess { jobs += it }.onFailure { Log.w(TAG, "librqbit did not start", it) }
            if (jobs.isEmpty()) error(app.getString(R.string.download_torrent_failed))
            TorrentDownloadStore.update(id) { it.copy(state = TorrentDownloadState.DOWNLOADING, totalBytes = total) }

            var job = if (jobs.size == 1) jobs.single() else race(id, jobs, total, record.choice.seeders)
            jobs.filter { it !== job }.forEach { it.close(deleteData = true) }
            jobs.retainAll { it === job }
            TorrentDownloadStore.update(id) { it.copy(engine = job.name) }
            Log.i(TAG, "download $id continues on ${job.name}")

            var lastDone = -1L
            var lastProgressAt = System.currentTimeMillis()
            var paused = false
            while (true) {
                delay(POLL_MS)
                if (!networkAllowed()) {
                    if (!paused) { withContext(Dispatchers.IO) { job.pause() }; paused = true }
                    TorrentDownloadStore.update(id, persist = false) { it.copy(state = TorrentDownloadState.WAITING_WIFI) }
                    lastProgressAt = System.currentTimeMillis()
                    continue
                }
                if (paused) { withContext(Dispatchers.IO) { job.resume() }; paused = false }
                val p = withContext(Dispatchers.IO) { job.poll() }
                p.error?.let { error(it) }
                val done = p.done.coerceAtMost(total)
                val percent = if (total > 0) (done * 100 / total).toInt().coerceIn(0, 100) else -1
                val line = DownloadLive.line(app, p.bps, p.peers, p.known, maxOf(p.seeds, record.choice.seeders), total - done)
                TorrentDownloadStore.update(id, persist = false) {
                    it.copy(state = TorrentDownloadState.DOWNLOADING, bytesDone = done, percent = percent, message = null, live = line)
                }
                if (done != lastDone) { lastDone = done; lastProgressAt = System.currentTimeMillis() }
                if (total > 0 && done >= total) break
                if (System.currentTimeMillis() - lastProgressAt > NO_PROGRESS_LIMIT_MS) {
                    throw IllegalStateException(app.getString(R.string.download_torrent_stalled))
                }
            }
            val source = withContext(Dispatchers.IO) { job.output() } ?: error(app.getString(R.string.download_torrent_failed))
            withContext(Dispatchers.IO) { job.close(deleteData = false) }
            jobs.clear()
            finish(id, record, dir, source)
        } finally {
            withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) { jobs.forEach { it.close(deleteData = false) } }
            if (sm != null) releaseSession()
        }
    }

    /**
     * Both engines download side by side for [RACE_MS]; the one that got more of the file goes on,
     * the other stops and its data is deleted. Mobile networks treat the two very differently
     * (libtorrent encrypts and speaks uTP, librqbit does neither), so measuring beats guessing.
     */
    private suspend fun race(id: String, jobs: List<EngineJob>, total: Long, seeders: Int): EngineJob {
        val start = jobs.associateWith { runCatching { withContext(Dispatchers.IO) { it.poll().done } }.getOrDefault(0L) }
        val until = System.currentTimeMillis() + RACE_MS
        var last = jobs.associateWith { EngineProgress(0, 0, 0, 0, 0) }
        while (System.currentTimeMillis() < until) {
            delay(POLL_MS)
            if (!networkAllowed()) return jobs.first()
            last = jobs.associateWith { j -> withContext(Dispatchers.IO) { runCatching { j.poll() }.getOrElse { e -> EngineProgress(0, 0, 0, 0, 0, e.message ?: "error") } } }
            val alive = jobs.filter { last[it]?.error == null }
            if (alive.size == 1) return alive.single()
            if (alive.isEmpty()) error(last.values.firstNotNullOfOrNull { it.error } ?: app.getString(R.string.download_torrent_failed))
            val best = last.values.maxOf { it.done }.coerceAtMost(total)
            val percent = if (total > 0) (best * 100 / total).toInt().coerceIn(0, 100) else -1
            val testing = app.getString(
                R.string.download_live_testing,
                jobs.joinToString(" · ") { "${it.name} ${android.text.format.Formatter.formatShortFileSize(app, last[it]?.bps ?: 0)}/s" },
            )
            TorrentDownloadStore.update(id, persist = false) {
                it.copy(state = TorrentDownloadState.DOWNLOADING, bytesDone = best, percent = percent, live = testing)
            }
            if (total > 0 && best >= total) break
        }
        val gained = jobs.associateWith { (last[it]?.done ?: 0L) - (start[it] ?: 0L) }
        Log.i(TAG, "engine race: " + gained.entries.joinToString { "${it.key.name} ${it.value} bytes" })
        return gained.maxByOrNull { it.value }!!.key
    }

    /** The torrent file: saved from an earlier run, or asked from both engines at once (first answer wins). */
    private suspend fun metadata(
        id: String,
        record: TorrentDownloadRecord,
        dir: File,
        trackers: List<String>,
        sm: SessionManager?,
        rqbit: Boolean,
    ): File {
        val meta = File(dir, "meta.torrent")
        if (meta.isFile && runCatching { TorrentInfo(meta) }.isSuccess) return meta
        val magnet = buildString {
            append("magnet:?xt=urn:btih:").append(record.choice.infoHash)
            trackers.forEach { append("&tr=").append(java.net.URLEncoder.encode(it, "UTF-8")) }
        }
        val began = System.currentTimeMillis()
        val answers = kotlinx.coroutines.channels.Channel<ByteArray?>(2)
        var asked = 0
        if (sm != null) {
            asked++
            scope.launch {
                var data: ByteArray? = null
                repeat(2) { if (data == null) data = runCatching { sm.fetchMagnet(magnet, METADATA_TIMEOUT_S, dir) }.getOrNull() }
                answers.trySend(data)
            }
        }
        if (rqbit) {
            asked++
            scope.launch {
                val out = File(dir, "meta.rqbit.torrent")
                val data = runCatching { RqbitNative.listFiles(magnet, out, RQBIT_METADATA_TIMEOUT_S); out.readBytes() }
                    .onFailure { Log.w(TAG, "librqbit metadata: ${it.message}") }.getOrNull()
                answers.trySend(data)
            }
        }
        // Public torrent caches often have the file already: one HTTPS request instead of waiting for peers.
        asked++
        scope.launch { answers.trySend(fromCache(record.choice.infoHash)) }
        val ticker = scope.launch {
            while (true) {
                TorrentDownloadStore.update(id, persist = false) {
                    it.copy(live = DownloadLive.searching(app, (System.currentTimeMillis() - began) / 1000))
                }
                delay(POLL_MS)
            }
        }
        try {
            repeat(asked) {
                val data = answers.receive()
                val matches = data != null && runCatching {
                    TorrentInfo.bdecode(data).infoHash().toHex().equals(record.choice.infoHash, ignoreCase = true)
                }.getOrDefault(false)
                if (data != null && matches) {
                    meta.writeBytes(data)
                    Log.i(TAG, "metadata after ${(System.currentTimeMillis() - began) / 1000} s")
                    return meta
                }
            }
        } finally {
            ticker.cancel()
        }
        error(app.getString(R.string.download_torrent_no_peers))
    }

    /** The .torrent file from a public cache, or null. Checked against the info hash by the caller. */
    private fun fromCache(infoHash: String): ByteArray? {
        val hash = infoHash.uppercase()
        if (!Regex("[0-9A-F]{40}").matches(hash)) return null
        val client = com.streamflixreborn.streamflix.utils.NetworkClient.default.newBuilder()
            .callTimeout(20, java.util.concurrent.TimeUnit.SECONDS).build()
        for (url in TORRENT_CACHES) {
            val bytes = runCatching {
                client.newCall(okhttp3.Request.Builder().url(url.replace("{hash}", hash)).build()).execute().use { r ->
                    if (r.isSuccessful) r.body?.bytes() else null
                }
            }.onFailure { Log.w(TAG, "torrent cache: ${it.message}") }.getOrNull()
            if (bytes != null && bytes.size > 64 && bytes[0] == 'd'.code.toByte()) return bytes
        }
        return null
    }

    private suspend fun startLibtorrent(sm: SessionManager, info: TorrentInfo, fileIdx: Int, total: Long, out: File, trackers: List<String>): EngineJob {
        out.mkdirs()
        val priorities = Array(info.numFiles()) { if (it == fileIdx) Priority.DEFAULT else Priority.IGNORE }
        sm.download(info, out, null, priorities, null, torrent_flags_t())
        val h = findHandle(sm, info) ?: error(app.getString(R.string.download_torrent_failed))
        // The torrent file from a magnet may carry no trackers: without them peers come from DHT only.
        trackers.forEach { url -> runCatching { h.addTracker(org.libtorrent4j.AnnounceEntry(url)) } }
        runCatching { h.forceReannounce() }
        runCatching { h.forceDHTAnnounce() }
        return LtJob(sm, h, info, fileIdx, total, out)
    }

    private data class EngineProgress(val done: Long, val bps: Long, val peers: Int, val known: Int, val seeds: Int, val error: String? = null)

    private interface EngineJob {
        val name: String
        fun poll(): EngineProgress
        fun pause()
        fun resume()
        fun close(deleteData: Boolean)
        fun output(): File?
    }

    private class LtJob(
        private val sm: SessionManager,
        private val h: TorrentHandle,
        private val info: TorrentInfo,
        private val fileIdx: Int,
        private val total: Long,
        private val out: File,
    ) : EngineJob {
        override val name = ENGINE_LIBTORRENT
        private var closed = false
        override fun poll(): EngineProgress {
            val st = h.status()
            // The chosen file's own bytes (totalDone also counts pieces of neighbouring files).
            val done = runCatching { h.fileProgress()[fileIdx] }.getOrDefault(0L).coerceAtMost(total)
            return EngineProgress(done, st.downloadPayloadRate().toLong(), st.numPeers(), maxOf(st.listPeers(), st.numPeers()), st.listSeeds())
        }
        override fun pause() = h.pause()
        override fun resume() = h.resume()
        override fun close(deleteData: Boolean) {
            if (!closed) { closed = true; runCatching { sm.remove(h) } }
            if (deleteData) runCatching { out.deleteRecursively() }
        }
        override fun output(): File? = File(out, info.files().filePath(fileIdx)).takeIf { it.isFile }
    }

    private class RqJob(
        private val torrentId: Long,
        private val fileIdx: Int,
        private val path: String,
        private val total: Long,
        private val out: File,
    ) : EngineJob {
        override val name = ENGINE_RQBIT
        private var closed = false
        override fun poll(): EngineProgress {
            val st = RqbitNative.statsOf(torrentId)
            if (st.state == "error") return EngineProgress(0, 0, 0, 0, 0, st.error ?: "librqbit error")
            val done = (st.fileProgress.getOrNull(fileIdx) ?: st.doneBytes).coerceAtMost(total)
            return EngineProgress(done, (st.mbps * 1024 * 1024).toLong(), st.peers, st.peers + st.peersSeen + st.peersConnecting, 0)
        }
        override fun pause() = RqbitNative.pauseTorrent(torrentId)
        override fun resume() = RqbitNative.unpauseTorrent(torrentId)
        override fun close(deleteData: Boolean) {
            if (!closed) { closed = true; RqbitNative.removeTorrent(torrentId, deleteFiles = false) }
            if (deleteData) runCatching { out.deleteRecursively() }
        }
        override fun output(): File? {
            val name = path.substringAfterLast('/')
            // librqbit may or may not put the torrent's own folder name first.
            return listOf(File(out, path), File(out, path.substringAfter('/')))
                .firstOrNull { it.isFile && it.length() == total }
                ?: out.walkTopDown().firstOrNull { it.isFile && it.name == name && it.length() == total }
        }
    }

    private suspend fun finish(id: String, record: TorrentDownloadRecord, dir: File, source: File) = withContext(Dispatchers.IO) {
        TorrentDownloadStore.update(id) { it.copy(state = TorrentDownloadState.FINISHING, percent = 100) }
        if (!source.isFile) error(app.getString(R.string.download_torrent_failed))
        if (!DownloadLive.looksPlayable(source)) {
            Log.w(TAG, "downloaded file ${source.name} (${source.length()} bytes) does not read as a video")
            error(app.getString(R.string.download_torrent_damaged))
        }
        val ext = source.extension.lowercase().ifBlank { "mkv" }
        val base = DownloadPublisher.baseName(record)
        var video = source
        var bundled = false
        var note: String? = null

        record.subtitleWish?.let { wish ->
            val bytes = DownloadSubtitles.find(record.videoType.toVideoType(), wish, record.choice.release)
            if (bytes == null) {
                note = app.getString(R.string.download_torrent_no_subtitle)
            } else if (ext == "mkv" || ext == "mp4" || ext == "m4v") {
                val out = File(dir, "bundled.$ext")
                try {
                    val events = SrtParser.parse(SrtParser.decode(bytes, legacyCharset(wish.iso1)))
                    if (ext == "mkv") {
                        MkvSubtitleMuxer.mux(source, out, events, language = iso3(wish.iso1), name = wish.label)
                    } else {
                        Mp4SubtitleMuxer.mux(source, out, events, language = iso3(wish.iso1), name = wish.label)
                    }
                    if (!DownloadLive.looksPlayable(out)) throw IllegalStateException("bundled file does not read as a video")
                    video = out
                    bundled = true
                } catch (e: Exception) {
                    Log.w(TAG, "bundling the subtitle failed", e)
                    out.delete()
                    DownloadPublisher.publishSubtitle(app, bytes, "$base.${wish.iso1}.srt")
                    note = app.getString(R.string.download_torrent_subtitle_beside)
                }
            } else {
                DownloadPublisher.publishSubtitle(app, bytes, "$base.${wish.iso1}.srt")
                note = app.getString(R.string.download_torrent_subtitle_beside)
            }
        }

        val displayName = "$base.${video.extension.ifBlank { ext }}"
        val published = runCatching { DownloadPublisher.publishVideo(app, video, displayName, DownloadPublisher.mimeFor(ext)) }
            .onFailure { Log.w(TAG, "publishing failed", it) }.getOrNull()
        val finalUri = published?.toString() ?: run {
            val folder = File(app.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: app.filesDir, DownloadPublisher.FOLDER).apply { mkdirs() }
            val target = File(folder, displayName)
            if (!video.renameTo(target)) video.copyTo(target, overwrite = true)
            android.net.Uri.fromFile(target).toString()
        }
        runCatching { dir.deleteRecursively() }
        TorrentDownloadStore.update(id) {
            it.copy(
                state = TorrentDownloadState.COMPLETED, percent = 100, bytesDone = it.totalBytes, live = null,
                finalUri = finalUri, finalName = displayName, bundledSubtitle = bundled, message = note, workDir = null,
            )
        }
    }

    private suspend fun findHandle(sm: SessionManager, info: TorrentInfo): TorrentHandle? {
        repeat(50) {
            sm.find(info.infoHash())?.takeIf { it.isValid }?.let { return it }
            delay(100)
        }
        return null
    }

    private fun chooseFile(info: TorrentInfo, requested: Int?): Int {
        if (requested != null && requested in 0 until info.numFiles()) return requested
        val fs = info.files()
        val videos = (0 until info.numFiles()).filter { fs.filePath(it).substringAfterLast('.', "").lowercase() in VIDEO_EXT }
        return videos.ifEmpty { (0 until info.numFiles()).toList() }.maxByOrNull { fs.fileSize(it) } ?: 0
    }

    // --- Network -----------------------------------------------------------------------------

    private fun networkAllowed(): Boolean {
        if (!DownloadPreferences.wifiOnly(app)) return true
        val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        return cm.activeNetwork != null && !cm.isActiveNetworkMetered
    }

    private suspend fun waitForNetwork(id: String) {
        while (!networkAllowed()) {
            TorrentDownloadStore.update(id, persist = false) { it.copy(state = TorrentDownloadState.WAITING_WIFI) }
            delay(3_000)
        }
    }

    // --- Session -----------------------------------------------------------------------------

    private fun acquireSession(): SessionManager = synchronized(sessionLock) {
        sessionUsers++
        session?.let { return it }
        val pack = SettingsPack().apply {
            connectionsLimit(MAX_CONNECTIONS)
            activeDownloads(1)
            activeSeeds(0)
            alertQueueSize(256)
            setEnableLsd(false)
            setBoolean(settings_pack.bool_types.enable_upnp.swigValue(), false)
            setBoolean(settings_pack.bool_types.enable_natpmp.swigValue(), false)
            // Desktop-client-like: many peers, deep request queues, fast connecting.
            setInteger(settings_pack.int_types.max_peerlist_size.swigValue(), 3000)
            setInteger(settings_pack.int_types.aio_threads.swigValue(), 4)
            setInteger(settings_pack.int_types.connection_speed.swigValue(), 40)
            setInteger(settings_pack.int_types.max_out_request_queue.swigValue(), 1500)
            setInteger(settings_pack.int_types.max_queued_disk_bytes.swigValue(), 16 shl 20)
            setInteger(settings_pack.int_types.send_buffer_watermark.swigValue(), 512 * 1024)
            setBoolean(settings_pack.bool_types.announce_to_all_trackers.swigValue(), true)
            setBoolean(settings_pack.bool_types.announce_to_all_tiers.swigValue(), true)
            setEnableDht(true)
            setDhtBootstrapNodes(
                "router.bittorrent.com:6881,router.utorrent.com:6881,dht.transmissionbt.com:6881,dht.libtorrent.org:25401",
            )
        }
        val sm = SessionManager(false)
        // Plain reads and writes instead of memory-mapped files: mapping a multi-GB file is what some phones
        // (and their storage layer) do not survive.
        sm.start(SessionParams(pack).apply { setPosixDiskIO() })
        session = sm
        sm
    }

    private fun releaseSession() = synchronized(sessionLock) {
        sessionUsers--
        if (sessionUsers <= 0) {
            sessionUsers = 0
            session?.let { runCatching { it.stop() } }
            session = null
        }
    }

    private fun safe(id: String) = id.replace(Regex("[^A-Za-z0-9._-]"), "_").take(80) + "_" + Integer.toHexString(id.hashCode())

    /** Subtitle sites still serve old code pages; used only when the text is not valid UTF-8. */
    private fun legacyCharset(iso1: String): java.nio.charset.Charset = runCatching {
        java.nio.charset.Charset.forName(
            when (iso1.lowercase()) {
                "hu", "cs", "sk", "pl", "ro" -> "windows-1250"
                "ru" -> "windows-1251"
                "tr" -> "windows-1254"
                else -> "windows-1252"
            },
        )
    }.getOrDefault(Charsets.ISO_8859_1)

    private fun iso3(iso1: String): String = when (iso1.lowercase()) {
        "en" -> "eng"
        "hu" -> "hun"
        "de" -> "ger"
        "fr" -> "fre"
        "es" -> "spa"
        "it" -> "ita"
        "pt" -> "por"
        "ro" -> "rum"
        "ru" -> "rus"
        "pl" -> "pol"
        "cs" -> "cze"
        "sk" -> "slo"
        "nl" -> "dut"
        "tr" -> "tur"
        "sv" -> "swe"
        "ja" -> "jpn"
        "ko" -> "kor"
        "zh" -> "chi"
        else -> "und"
    }
}
