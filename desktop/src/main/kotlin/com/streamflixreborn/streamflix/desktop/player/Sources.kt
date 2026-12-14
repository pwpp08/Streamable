package com.streamflixreborn.streamflix.desktop.player

import android.util.Log
import com.streamflixreborn.streamflix.desktop.data.Repo
import com.streamflixreborn.streamflix.extractors.BROWSER_ONLY
import com.streamflixreborn.streamflix.models.Video
import com.streamflixreborn.streamflix.torrent.TorrentSpec
import com.streamflixreborn.streamflix.utils.NetworkClient
import com.streamflixreborn.streamflix.utils.UserPreferences
import com.streamflixreborn.streamflix.utils.health.HlsPlaylistParser
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Request

/** A server and what came of resolving it. */
data class Source(
    val server: Video.Server,
    val order: Int,
    val state: State = State.Pending,
) {
    sealed interface State {
        data object Pending : State
        data class Ready(val video: Video, val height: Int?) : State
        data class Failed(val reason: String) : State
    }

    val video get() = (state as? State.Ready)?.video
    val height get() = (state as? State.Ready)?.height

    val label: String
        get() = when (val s = state) {
            State.Pending -> "…"
            is State.Failed -> "Failed"
            is State.Ready -> s.height?.let { qualityName(it) } ?: "Auto"
        }

    companion object {
        fun qualityName(h: Int) = when {
            h >= 2160 -> "4K"
            h >= 1440 -> "1440p"
            else -> "${h}p"
        }

        /** By the picture's width too, so a widescreen film at 1920x800 reads as 1080p, not 800p. */
        fun qualityName(width: Int, height: Int) = when {
            width >= 3600 || height >= 2000 -> "4K"
            width >= 2400 || height >= 1400 -> "1440p"
            width >= 1800 || height >= 1000 -> "1080p"
            width >= 1200 || height >= 700 -> "720p"
            else -> "${height}p"
        }
    }
}

/**
 * Resolves a title's servers several at a time. Playback starts on a 1080p server (known
 * height first, then streams of unknown height, then the provider's order); anything known to
 * be below 1080p is never picked automatically. 4K servers are tried later, in the background.
 */
object Sources {
    private const val TAG = "Sources"

    suspend fun servers(type: Video.Type): List<Video.Server> = withContext(Dispatchers.IO) {
        val id = when (type) {
            is Video.Type.Movie -> type.id
            is Video.Type.Episode -> type.id
        }
        val torrents = UserPreferences.torrentEnabled && TorrentSupport.available
        // The addons are asked next to the provider: their web streams (PlavioHD, HdHub, PenguPlay) go first.
        val addons = async { runCatching { addonServers(type, torrents) }.getOrDefault(emptyList()) }
        val base = runCatching { Repo.provider.getServers(id, type) }.getOrDefault(emptyList())
        (addons.await() + base).distinctBy { it.id }
            .filter { it.name !in BROWSER_ONLY && (torrents || !TorrentSpec.isTorrentUri(it.src)) }
    }

    /**
     * The addons' streams, without waiting for the slowest addon: once one has a web stream at the start
     * quality or more, the others get up to [GRACE_MS] (less once a second addon has one); an addon that
     * answers later is saved for next time.
     */
    private suspend fun addonServers(type: Video.Type, torrents: Boolean): List<Video.Server> {
        val addons = com.streamflixreborn.streamflix.torrent.StremioAddons
        if (addons.configured().isEmpty()) return emptyList()
        val wanted = UserPreferences.MIN_RESOLUTION
        val collected = java.util.concurrent.CopyOnWriteArrayList<com.streamflixreborn.streamflix.torrent.StremioAddons.Offer>()
        val good = CompletableDeferred<Unit>()
        // Two addons with a good stream: if the first one's links are dead, the other is there to fall back on.
        val twoGood = CompletableDeferred<Unit>()
        val goodAddons = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        val everyone = background.async {
            addons.offers(type, includeTorrentio = false, patienceMs = ADDON_PATIENCE_MS) { offer ->
                collected += offer
                if (offer.streams.any { (it.direct?.height ?: 0) >= wanted }) {
                    goodAddons += offer.addon
                    good.complete(Unit)
                    if (goodAddons.size >= 2) twoGood.complete(Unit)
                }
            }
        }
        withTimeoutOrNull(ADDON_PATIENCE_MS) {
            kotlinx.coroutines.selects.select<Unit> {
                everyone.onAwait { }
                good.onAwait { }
            }
        }
        if (!everyone.isCompleted) withTimeoutOrNull(GRACE_MS) {
            kotlinx.coroutines.selects.select<Unit> {
                everyone.onAwait { }
                twoGood.onAwait { }
            }
        }
        // Not cancelled: a slow addon keeps going and its answer is ready the next time.
        Log.i(TAG, "addons: ${collected.joinToString { "${it.addon} ${it.streams.size}" }}")
        // The viewer's order, as on the phone: HdHub, PlavioHD, other addons, PenguPlay last.
        return collected.sortedBy { addons.priority(it.addon) }.flatMap { addons.toServers(it.addon, it.streams, torrents) }
    }

    private val background = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO)
    private const val ADDON_PATIENCE_MS = 20_000L
    private const val GRACE_MS = 3_000L

    suspend fun resolve(server: Video.Server): Source.State = withContext(Dispatchers.IO) {
        runCatching {
            val video = withTimeoutOrNull(25_000) { Repo.provider.getVideo(server) } ?: error("timed out")
            // Torrents and addon links say their height in the name; playlists are read.
            val named = TorrentSpec.heightOf(video.source)
                ?: Regex("(?<![0-9])(2160|1440|1080|720)p").find(server.name)?.groupValues?.get(1)?.toIntOrNull()
            Source.State.Ready(video, if (TorrentSpec.isTorrentUri(video.source)) named else probeHeight(video) ?: named)
        }.getOrElse { Source.State.Failed(it.message ?: it.javaClass.simpleName) }
    }

    /** Reads the master playlist's best variant, so servers can be compared before playing. */
    private fun probeHeight(video: Video): Int? = runCatching {
        val text = if (video.source.startsWith("data:")) {
            val payload = video.source.substringAfter(',')
            String(java.util.Base64.getMimeDecoder().decode(payload))
        } else {
            val looksHls = video.type?.contains("mpegurl", true) == true || video.source.substringBefore('?').endsWith(".m3u8", true)
            if (!looksHls) return@runCatching null
            val req = Request.Builder().url(video.source).apply { video.headers?.forEach { (k, v) -> header(k, v) } }.build()
            NetworkClient.default.newCall(req).execute().use { r -> if (r.isSuccessful) r.peekBody(256 * 1024).string() else null }
                ?: return@runCatching null
        }
        HlsPlaylistParser.maxHeight(text)
    }.getOrNull()

    /** Ready sources whose master playlist advertises 4K, best provider order first. */
    fun fourK(sources: List<Source>): List<Source> =
        sources.filter { (it.height ?: 0) >= 2160 }.sortedBy { it.order }

    /** Ready and at least 1080p (or of unknown height). */
    fun eligible(source: Source): Boolean =
        source.state is Source.State.Ready && (source.height ?: UserPreferences.MIN_RESOLUTION) >= UserPreferences.MIN_RESOLUTION

    /** HdHub 0, PlavioHD 1, other addons 2, PenguPlay 3, the provider's own servers after them. */
    fun priority(source: Source): Int {
        val addons = com.streamflixreborn.streamflix.torrent.StremioAddons
        return if (addons.isAddonServer(source.server)) addons.priority(source.server.name) else 5
    }

    fun rank(sources: List<Source>): List<Source> {
        val cap = UserPreferences.START_RESOLUTION
        // Torrents take longer to start, so web servers that may be 1080p go first and torrents
        // are the fallback; among each, the sharpest known picture first.
        return sources.filter(::eligible).sortedWith(
            compareBy<Source> { TorrentSpec.isTorrentUri(it.video?.source) }
                .thenByDescending { s -> s.height?.let { minOf(it, cap) } ?: (UserPreferences.MIN_RESOLUTION - 1) }
                .thenBy(::priority)
                .thenBy { it.order },
        )
    }

    /**
     * Resolves everything (four at a time), reporting each result to [onUpdate]. Completes
     * [firstPick] with the best source once one at the cap is ready, or a few seconds after
     * the first usable one, whichever comes first.
     */
    suspend fun resolveAll(
        servers: List<Video.Server>,
        onUpdate: (Source) -> Unit,
        firstPick: CompletableDeferred<Source?>,
    ) = coroutineScope {
        val cap = UserPreferences.START_RESOLUTION
        val results = java.util.concurrent.ConcurrentHashMap<Int, Source>()
        val gate = Semaphore(4)
        var firstReadyAt = 0L
        val deadline = launch {
            // Settle for the best so far a few seconds after the first stream resolved.
            while (!firstPick.isCompleted) {
                kotlinx.coroutines.delay(250)
                if (firstReadyAt > 0 && System.currentTimeMillis() - firstReadyAt > 6_000) {
                    firstPick.complete(rank(results.values.toList()).firstOrNull())
                }
            }
        }
        servers.mapIndexed { i, server ->
            async {
                gate.withPermit {
                    val state = resolve(server)
                    val source = Source(server, i, state)
                    results[i] = source
                    onUpdate(source)
                    // Torrents resolve at once but start slowly: they never cut the wait for web servers short.
                    val torrent = TorrentSpec.isTorrentUri(source.video?.source)
                    if (eligible(source) && !torrent) {
                        if (firstReadyAt == 0L) firstReadyAt = System.currentTimeMillis()
                        val h = source.height
                        // Only HdHub or PlavioHD at the start quality starts at once; anything else waits
                        // the few seconds in case one of them answers.
                        if (h != null && h >= cap && priority(source) <= 1) firstPick.complete(source)
                    } else if (torrent) {
                        Unit
                    } else if (state is Source.State.Ready) {
                        Log.i(TAG, "${server.name}: below 1080p (${source.height}p), skipped")
                    } else {
                        Log.i(TAG, "${server.name}: ${(state as Source.State.Failed).reason}")
                    }
                }
            }
        }.forEach { it.await() }
        firstPick.complete(rank(results.values.toList()).firstOrNull())
        deadline.cancel()
    }
}
