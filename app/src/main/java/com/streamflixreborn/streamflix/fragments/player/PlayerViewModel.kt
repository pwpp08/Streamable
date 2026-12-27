package com.streamflixreborn.streamflix.fragments.player

import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.streamflixreborn.streamflix.StreamFlixApp
import com.streamflixreborn.streamflix.downloads.OfflineMediaProvider
import com.streamflixreborn.streamflix.fragments.player.engine.StartTimeline
import com.streamflixreborn.streamflix.fragments.player.engine.NextEpisodePrefetch
import com.streamflixreborn.streamflix.fragments.player.engine.QualityMemory
import com.streamflixreborn.streamflix.fragments.player.engine.AudioGate
import com.streamflixreborn.streamflix.fragments.player.engine.ServerRanker
import com.streamflixreborn.streamflix.fragments.player.engine.SourceProbe
import com.streamflixreborn.streamflix.R
import com.streamflixreborn.streamflix.torrent.TorrentEngine
import com.streamflixreborn.streamflix.torrent.TorrentSpec
import com.streamflixreborn.streamflix.fragments.player.engine.StickyServers
import com.streamflixreborn.streamflix.fragments.player.engine.LastStreams
import com.streamflixreborn.streamflix.models.Video
import com.streamflixreborn.streamflix.utils.EpisodeManager
import com.streamflixreborn.streamflix.utils.LanguageMatcher
import com.streamflixreborn.streamflix.utils.OpenSubtitles
import com.streamflixreborn.streamflix.utils.SubtitleTitleMatch
import com.streamflixreborn.streamflix.utils.SubDL
import com.streamflixreborn.streamflix.utils.UserPreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import com.streamflixreborn.streamflix.utils.health.ProviderHealthChecker
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.coroutineContext

class PlayerViewModel(
    private val videoType: Video.Type,
    private val id: String,
) : ViewModel() {

    private val _state = MutableStateFlow<State>(State.LoadingServers)
    val state: Flow<State> = _state

    private val _lowQuality = MutableSharedFlow<Pair<Int, Int>>(extraBufferCapacity = 1)

    /** (wanted, playing) lines when every source was checked and none reached the minimum quality. */
    val lowQuality: SharedFlow<Pair<Int, Int>> = _lowQuality

    private val _subtitleState = MutableSharedFlow<SubtitleState>()
    val subtitleState: SharedFlow<SubtitleState> = _subtitleState

    private val _subtitleCatalog = MutableStateFlow<List<com.streamflixreborn.streamflix.fragments.player.engine.SubtitleCatalog.Group>>(emptyList())
    val subtitleCatalog: kotlinx.coroutines.flow.StateFlow<List<com.streamflixreborn.streamflix.fragments.player.engine.SubtitleCatalog.Group>> = _subtitleCatalog

    private val _subtitlesLoading = MutableStateFlow(true)
    val subtitlesLoading: kotlinx.coroutines.flow.StateFlow<Boolean> = _subtitlesLoading

    private val _playPreviousOrNextEpisode = MutableSharedFlow<Video.Type.Episode>()
    val playPreviousOrNextEpisode: SharedFlow<Video.Type.Episode> = _playPreviousOrNextEpisode

    /** Resolved videos by server id; reused for instant failover. */
    private class Resolved(val video: Video, val at: Long = SystemClock.elapsedRealtime()) {
        val isFresh get() = SystemClock.elapsedRealtime() - at < RESOLVED_MAX_AGE_MS
    }

    private var servers: List<Video.Server> = emptyList()
    private var ranked: List<Video.Server> = emptyList()
    private val resolved = ConcurrentHashMap<String, Resolved>()
    private val failedIds: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val wrongAudio: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private var lastError: Exception? = null

    @Volatile
    private var currentServerId: String? = null

    /** The server that is really on screen; during a background switch it differs from [currentServerId]. */
    private var activeServerId: String? = null
    private var activeVideo: Video? = null

    /**
     * The server the viewer picked by hand. While it plays, nothing switches away from it on its
     * own: no quality upgrade, no move on stalls or errors. Cleared when a new title starts.
     */
    @Volatile
    private var manualServerId: String? = null
    private var chosenTorrentId: String? = null
    private var chosenTorrentName: String? = null
    private var upgradeJob: Job? = null
    private var resolutionJob: Job? = null
    private var playbackJob: Job? = null
    private var prefetchJob: Job? = null
    private val playbackMutex = Mutex()

    private val stickyKey: String?
        get() = StickyServers.key(UserPreferences.currentProvider, videoType)

    private val lastStreamKey: String?
        get() = LastStreams.key(UserPreferences.currentProvider, videoType)

    /** The saved stream a resume started on, and the addons' answer to fall back on if it fails. */
    @Volatile private var resumedId: String? = null
    @Volatile private var resumedByHand = false
    @Volatile private var resumeFallback: kotlinx.coroutines.Deferred<List<Video.Server>>? = null
    @Volatile private var lateListed: List<Video.Server> = emptyList()

    /**
     * The saved stream did not work: wait for the addons and play the same stream by name (a fresh
     * link), else the top of the list. False when [failed] was not a resumed saved stream.
     */
    private suspend fun fallBackFromSaved(failed: Video.Server): Boolean {
        if (failed.id != resumedId) return false
        val job = resumeFallback ?: return false
        resumedId = null
        resumeFallback = null
        LastStreams.forget(StreamFlixApp.instance, lastStreamKey)
        failedIds += failed.id
        resolved.remove(failed.id)
        StartTimeline.mark("saved stream ${failed.name} failed; asking the addons")
        loadingStep = StreamFlixApp.instance.getString(R.string.player_step_asking)
        _state.emit(State.LoadingVideo(failed))
        val listed = runCatching { job.await() }.getOrDefault(emptyList())
        servers = (servers + listed).distinctBy { it.id }
        val key = com.streamflixreborn.streamflix.torrent.StremioAddons.sameStream(failed.name)
        val next = listed.firstOrNull { it.id != failed.id && com.streamflixreborn.streamflix.torrent.StremioAddons.sameStream(it.name) == key }
            ?: listed.firstOrNull { it.id != failed.id }
            ?: return false
        ranked = (ranked + next).distinctBy { it.id }
        manualServerId = next.id
        playChosen(next)
        return true
    }

    /** Set while a completed download is playing (see [loadSources]). */
    @Volatile
    private var offlineServer: Video.Server? = null

    init {
        StartTimeline.begin(
            when (val t = videoType) {
                is Video.Type.Movie -> "${t.title} (movie)"
                is Video.Type.Episode -> "${t.tvShow.title} S${t.season.number}E${t.number}"
            },
        )
        // A subtitle delay set for the previous title would put this one out of sync.
        com.streamflixreborn.streamflix.utils.SubtitleOffset.offsetMs = 0
        loadSources()
        getSubtitles(videoType)
    }

    /**
     * A title with a completed download plays from the download cache, skipping server
     * resolution entirely (also online, to save data). Otherwise the provider's servers load.
     */
    private fun loadSources() = viewModelScope.launch(Dispatchers.IO) {
        val offline = OfflineMediaProvider.lookup(
            StreamFlixApp.instance, videoType, UserPreferences.currentProvider?.name
        )
        if (offline == null) {
            getServers(videoType, id)
            return@launch
        }
        offlineServer = offline.server
        currentServerId = offline.server.id
        _state.emit(State.SuccessLoadingVideo(prepareVideo(offline.video), offline.server))
    }

    fun playEpisode(direction: Direction) {
        val hasEpisode = when (direction) {
            Direction.PREVIOUS -> EpisodeManager.hasPreviousEpisode()
            Direction.NEXT -> EpisodeManager.hasNextEpisode()
        }

        if (!hasEpisode) return

        val ep = when (direction) {
            Direction.PREVIOUS -> EpisodeManager.getPreviousEpisode()
            Direction.NEXT -> EpisodeManager.getNextEpisode()
        } ?: return

        val nextEpisode = Video.Type.Episode(
            id = ep.id,
            number = ep.number,
            title = ep.title,
            poster = ep.poster,
            overview = ep.overview,
            tvShow = Video.Type.Episode.TvShow(
                id = ep.tvShow.id,
                title = ep.tvShow.title,
                poster = ep.tvShow.poster,
                banner = ep.tvShow.banner,
                releaseDate = ep.tvShow.releaseDate,
                imdbId = ep.tvShow.imdbId
            ),
            season = Video.Type.Episode.Season(
                number = ep.season.number,
                title = ep.season.title
            )
        )

        // The player screen is re-created for the new episode (with a new ViewModel that
        // loads its own servers), so only the navigation event is needed here.
        viewModelScope.launch {
            _playPreviousOrNextEpisode.emit(nextEpisode)
        }
    }

    enum class Direction { PREVIOUS, NEXT }
    fun playPreviousEpisode() =
        playEpisode(Direction.PREVIOUS)

    fun playNextEpisode() =
        playEpisode(Direction.NEXT)

    fun autoplayNextEpisode() {
        if (UserPreferences.autoplay) {
            playEpisode(Direction.NEXT)
        }
    }

    @Volatile
    private var listedGroups: Map<String, String> = emptyMap()

    /** What the player is waiting for, shown under its spinner. */
    @Volatile
    var loadingStep: String? = null
        private set

    /** Web streams of 1080p or more in the current list: what starts quickly and looks right. */
    @Volatile
    private var listedGood: Set<String> = emptySet()

    /** The provider's own servers (720p at best): kept after the addon streams, also the ones that come late. */
    @Volatile
    private var baseIds: Set<String> = emptySet()

    /** Done once the addons that answered after the list was used have been added to it. */
    @Volatile
    private var slowerAddons: Job? = null

    private fun arranged(list: List<Video.Server>): List<Video.Server> =
        list.distinctBy { it.id }.sortedBy { if (it.id in baseIds) 1 else 0 }

    /** The offers, through the saved filters, the tidy-up and the sort, as options. */
    private fun ordered(
        offers: List<com.streamflixreborn.streamflix.torrent.StremioAddons.Offer>,
        torrents: Boolean,
        filter: com.streamflixreborn.streamflix.torrent.StreamFilter,
        type: Video.Type,
    ): List<com.streamflixreborn.streamflix.torrent.StreamOption> {
        val catalog = com.streamflixreborn.streamflix.torrent.StreamCatalog
        val tidy = catalog.tidy(
            catalog.filter(catalog.build(offers, torrents), filter),
            UserPreferences.spokenLanguages,
            keepAllLanguages = filter.languages.isNotEmpty(),
        )
        // HdHub, then PlavioHD, then the rest, PenguPlay last; within each the saved sort.
        val sorted = catalog.sort(tidy, filter.sort)
            .sortedBy { com.streamflixreborn.streamflix.torrent.StremioAddons.priority(it.addon) }
        // The next episode continues on the stream group the previous one played (Stremio's bingeGroup).
        val group = (type as? Video.Type.Episode)?.let { bingeGroups[it.tvShow.id] }
        return if (group.isNullOrEmpty()) sorted else sorted.sortedBy { if (it.group == group) 0 else 1 }
    }

    /**
     * The picture size streams are picked for: Settings > Playback > Max resolution, or with "Auto" the
     * screen's (1080p on phones and the projector, 4K on a 4K TV).
     */
    private val target: Int by lazy {
        runCatching { com.streamflixreborn.streamflix.fragments.player.engine.TrackPreferences.streamTarget(StreamFlixApp.instance) }
            .getOrDefault(1080)
    }

    /** A web stream the app may start on its own: from the minimum quality up to [target]. */
    private fun isGood(o: com.streamflixreborn.streamflix.torrent.StreamOption): Boolean {
        val low = UserPreferences.minQualityHeight.coerceAtMost(target).coerceAtLeast(1)
        return !o.torrent && o.resolution in low..target
    }

    /** Heights of the listed streams, so the best one up to [target] starts first. */
    @Volatile
    private var listedHeights: Map<String, Int> = emptyMap()

    private fun bestFirst(list: List<Video.Server>): List<Video.Server> =
        list.sortedByDescending { listedHeights[it.id] ?: 0 }

    /**
     * The viewer's stream list for this title, through the saved filters and sort. Not every addon is
     * waited for: once one has a good web stream (1080p or more), the others get [FIRST_GOOD_GRACE_MS]
     * more and the list is used; what arrives after that is added to the picker while playing.
     */
    private suspend fun streamList(type: Video.Type): List<Video.Server> {
        val addons = com.streamflixreborn.streamflix.torrent.StremioAddons
        val torrents = UserPreferences.torrentEnabled
        if (addons.configured().isEmpty() && !torrents) return emptyList()
        StartTimeline.mark("asking the addons for streams")
        loadingStep = StreamFlixApp.instance.getString(R.string.player_step_asking)
        val filter = com.streamflixreborn.streamflix.torrent.StreamFilter.fromJson(UserPreferences.streamFilter)
        val collected = java.util.concurrent.CopyOnWriteArrayList<com.streamflixreborn.streamflix.torrent.StremioAddons.Offer>()
        val good = kotlinx.coroutines.CompletableDeferred<Unit>()
        val best = kotlinx.coroutines.CompletableDeferred<Unit>()
        val everyone = viewModelScope.async(Dispatchers.IO) {
            runCatching {
                addons.offers(type, includeTorrentio = torrents, patienceMs = STREAM_LIST_PATIENCE_MS) { offer ->
                    collected += offer
                    val usable = ordered(listOf(offer), torrents, filter, type).filter(::isGood)
                    if (usable.isNotEmpty()) good.complete(Unit)
                    // Only HdHub or PlavioHD at the wanted quality starts at once; PenguPlay's is the fallback.
                    if (usable.any { it.resolution == target && com.streamflixreborn.streamflix.torrent.StremioAddons.priority(it.addon) <= 1 }) best.complete(Unit)
                }
            }
        }
        withTimeoutOrNull(STREAM_LIST_PATIENCE_MS) {
            kotlinx.coroutines.selects.select<Unit> {
                everyone.onAwait { }
                good.onAwait { }
            }
        }
        if (best.isCompleted) {
            StartTimeline.mark("HdHub or PlavioHD has ${target}p; starting without waiting for the others")
        } else if (!everyone.isCompleted && good.isCompleted) {
            // 4K: PlavioHD takes a few seconds to answer, and its 4K comes before PenguPlay's.
            val grace = if (target >= 2160) FOUR_K_GRACE_MS else FIRST_GOOD_GRACE_MS
            StartTimeline.mark("a good web stream is in; up to $grace ms more for HdHub or PlavioHD at ${target}p")
            withTimeoutOrNull(grace) {
                kotlinx.coroutines.selects.select<Unit> {
                    everyone.onAwait { }
                    best.onAwait { }
                }
            }
        }
        val list = ordered(collected.toList(), torrents, filter, type)
        listedGroups = list.associate { it.server.id to it.group }
        listedGood = list.filter(::isGood).map { it.id }.toSet()
        listedHeights = list.associate { it.id to it.resolution }
        StartTimeline.mark("stream list: ${list.size} after filters and tidy-up (${collected.joinToString { "${it.addon} ${it.streams.size}" }})")
        if (!everyone.isCompleted) {
            slowerAddons = viewModelScope.launch(Dispatchers.IO) {
                everyone.await()
                val full = ordered(collected.toList(), torrents, filter, type)
                listedGroups = listedGroups + full.associate { it.server.id to it.group }
                listedGood = listedGood + full.filter(::isGood).map { it.id }
                listedHeights = listedHeights + full.associate { it.id to it.resolution }
                addLate(full.map { it.server }, "slower addons answered")
            }
        }
        return list.map { it.server }
    }

    /** Streams that arrived after the list was used: kept for "Try next" and shown in the picker. */
    private fun addLate(extra: List<Video.Server>, why: String, fromProvider: Boolean = false) {
        if (fromProvider) baseIds = baseIds + extra.map { it.id }
        val fresh = extra.filter { s -> servers.none { it.id == s.id } && lateListed.none { it.id == s.id } }
        if (fresh.isEmpty()) return
        lateListed = (lateListed + fresh).distinctBy { it.id }
        StartTimeline.addon("$why: ${fresh.size} more streams")
        if (servers.isNotEmpty()) {
            // Late addon streams go before the provider's servers, so "next" reaches them first.
            servers = arranged(servers + fresh)
            viewModelScope.launch { _state.emit(State.ServersAdded(servers)) }
        }
    }

    /**
     * True while the playing stream was picked by the app (top of the list, saved, or the next one after
     * a failure) rather than by hand: when it fails, the next stream of the list is started on its own.
     */
    @Volatile
    private var autoChain = false

    private fun getServers(videoType: Video.Type, id: String) = viewModelScope.launch(Dispatchers.IO) {
        Log.d(TAG, "Loading servers for id: $id")
        _state.emit(State.LoadingServers)
        try {
            val provider = UserPreferences.currentProvider!!
            // The addons are asked at the same time as the provider, not after it.
            val listedJob = viewModelScope.async(Dispatchers.IO) { streamList(videoType) }
            val prefetched = NextEpisodePrefetch.take(id, provider.name)
            val baseJob = viewModelScope.async(Dispatchers.IO) {
                prefetched?.servers ?: runCatching { provider.getServers(id, videoType) }.getOrDefault(emptyList())
            }
            // Stremio-style: a stream picked by hand plays; otherwise the top of the viewer's filtered stream
            // list does. Nothing is raced or switched behind the viewer's back. The rest of the list, in the
            // same order, is what "Try next stream" walks through.
            val picked = com.streamflixreborn.streamflix.torrent.TorrentChoice.take(id)
            // Resuming: the exact stream that played last time starts at once; the addons are only
            // waited for if it no longer works.
            // A provider server (VixSrc, 720p) the app only fell back to is not resumed: the addons are asked
            // again. One picked by hand, an addon stream or a torrent starts straight away.
            val savedEntry = if (picked == null) LastStreams.saved(StreamFlixApp.instance, lastStreamKey) else null
            val saved = savedEntry?.takeIf { it.byHand || it.server.id.startsWith("addon:") || it.server.id.startsWith("torrent:") }?.server
            resumedByHand = savedEntry?.byHand == true && saved != null
            if (saved != null) {
                StartTimeline.mark("resuming on the saved stream ${saved.name}")
                autoChain = true
                val base = withTimeoutOrNull(BASE_GRACE_MS) { baseJob.await() }
                    ?: emptyList<Video.Server>().also { viewModelScope.launch(Dispatchers.IO) { addLate(baseJob.await(), "provider answered", fromProvider = true) } }
                baseIds = baseIds + base.map { it.id }
                chosenTorrentId = saved.id
                chosenTorrentName = saved.name
                resumedId = saved.id
                resumeFallback = listedJob
                viewModelScope.launch(Dispatchers.IO) {
                    val listedLate = runCatching { listedJob.await() }.getOrDefault(emptyList())
                    addLate(listedLate, "addons answered")
                }
                val servers = listOf(saved) + base.filterNot { it.id == saved.id }
                _state.emit(State.SuccessLoadingServers(servers))
                return@launch
            }
            val listed = listedJob.await()
            // With a good web stream to start on, the provider's own list (720p at best) is not waited for.
            val base = if (listedGood.isNotEmpty() && picked == null) {
                withTimeoutOrNull(BASE_GRACE_MS) { baseJob.await() }
                    ?: emptyList<Video.Server>().also { viewModelScope.launch(Dispatchers.IO) { addLate(baseJob.await(), "provider answered", fromProvider = true) } }
            } else baseJob.await()
            baseIds = baseIds + base.map { it.id }
            // Resuming: the stream that played this title last time, matched by name (web links change).
            val last = StickyServers.get(StreamFlixApp.instance, stickyKey)
            val lastKey = last?.let { com.streamflixreborn.streamflix.torrent.StremioAddons.sameStream(it) }
            val previous = last?.let { name ->
                (listed + base).firstOrNull { it.name == name }
                    ?: (listed + base).firstOrNull { com.streamflixreborn.streamflix.torrent.StremioAddons.sameStream(it.name) == lastKey }
            }
            // Not picked by hand: the first good web stream starts (quick, 1080p or more). The title's last
            // server is kept when it is one of those, or when there is no good web stream at all.
            val firstGood = bestFirst(listed.filter { it.id in listedGood }).firstOrNull()
            val previousOk = previous?.takeIf { p -> p.id in listedGood || firstGood == null }
            val chosen = picked ?: previousOk ?: firstGood ?: listed.firstOrNull()
            autoChain = picked == null
            chosenTorrentId = chosen?.id
            chosenTorrentName = chosen?.name
            val ordered = (listOfNotNull(chosen) + listed).distinctBy { it.id }
            val servers = ordered + base.filterNot { b -> ordered.any { it.id == b.id } }
            if (servers.isEmpty()) throw Exception("No servers found")
            prefetched?.resolved?.forEach { (serverId, video) -> resolved[serverId] = Resolved(video, prefetched.createdAt) }

            Log.i(TAG, "[SERVERS LIST] -> Provider: ${provider.name}, prefetched=${prefetched != null}")
            Log.i(TAG, "[SERVERS LIST] -> Found ${servers.size} servers: ${servers.joinToString { it.name }}")
            StartTimeline.mark("servers listed: ${servers.size}${if (prefetched != null) " (prepared ahead: ${prefetched.resolved.size} already resolved)" else ""}")
            _state.emit(State.SuccessLoadingServers(servers))
        } catch (e: Exception) {
            StartTimeline.finish("no servers: ${e.message}")
            Log.e(TAG, "Loading servers failed: ", e)
            _state.emit(State.FailedLoadingServers(e))
        }
    }

    /**
     * Resolves servers in parallel (best ranked first) and starts the best-ranked one that
     * resolved. The others stay available for failover.
     */
    fun startPlayback(servers: List<Video.Server>, preferredServerName: String?) {
        if (servers.isEmpty()) return
        val merged = arranged(servers + lateListed)
        this.servers = merged
        // Streams that came in before playback started still have to reach the picker.
        if (merged.size > servers.size) viewModelScope.launch { _state.emit(State.ServersAdded(merged)) }
        val sticky = StickyServers.get(StreamFlixApp.instance, stickyKey)
        stickyName = sticky
        ranked = ServerRanker.rank(servers, preferredName = chosenTorrentName ?: preferredServerName, stickyName = sticky)
        failedIds.clear()
        wrongAudio.clear()
        // A torrent the viewer picked by hand is pinned like any manual choice.
        manualServerId = chosenTorrentId?.takeIf { id -> servers.any { it.id == id } }
        val rankedFor = chosenTorrentName ?: preferredServerName
        chosenTorrentId = null
        chosenTorrentName = null
        Log.d(TAG, "ranked servers (preferred=$preferredServerName, sticky=$sticky): ${ranked.joinToString { it.name }}")
        rankPreference = rankedFor
        val pinned = manualServerId?.let { pin -> servers.firstOrNull { it.id == pin } }
        if (pinned != null) {
            // Exactly the chosen stream, nothing raced next to it.
            launchPlayback { playChosen(pinned) }
            return
        }
        watchForLateAddons()

        val results = Channel<Pair<Int, Video?>>(Channel.UNLIMITED)
        resolutionJob?.cancel()
        resolutionJob = launchResolutions(ranked, results)
        launchPlayback { pickFirst(ranked, results) }
    }

    private var rankPreference: String? = null
    private var lateJob: Job? = null
    private var lateWatched = false
    private var firstPlayAt = 0L

    /**
     * PenguPlay (and any other addon) can answer after the list was shown. This keeps asking in the
     * background; when it answers, its servers are added to the picker, and if the film has only just
     * begun on something else, playback moves to Cinejoy Sirius (position kept).
     */
    private fun watchForLateAddons() {
        if (lateWatched) return
        lateWatched = true
        val type = videoType
        lateJob = viewModelScope.launch(Dispatchers.IO) {
            val addons = com.streamflixreborn.streamflix.torrent.StremioAddons
            if (addons.configured().isEmpty() || servers.any { addons.isAddonServer(it) }) return@launch
            val late = runCatching {
                withTimeoutOrNull(addons.LATE_PATIENCE_MS) { com.streamflixreborn.streamflix.torrent.StremioAddons.Servers(patienceMs = addons.LATE_PATIENCE_MS).servers(type) }
            }.getOrNull().orEmpty().filterNot { late -> servers.any { it.id == late.id } }
            if (late.isEmpty()) return@launch
            Log.i(TAG, "late join: ${late.size} addon servers arrived: ${late.joinToString { it.name }}")
            servers = servers + late
            ranked = ServerRanker.rank(servers, preferredName = rankPreference, stickyName = stickyName)
            _state.emit(State.ServersAdded(servers))
            // Only a film that has just begun is moved; one the viewer settled into is left alone.
            val best = ranked.firstOrNull { ServerRanker.siriusTier(it, null) < 2 } ?: return@launch
            val settled = firstPlayAt != 0L && SystemClock.elapsedRealtime() - firstPlayAt > LATE_SWITCH_WINDOW_MS
            if (manualServerId != null || settled || currentServerId == best.id || best.id in failedIds) return@launch
            val video = cachedVideo(best) ?: resolve(best) ?: return@launch
            playbackMutex.withLock {
                if (manualServerId == null && currentServerId != best.id) {
                    Log.i(TAG, "late join: moving to ${best.name}")
                    emitSuccess(video, best, failover = true)
                }
            }
        }
    }

    /** Manual server choice from the player settings. */
    fun getVideo(server: Video.Server, auto: Boolean = false) {
        autoChain = auto
        if (ranked.isEmpty()) {
            servers = listOf(server)
            ranked = servers
        }
        failedIds.remove(server.id)
        manualServerId = server.id
        upgradeJob?.cancel()
        launchPlayback { playChosen(server) }
    }

    /**
     * A server picked by hand. If it doesn't resolve while something is already playing, that keeps
     * playing and the user is told; moving on to another server they didn't pick would be confusing.
     */
    private suspend fun playChosen(server: Video.Server) {
        lastChosenId = server.id
        loadingStep = StreamFlixApp.instance.getString(R.string.player_step_starting, server.name)
        val cached = cachedVideo(server)
        if (cached == null) _state.emit(State.LoadingVideo(server))
        // Chosen by the viewer: played whatever its audio languages are (no language gate here).
        val video = cached ?: resolveRaw(server)?.also { resolved[server.id] = Resolved(it) }
        if (video != null) {
            emitSuccess(video, server, failover = false)
            return
        }
        if (activeServerId == null && fallBackFromSaved(server)) return
        failedIds += server.id
        if (activeServerId != null) {
            _state.emit(State.ChoiceUnavailable(server))
            return
        }
        if (autoChain) {
            StartTimeline.mark("${server.name} could not be opened; trying the next stream")
            advance(server)
            return
        }
        // Picked by hand: nothing else is started on its own; the viewer is told and can try the next stream.
        StartTimeline.finish("${server.name} could not be opened: ${lastError?.message ?: "no answer"}")
        _state.emit(State.ManualServerFailed(server))
    }

    /** The app's own choice failed: the next stream of the list that has not failed starts, on its own. */
    private fun advance(after: Video.Server) {
        val next = nextAuto(after)
        val pending = slowerAddons
        if ((next == null || next.id !in listedGood) && pending != null && pending.isActive) {
            // No 1080p web stream left, but some addons are still answering: wait for them a little
            // rather than dropping to the provider's 720p.
            StartTimeline.mark("no good stream left; waiting up to ${SLOWER_WAIT_MS} ms for the slower addons")
            viewModelScope.launch(Dispatchers.IO) {
                withTimeoutOrNull(SLOWER_WAIT_MS) { pending.join() }
                if (autoChain) advanceTo(after, nextAuto(after))
            }
            return
        }
        advanceTo(after, next)
    }

    /**
     * The stream the app moves to on its own: a good web stream (1080p or more) before anything else,
     * preferably from an addon none of whose streams has failed yet (one dead host link means its twin
     * is often dead too), then the rest in list order, the provider's servers last.
     */
    private fun nextAuto(after: Video.Server, skip: (Video.Server) -> Boolean = { false }): Video.Server? {
        servers = arranged(servers + lateListed)
        val pool = servers.filter { it.id !in failedIds && it.id != after.id && !skip(it) }
        fun addonOf(s: Video.Server) = s.name.substringBefore(' ')
        val failedAddons = servers.filter { it.id in failedIds || it.id == after.id }.map(::addonOf).toSet()
        val good = bestFirst(pool.filter { it.id in listedGood })
        return good.firstOrNull { addonOf(it) !in failedAddons } ?: good.firstOrNull() ?: pool.firstOrNull()
    }

    private fun advanceTo(after: Video.Server, next: Video.Server?) {
        if (next == null) {
            StartTimeline.finish("no stream left to try")
            viewModelScope.launch { _state.emit(State.ManualServerFailed(after)) }
            return
        }
        ranked = (ranked + next).distinctBy { it.id }
        getVideo(next, auto = true)
    }

    /** The next stream of the list after [after] (or the current one) that has not failed yet. */
    fun tryNext(after: Video.Server?) {
        servers = (servers + lateListed).distinctBy { it.id }
        val fromId = after?.id ?: lastChosenId ?: currentServerId
        val start = servers.indexOfFirst { it.id == fromId }
        val next = servers.drop(start + 1).firstOrNull { it.id !in failedIds } ?: run {
            viewModelScope.launch { _state.emit(State.FailedLoadingVideo(Exception("No more streams"), after ?: servers.last())) }
            return
        }
        getVideo(next)
    }

    @Volatile
    private var lastChosenId: String? = null

    /** Whether [server] was picked by hand and so must not be switched away from automatically. */
    fun isPinned(server: Video.Server): Boolean = server.id == manualServerId

    /** A hand-picked server failed and nothing was left playing: carry on with the best of the rest. */
    fun continueAfterFailedChoice() {
        manualServerId = null
        launchPlayback { playWithFailover(null, failover = true) }
    }

    /** The player failed on [server] (fatal error): continue with the next server. */
    fun onPlaybackFailed(server: Video.Server?) {
        val failedId = server?.id ?: currentServerId ?: return
        if (failedId != currentServerId) return
        if (failedId == offlineServer?.id) {
            // The downloaded copy is unreadable: fall back to streaming.
            Log.w(TAG, "offline playback failed, loading servers")
            offlineServer = null
            currentServerId = null
            getServers(videoType, id)
            return
        }
        val failed = server ?: ranked.firstOrNull { it.id == failedId }
        // A link the app just got that fails before ever playing is dead, not expired: asking every addon
        // again would only hold up the next stream.
        val neverPlayed = autoChain && activeServerId == null && failed?.id != resumedId
        if (failed != null && !neverPlayed && com.streamflixreborn.streamflix.torrent.StremioAddons.isAddonServer(failed) && retriedAddon.add(failed.id)) {
            // Addon links expire: ask the addon again and carry on from the same spot with a new link.
            val old = resolved[failedId]?.video ?: com.streamflixreborn.streamflix.torrent.StremioAddons.videoFor(failed)
            viewModelScope.launch {
                Log.w(TAG, "${failed.name} failed; link now answers ${com.streamflixreborn.streamflix.torrent.StremioAddons.diagnose(old)}")
                val fresh = runCatching { com.streamflixreborn.streamflix.torrent.StremioAddons.freshLinks(videoType) }.getOrDefault(emptyMap())
                ranked.filter { com.streamflixreborn.streamflix.torrent.StremioAddons.isAddonServer(it) }.forEach { s ->
                    fresh[com.streamflixreborn.streamflix.torrent.StremioAddons.sameStream(s.name)]?.let { resolved[s.id] = Resolved(it) }
                }
                val again = fresh[com.streamflixreborn.streamflix.torrent.StremioAddons.sameStream(failed.name)]
                if (currentServerId != failedId) return@launch
                if (again != null && again.source != old.source) {
                    Log.i(TAG, "${failed.name}: retrying with a fresh link")
                    emitSuccess(again, failed, failover = true)
                } else {
                    Log.w(TAG, "${failed.name}: no fresh link")
                    afterFailure(failedId, failed)
                }
            }
            return
        }
        afterFailure(failedId, server)
    }

    /** Ids of addon servers already retried with a fresh link; once each, so a dead stream can't loop. */
    private val retriedAddon = mutableSetOf<String>()

    private fun afterFailure(failedId: String, server: Video.Server?) {
        if (failedId == manualServerId) {
            // Picked by hand: stay on it and let the viewer decide what to try next.
            val chosen = server ?: ranked.firstOrNull { it.id == failedId } ?: return
            if (chosen.id == resumedId) {
                launchPlayback { if (!fallBackFromSaved(chosen)) _state.emit(State.ManualServerFailed(chosen)) }
                return
            }
            if (autoChain) {
                failedIds += chosen.id
                resolved.remove(chosen.id)
                StartTimeline.mark("${chosen.name} failed in the player; trying the next stream")
                advance(chosen)
                return
            }
            Log.w(TAG, "${chosen.name} failed, but it was picked by hand; not switching")
            StartTimeline.finish("${chosen.name} failed in the player")
            viewModelScope.launch { _state.emit(State.ManualServerFailed(chosen)) }
            return
        }
        failedIds += failedId
        resolved.remove(failedId)
        currentServerId = null
        launchPlayback { playWithFailover(null, failover = true) }
    }

    /** Stream keys (by [StremioAddons.sameStream]) that played a short notice instead of this title. */
    private val noticeKeys: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /**
     * [server] played a short "no proper streams" notice instead of the video. Not a choice to keep:
     * it is crossed off (with its other copies), forgotten for resuming, and the next stream plays,
     * even when it was the top of the list or the saved one.
     */
    fun onNoticeVideo(server: Video.Server, durationMs: Long) {
        if (server.id != currentServerId) return
        val addons = com.streamflixreborn.streamflix.torrent.StremioAddons
        StartTimeline.mark("${server.name} played a ${durationMs / 1000} s notice, not the video; trying the next stream")
        Log.w(TAG, "${server.name}: ${durationMs / 1000} s notice instead of the video")
        failedIds += server.id
        resolved.remove(server.id)
        noticeKeys += addons.sameStream(server.name)
        if (LastStreams.get(StreamFlixApp.instance, lastStreamKey)?.id == server.id || resumedId == server.id) {
            LastStreams.forget(StreamFlixApp.instance, lastStreamKey)
        }
        val pending = resumeFallback.takeIf { resumedId == server.id }
        resumedId = null
        resumeFallback = null
        manualServerId = null
        currentServerId = null
        viewModelScope.launch(Dispatchers.IO) {
            if (pending != null) {
                loadingStep = StreamFlixApp.instance.getString(R.string.player_step_asking)
                lateListed = runCatching { pending.await() }.getOrDefault(emptyList())
            }
            val next = nextAuto(server) { addons.sameStream(it.name) in noticeKeys }
            if (next == null) {
                StartTimeline.finish("no stream left after the notice")
                _state.emit(State.FailedLoadingVideo(Exception("No more streams"), server))
                return@launch
            }
            ranked = (ranked + next).distinctBy { it.id }
            getVideo(next, auto = true)
        }
    }

    /** [server] is playing fine; remember it for this title. */
    fun onPlaybackStarted(server: Video.Server) {
        if (firstPlayAt == 0L) firstPlayAt = SystemClock.elapsedRealtime()
        // Later buffering must not keep saying "Starting ...".
        loadingStep = null
        StartTimeline.finish("first picture on ${server.name}")
        activeServerId = server.id
        (videoType as? Video.Type.Episode)?.let { ep ->
            listedGroups[server.id]?.takeIf { it.isNotEmpty() }?.let { bingeGroups[ep.tvShow.id] = it }
        }
        resolved[server.id]?.video?.let { activeVideo = it }
        if (server.id == offlineServer?.id) return
        // Torrents too: whatever played this title last is what it starts with next time.
        StickyServers.put(StreamFlixApp.instance, stickyKey, server.name)
        // And the exact stream, so resuming does not have to ask the addons again.
        val playing = resolved[server.id]?.video ?: server.video
        val byHand = !autoChain || (server.id == resumedId && resumedByHand)
        LastStreams.put(StreamFlixApp.instance, lastStreamKey, server, playing, byHand)
    }

    /**
     * The background switch to [candidate] could not be completed; [previous] is still on screen.
     * The candidate is crossed off, and the search for a sharper source goes on from the one playing.
     */
    fun onSwitchFailed(candidate: Video.Server, previous: Video.Server?) {
        failedIds += candidate.id
        resolved.remove(candidate.id)
        if (currentServerId != candidate.id) return
        if (previous == null) {
            currentServerId = null
            return
        }
        currentServerId = previous.id
        QualityMemory.currentServer = previous.name
        if (previous.id == manualServerId) return
        activeVideo?.let { startQualityUpgrade(it, previous) }
    }

    /** Resolves the next episode's servers ahead of time (called at ~90 % progress). */
    fun prefetchNextEpisode(episode: Video.Type.Episode, preferredServerName: String?) {
        val provider = UserPreferences.currentProvider ?: return
        if (prefetchJob?.isActive == true || NextEpisodePrefetch.isPrepared(episode.id, provider.name)) return
        // The addons too (PenguPlay can take 10 s to answer): the answer is kept, so the next
        // episode's stream list is there at once instead of being waited for.
        val addons = com.streamflixreborn.streamflix.torrent.StremioAddons
        if (addons.configured().isNotEmpty() || UserPreferences.torrentEnabled) {
            viewModelScope.launch(Dispatchers.IO) {
                runCatching { addons.offers(episode, includeTorrentio = UserPreferences.torrentEnabled, patienceMs = NEXT_ADDONS_PATIENCE_MS) }
                    .onSuccess { offers -> Log.d(TAG, "next episode: addons answered (${offers.joinToString { "${it.addon} ${it.streams.size}" }})") }
            }
        }
        prefetchJob = viewModelScope.launch(Dispatchers.IO) {
            val servers = try {
                provider.getServers(episode.id, episode)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "next episode prefetch: servers failed", e)
                return@launch
            }
            if (servers.isEmpty()) return@launch
            val sticky = StickyServers.get(StreamFlixApp.instance, StickyServers.key(provider, episode))
            val order = ServerRanker.rank(servers, preferredName = preferredServerName, stickyName = sticky)
            val prepared = mutableMapOf<String, Video>()
            for (server in order.take(PREFETCH_ATTEMPTS)) {
                val video = resolveRaw(server) ?: continue
                prepared[server.id] = video
                break
            }
            NextEpisodePrefetch.put(NextEpisodePrefetch.Entry(episode.id, provider.name, servers, prepared))
            Log.d(TAG, "next episode prefetched: ${servers.size} servers, ${prepared.size} resolved")
        }
    }

    private fun launchPlayback(block: suspend () -> Unit) {
        playbackJob?.cancel()
        playbackJob = viewModelScope.launch(Dispatchers.IO) {
            playbackMutex.withLock { block() }
        }
    }

    private fun launchResolutions(order: List<Video.Server>, results: Channel<Pair<Int, Video?>>): Job =
        viewModelScope.launch(Dispatchers.IO) {
            val semaphore = Semaphore(MAX_PARALLEL_RESOLUTIONS)
            val successes = AtomicInteger(0)
            order.forEachIndexed { index, server ->
                cachedVideo(server)?.let {
                    successes.incrementAndGet()
                    results.trySend(index to it)
                    return@forEachIndexed
                }
                launch {
                    semaphore.withPermit {
                        // Enough backups are ready; the rest is resolved on demand.
                        if (successes.get() >= MAX_PRERESOLVED) {
                            results.trySend(index to null)
                            return@withPermit
                        }
                        val video = resolve(server)
                        if (video != null) successes.incrementAndGet() else failedIds += server.id
                        results.trySend(index to video)
                    }
                }
            }
        }

    /** The server this title played on last time; a remembered torrent isn't held back like other torrents. */
    private var stickyName: String? = null

    private fun deferred(server: Video.Server) =
        ServerRanker.isTorrentServer(server.name) && !server.name.equals(stickyName, ignoreCase = true)

    private suspend fun pickFirst(order: List<Video.Server>, results: Channel<Pair<Int, Video?>>) {
        _state.emit(State.LoadingVideo(order.first()))
        val done = BooleanArray(order.size)
        val videos = arrayOfNulls<Video>(order.size)
        var graceDeadline = 0L

        while (true) {
            coroutineContext.ensureActive()
            // A torrent "resolves" instantly but takes far longer to start, so it only opens when no web server can.
            val webPending = order.indices.any { !done[it] && !deferred(order[it]) }
            val best = videos.indices.firstOrNull { videos[it] != null && (!webPending || !deferred(order[it])) } ?: -1
            if (best >= 0) {
                val higherRankedDone = (0 until best).all { done[it] }
                val now = SystemClock.elapsedRealtime()
                if (graceDeadline == 0L) graceDeadline = now + PICK_GRACE_MS
                // Quality differs per title, so the first answer is not picked until there are a few to compare.
                // The remembered server needs no comparison: it is what the viewer settled on.
                // Cinejoy Sirius starts straight away too: a quick test often can't reach it in time, and
                // losing the test used to start a weaker server and switch to Sirius seconds later.
                // A server already seen playing full HD is trusted too: the quality upgrade still corrects it later.
                val trusted = order[best].name.equals(stickyName, ignoreCase = true) || ServerRanker.siriusTier(order[best], null) < 2 ||
                    (QualityMemory.height(order[best].name) ?: 0) >= FULL_HD
                val enough = videos.indices.count { videos[it] != null && !ServerRanker.isTorrentServer(order[it].name) } >= MIN_TO_COMPARE ||
                    !webPending || trusted
                if ((higherRankedDone && enough) || now >= graceDeadline) {
                    val pick = if (trusted) best else chooseByMeasurement(order, videos) ?: best
                    emitSuccess(videos[pick]!!, order[pick], failover = false)
                    return
                }
            } else if (done.all { it }) {
                // Everything was tried; anything skipped is retried sequentially.
                playWithFailover(null, failover = false)
                return
            }

            val next = if (graceDeadline == 0L) {
                results.receive()
            } else {
                withTimeoutOrNull((graceDeadline - SystemClock.elapsedRealtime()).coerceAtLeast(1L)) {
                    results.receive()
                } ?: continue
            }
            done[next.first] = true
            videos[next.first] = next.second
        }
    }

    /**
     * Samples the resolved candidates (best ranked first, a few at most) in parallel and returns the
     * index of the one that can really deliver full HD; null keeps the ranking's choice.
     */
    private suspend fun chooseByMeasurement(order: List<Video.Server>, videos: Array<Video?>): Int? {
        val candidates = videos.indices
            .filter { videos[it] != null && !ServerRanker.isTorrentServer(order[it].name) }
            .take(PROBE_CANDIDATES)
        if (candidates.size < 2) return null
        val started = SystemClock.elapsedRealtime()
        val results = ArrayList<Pair<Int, SourceProbe.Result?>>()
        coroutineScope {
            val done = Channel<Pair<Int, SourceProbe.Result?>>(Channel.UNLIMITED)
            candidates.forEach { index -> launch(Dispatchers.IO) { done.send(index to SourceProbe.measure(videos[index]!!)) } }
            var deadline = started + MEASURE_MAX_MS
            while (results.size < candidates.size) {
                val remaining = deadline - SystemClock.elapsedRealtime()
                if (remaining <= 0) break
                val next = withTimeoutOrNull(remaining) { done.receive() } ?: break
                results += next
                // A full-HD stream the link sustains is good enough; give the others a moment, not seconds.
                if (next.second?.let { it.height >= 1000 && it.sustainable } == true) {
                    deadline = minOf(deadline, SystemClock.elapsedRealtime() + MEASURE_GRACE_MS)
                }
            }
            coroutineContext.cancelChildren()
        }
        val best = SourceProbe.pickBest(results.map { (index, result) -> index to result })
        Log.d(TAG, "measured ${results.joinToString { (i, r) -> "${order[i].name}=${r?.speedMbps?.let { "%.1f".format(it) } ?: "?"}Mbps@${r?.height ?: "?"}p" }} in ${SystemClock.elapsedRealtime() - started} ms -> ${best?.let { order[it].name }}")
        return best
    }

    private suspend fun playWithFailover(first: Video.Server?, failover: Boolean) {
        var candidate = first ?: nextCandidate()
        var isFailover = failover
        var lastTried = first
        while (candidate != null) {
            coroutineContext.ensureActive()
            lastTried = candidate
            val cached = cachedVideo(candidate)
            if (cached == null) _state.emit(State.LoadingVideo(candidate))
            val video = cached ?: resolve(candidate)
            if (video != null) {
                emitSuccess(video, candidate, isFailover)
                return
            }
            failedIds += candidate.id
            isFailover = true
            candidate = nextCandidate()
        }
        // Nothing else worked: a wrong-language stream still beats no picture.
        ranked.firstOrNull { it.id in wrongAudio && cachedVideo(it) != null }?.let { server ->
            wrongAudio -= server.id
            emitSuccess(cachedVideo(server)!!, server, isFailover)
            return
        }
        val server = lastTried ?: ranked.lastOrNull() ?: servers.lastOrNull() ?: return
        _state.emit(State.FailedLoadingVideo(lastError ?: Exception("All servers failed"), server))
    }

    /** Next untried server, preferring ones that are already resolved. */
    private fun nextCandidate(): Video.Server? {
        val remaining = ranked.filter { it.id !in failedIds && it.id != currentServerId && it.id != activeServerId }
        return remaining.firstOrNull { cachedVideo(it) != null } ?: remaining.firstOrNull()
    }

    private fun cachedVideo(server: Video.Server): Video? =
        resolved[server.id]?.takeIf { it.isFresh }?.video

    private suspend fun emitSuccess(video: Video, server: Video.Server, failover: Boolean) {
        currentServerId = server.id
        QualityMemory.currentServer = server.name
        Log.d(TAG, "playing ${server.name} (failover=$failover)")
        StartTimeline.mark("starting on ${server.name}${if (failover) " (failover)" else ""}")
        _state.emit(State.SuccessLoadingVideo(prepareVideo(video), server, failover))
        startQualityUpgrade(video, server)
    }

    /**
     * Picks the best picture automatically: if the server that started is below full HD, look at
     * the other servers' playlists and move to one that offers 1080p, keeping the position.
     */
    private fun startQualityUpgrade(playing: Video, server: Video.Server) {
        upgradeJob?.cancel()
        if (server.id == offlineServer?.id || server.id == manualServerId) return
        upgradeJob = viewModelScope.launch(Dispatchers.IO) {
            // Let playback settle first; the projector has one weak CPU cluster.
            kotlinx.coroutines.delay(UPGRADE_DELAY_MS)
            val prober = ProviderHealthChecker(providers = emptyList())
            Log.d(TAG, "upgrade check: probing ${server.name}")
            // Nothing stated in the playlist: go by the real picture. A bitrate guess takes 1080p HEVC for 720p.
            val known = withTimeoutOrNull(PROBE_TIMEOUT_MS) { prober.declaredHeight(playing) } ?: decodedHeight(server.name)
            QualityMemory.hint(server.name, known)
            val current = known ?: withTimeoutOrNull(PROBE_TIMEOUT_MS) { prober.probeHeight(playing) }
            if (current != null && current >= FULL_HD) return@launch
            // Below the minimum (or unreadable): no probe or time limit, every source gets its turn.
            val minHeight = UserPreferences.minQualityHeight
            val strict = minHeight > 0 && (current == null || current < minHeight)
            // Adaptive Videasy streams reach their top rung on their own; an unreadable playlist is no reason to churn.
            if (current == null && ServerRanker.isVideasy(server.name)) return@launch
            val deadline = if (strict) Long.MAX_VALUE else SystemClock.elapsedRealtime() + UPGRADE_WINDOW_MS
            var probes = 0
            // Ones already resolved come first (instant), then the torrents, which are the free 1080p
            // most titles have; web servers still unanswered can take 12 s each, so they wait.
            val web = ranked.filterNot { ServerRanker.isTorrentServer(it.name) }
            val order = web.filter { cachedVideo(it) != null } +
                ranked.filter { ServerRanker.isTorrentServer(it.name) } +
                web.filter { cachedVideo(it) == null }
            Log.d(TAG, "upgrade check: playing ${server.name} at ${current ?: "?"}p, ${order.size} candidates")
            for (candidate in order) {
                val torrent = ServerRanker.isTorrentServer(candidate.name)
                if (!torrent && (SystemClock.elapsedRealtime() > deadline || (!strict && probes >= UPGRADE_MAX_PROBES))) continue
                if (torrent && !UserPreferences.torrentEnabled) continue
                if (candidate.id == server.id || candidate.id in failedIds) continue
                // Quality differs per title, so while below the minimum another title's result is no reason to skip.
                if (!strict && QualityMemory.height(candidate.name)?.let { it in 1 until FULL_HD } == true) continue
                val video = cachedVideo(candidate) ?: resolve(candidate) ?: continue
                if (!torrent) probes++
                // Web probes that take longer than this are not worth waiting for; torrents are checked by swarm.
                val declared = if (torrent) prober.declaredHeight(video) else withTimeoutOrNull(PROBE_TIMEOUT_MS) { prober.declaredHeight(video) }
                QualityMemory.hint(candidate.name, declared)
                val height = declared ?: withTimeoutOrNull(PROBE_TIMEOUT_MS) { prober.probeHeight(video) }
                // A torrent is only worth switching to when its swarm is alive; check before cutting the picture.
                if (TorrentSpec.isTorrentUri(video.source) && height != null && height >= FULL_HD) {
                    val spec = TorrentSpec.parse(video.source)
                    val alive = spec != null && withTimeoutOrNull(TORRENT_PREWARM_MS) {
                        kotlinx.coroutines.runInterruptible { TorrentEngine.prewarm(spec, TORRENT_PREWARM_MS / 2) }
                    } == true
                    Log.d(TAG, "upgrade probe: ${candidate.name} swarm alive=$alive")
                    if (!alive) {
                        failedIds += candidate.id
                        continue
                    }
                }
                Log.d(TAG, "upgrade probe: ${candidate.name} -> ${height ?: "?"}p (playing ${current ?: "?"}p)")
                // Full HD is the goal, but anything under 720p moves up at once; the search carries on from there.
                val stepUp = current != null && current < HD && height != null && height >= HD
                if (height != null && (height >= FULL_HD || stepUp) && height > (current ?: 0)) {
                    if (currentServerId != server.id) return@launch
                    playbackMutex.withLock { emitSuccess(video, candidate, failover = true) }
                    return@launch
                }
            }
            // Every source was looked at and none has the minimum: tell the viewer why it stays soft.
            if (strict && current != null && currentServerId == server.id) _lowQuality.tryEmit(minHeight to current)
        }
    }

    /** Waits briefly for the first frame's format of the stream that just started. */
    private suspend fun decodedHeight(serverName: String): Int? = withTimeoutOrNull(DECODE_WAIT_MS) {
        var height = QualityMemory.decodedHeight(serverName)
        while (height == null) {
            kotlinx.coroutines.delay(250)
            height = QualityMemory.decodedHeight(serverName)
        }
        height
    }

    private suspend fun resolve(server: Video.Server): Video? {
        val video = resolveRaw(server) ?: return null
        resolved[server.id] = Resolved(video)
        // A stream dubbed only in languages the user doesn't speak waits behind the others.
        if (AudioGate.lacksSpokenAudio(video, UserPreferences.spokenLanguages)) {
            Log.w(TAG, "${server.name}: no audio in a spoken language, trying others first")
            wrongAudio += server.id
            return null
        }
        return video
    }

    private suspend fun resolveRaw(server: Video.Server): Video? {
        val started = SystemClock.elapsedRealtime()
        return try {
            val video = withTimeout(RESOLVE_TIMEOUT_MS) {
                UserPreferences.currentProvider!!.getVideo(server)
            }
            if (video.source.isEmpty()) throw Exception("No source found")
            Log.d(TAG, "resolved ${server.name} in ${SystemClock.elapsedRealtime() - started} ms")
            StartTimeline.mark("resolved ${server.name} (${SystemClock.elapsedRealtime() - started} ms)")
            video
        } catch (e: TimeoutCancellationException) {
            Log.w(TAG, "resolving ${server.name} timed out")
            lastError = Exception("${server.name}: timeout")
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "resolving ${server.name} failed: ${e.message}")
            lastError = e
            null
        }
    }

    /**
     * Drops sideloaded subtitles in languages the user doesn't speak (they are all downloaded
     * when the player prepares) and pre-selects the last used subtitle.
     */
    private fun prepareVideo(video: Video): Video {
        val subtitles = if (UserPreferences.showAllTrackLanguages) {
            video.subtitles
        } else {
            val spoken = UserPreferences.spokenLanguages
            video.subtitles.filter {
                it.initialDefault || LanguageMatcher.isSpoken(LanguageMatcher.normalize(it.label), spoken)
            }
        }
        if (subtitles.size != video.subtitles.size) {
            Log.d(TAG, "kept ${subtitles.size}/${video.subtitles.size} sideloaded subtitles")
        }

        // If the provider didn't mark a default subtitle, pre-select the last one the user chose.
        val currentProviderLang = UserPreferences.currentProvider?.language ?: ""
        val hasDefaultAlready = subtitles.any { it.default }
        if (!hasDefaultAlready && currentProviderLang != "es") {
            if (!(video.useServerSubtitleSetting && UserPreferences.serverAutoSubtitlesDisabled)) {
                subtitles
                    // A subtitle service's file matched by title only is never pre-selected: the file's
                    // own subtitles, or one picked for this release, are in sync.
                    .firstOrNull {
                        !com.streamflixreborn.streamflix.torrent.StremioSubtitles.isAddonLabel(it.label) &&
                            it.label.startsWith(UserPreferences.subtitleName ?: "")
                    }
                    ?.default = true
            }
        }
        return if (subtitles.size == video.subtitles.size) video else video.copy(subtitles = subtitles)
    }

    fun getSubtitles(videoType: Video.Type) = viewModelScope.launch(Dispatchers.IO) {
        _subtitleState.emit(SubtitleState.Loading)
        _subtitlesLoading.value = true
        val spoken = UserPreferences.spokenLanguages
        val pendingSources = AtomicInteger(3)
        fun markSourceDone() {
            if (pendingSources.decrementAndGet() <= 0) _subtitlesLoading.value = false
        }

        launch {
            try {
                val tracks = com.streamflixreborn.streamflix.torrent.StremioSubtitles.fetchTracks(videoType)
                Log.d(TAG, "StremioSubtitles: ${tracks.size} tracks")
                synchronized(subtitleLock) {
                    stremioTracks = mergeStremioTracks(stremioTracks, tracks)
                }
                rebuildSubtitleCatalog()
            } catch (e: Exception) {
                Log.w(TAG, "StremioSubtitles failed: ${e.message}")
            } finally {
                markSourceDone()
            }
        }

        launch {
            try {
                val languages = OpenSubtitles.subLanguageIds(spoken)
                val resolvedImdb = runCatching {
                    com.streamflixreborn.streamflix.torrent.TorrentImdb.resolve(videoType)
                }.getOrNull()?.takeIf { it.startsWith("tt") }
                val imdbNum = resolvedImdb?.removePrefix("tt")?.trimStart('0')

                val subtitles = when (videoType) {
                    is Video.Type.Episode -> {
                        val byImdb = imdbNum?.let {
                            runCatching {
                                OpenSubtitles.search(
                                    imdbId = it,
                                    season = videoType.season.number,
                                    episode = videoType.number,
                                    subLanguageId = languages,
                                )
                            }.getOrDefault(emptyList())
                        }.orEmpty()
                        byImdb.ifEmpty {
                            SubtitleTitleMatch.filter(
                                OpenSubtitles.search(
                                    query = videoType.tvShow.title,
                                    season = videoType.season.number,
                                    episode = videoType.number,
                                    subLanguageId = languages,
                                ),
                                title = videoType.tvShow.title,
                                year = videoType.tvShow.releaseDate,
                                imdbId = resolvedImdb,
                                series = true,
                            )
                        }
                    }
                    is Video.Type.Movie -> {
                        // The IMDb id names exactly one film; the name search (checked for the exact
                        // name and year) only runs when that finds nothing.
                        val byImdb = imdbNum?.let {
                            runCatching {
                                OpenSubtitles.search(imdbId = it, subLanguageId = languages)
                            }.getOrDefault(emptyList())
                        }.orEmpty()
                        val matched = SubtitleTitleMatch.filter(byImdb, videoType.title, videoType.releaseDate, resolvedImdb)
                        matched.ifEmpty {
                            SubtitleTitleMatch.filter(
                                OpenSubtitles.search(query = videoType.title, subLanguageId = languages),
                                videoType.title, videoType.releaseDate, resolvedImdb,
                            )
                        }
                    }
                }.sortedWith(
                    compareBy<OpenSubtitles.Subtitle> { it.languageName }
                        .thenByDescending { it.subDownloadsCnt?.toLongOrNull() ?: 0L },
                )

                Log.d(TAG, "OpenSubtitles: ${subtitles.size} results")
                synchronized(subtitleLock) { openSubtitles = subtitles }
                emitOpenSubtitles()
                rebuildSubtitleCatalog()
            } catch (e: Exception) {
                Log.e(TAG, "OpenSubtitles failed: ", e)
                _subtitleState.emit(SubtitleState.FailedOpenSubtitles(e))
            } finally {
                markSourceDone()
            }
        }

        launch {
            try {
                val subtitles = when (videoType) {
                    is Video.Type.Episode -> {
                        SubDL.search(
                            filmName = videoType.tvShow.title,
                            seasonNumber = videoType.season.number,
                            episodeNumber = videoType.number,
                            type = "tv",
                            languages = spoken,
                        )
                    }
                    is Video.Type.Movie -> {
                        SubDL.search(
                            filmName = videoType.title,
                            type = "movie",
                            languages = spoken,
                        )
                    }
                }

                Log.d(TAG, "SubDL: ${subtitles.size} results")
                synchronized(subtitleLock) { subDlSubtitles = subtitles }
                _subtitleState.emit(SubtitleState.SuccessSubDLSubtitles(subtitles))
                rebuildSubtitleCatalog()
            } catch (e: Exception) {
                Log.e(TAG, "SubDL failed: ", e)
                _subtitleState.emit(SubtitleState.FailedSubDLSubtitles(e))
            } finally {
                markSourceDone()
            }
        }
    }

    private val subtitleLock = Any()
    private var openSubtitles: List<OpenSubtitles.Subtitle>? = null
    private var stremioTracks: List<com.streamflixreborn.streamflix.torrent.StremioSubtitles.Track> = emptyList()
    private var subDlSubtitles: List<SubDL.Subtitle> = emptyList()
    private var subtitleStream: com.streamflixreborn.streamflix.fragments.player.engine.SubtitleMatch.Stream? = null
    private var subtitleStreamKey: String? = null

    private fun mergeStremioTracks(
        existing: List<com.streamflixreborn.streamflix.torrent.StremioSubtitles.Track>,
        incoming: List<com.streamflixreborn.streamflix.torrent.StremioSubtitles.Track>,
    ): List<com.streamflixreborn.streamflix.torrent.StremioSubtitles.Track> {
        val byUrl = LinkedHashMap<String, com.streamflixreborn.streamflix.torrent.StremioSubtitles.Track>()
        // Hash-matched incoming tracks go first.
        incoming.filter { it.hashMatched }.forEach { byUrl[it.url] = it }
        existing.filter { it.hashMatched }.forEach { byUrl.putIfAbsent(it.url, it) }
        incoming.filterNot { it.hashMatched }.forEach { byUrl.putIfAbsent(it.url, it) }
        existing.filterNot { it.hashMatched }.forEach { byUrl.putIfAbsent(it.url, it) }
        return byUrl.values.toList()
    }

    private fun rebuildSubtitleCatalog() {
        val (os, stremio, subdl, stream) = synchronized(subtitleLock) {
            listOf(openSubtitles, stremioTracks, subDlSubtitles, subtitleStream)
        }
        @Suppress("UNCHECKED_CAST")
        val catalog = com.streamflixreborn.streamflix.fragments.player.engine.SubtitleCatalog.build(
            openSubtitles = (os as? List<OpenSubtitles.Subtitle>).orEmpty(),
            stremioTracks = stremio as List<com.streamflixreborn.streamflix.torrent.StremioSubtitles.Track>,
            subDlSubtitles = subdl as List<SubDL.Subtitle>,
            stream = stream as? com.streamflixreborn.streamflix.fragments.player.engine.SubtitleMatch.Stream,
            spokenLanguages = UserPreferences.spokenLanguages,
        )
        _subtitleCatalog.value = catalog
    }

    /** The search results, best fit for the playing file first once that file is known. */
    private suspend fun emitOpenSubtitles() {
        val (list, stream) = synchronized(subtitleLock) { openSubtitles to subtitleStream }
        list ?: return
        if (stream == null) {
            _subtitleState.emit(SubtitleState.SuccessOpenSubtitles(list, ranked = false))
        } else {
            _subtitleState.emit(
                SubtitleState.SuccessOpenSubtitles(
                    com.streamflixreborn.streamflix.fragments.player.engine.SubtitleMatch.rank(list, stream),
                    ranked = true,
                ),
            )
        }
    }

    /**
     * The player knows what it is playing: the subtitles are ranked for this file. Direct files
     * also get their OpenSubtitles hash looked up, which finds subtitles made for exactly this
     * release, so they are in sync.
     */
    fun onStreamForSubtitles(url: String?, headers: Map<String, String>?, serverSrc: String?, fps: Float?) {
        if (url.isNullOrBlank()) return
        synchronized(subtitleLock) {
            if (subtitleStreamKey == url) return
            subtitleStreamKey = url
        }
        viewModelScope.launch(Dispatchers.IO) {
            val release = serverSrc?.let { com.streamflixreborn.streamflix.torrent.StremioAddons.releaseOf(it) }
                ?: com.streamflixreborn.streamflix.torrent.StremioAddons.releaseOf(url)
            val hashed = com.streamflixreborn.streamflix.fragments.player.engine.SubtitleMatch.movieHash(url, headers)
            val imdb = (when (val t = videoType) {
                is Video.Type.Movie -> t.imdbId
                is Video.Type.Episode -> t.tvShow.imdbId
            }?.takeIf { it.startsWith("tt") } ?: runCatching {
                com.streamflixreborn.streamflix.torrent.TorrentImdb.resolve(videoType)
            }.getOrNull())?.removePrefix("tt")?.trimStart('0')

            val exactDeferred = async {
                if (hashed == null) emptyList()
                else runCatching {
                    OpenSubtitles.search(
                        subLanguageId = OpenSubtitles.subLanguageIds(UserPreferences.spokenLanguages),
                        movieHash = hashed.first,
                        movieByteSize = hashed.second,
                    )
                }.getOrDefault(emptyList()).filter {
                    com.streamflixreborn.streamflix.fragments.player.engine.SubtitleMatch.isExact(it) &&
                        (imdb.isNullOrEmpty() || it.idMovieImdb.isNullOrEmpty() || it.idMovieImdb.trimStart('0') == imdb ||
                            it.seriesIMDBParent?.trimStart('0') == imdb)
                }
            }
            val stremioHashedDeferred = async {
                if (hashed == null && release.isNullOrBlank()) emptyList()
                else runCatching {
                    com.streamflixreborn.streamflix.torrent.StremioSubtitles.fetchTracks(
                        type = videoType,
                        videoHash = hashed?.first,
                        videoSize = hashed?.second,
                        filename = release,
                    )
                }.getOrDefault(emptyList())
            }

            val exact = exactDeferred.await()
            val stremioHashed = stremioHashedDeferred.await()
            if (hashed != null) {
                Log.d(TAG, "subtitles: ${exact.size} exact OpenSubtitles, ${stremioHashed.count { it.hashMatched }} hash-matched Stremio")
            }
            synchronized(subtitleLock) {
                if (subtitleStreamKey != url) return@launch
                subtitleStream = com.streamflixreborn.streamflix.fragments.player.engine.SubtitleMatch.Stream(release, fps, hashed?.first, hashed?.second)
                if (exact.isNotEmpty()) {
                    val ids = exact.mapNotNull { it.idSubtitleFile }.toSet()
                    openSubtitles = exact + openSubtitles.orEmpty().filter { it.idSubtitleFile !in ids }
                }
                if (stremioHashed.isNotEmpty()) {
                    stremioTracks = mergeStremioTracks(stremioTracks, stremioHashed)
                }
            }
            emitOpenSubtitles()
            rebuildSubtitleCatalog()
        }
    }

    fun downloadSubtitle(subtitle: OpenSubtitles.Subtitle) = viewModelScope.launch(Dispatchers.IO) {
        _subtitleState.emit(SubtitleState.DownloadingOpenSubtitle)
        try {
            val fps = synchronized(subtitleLock) { subtitleStream?.fps }
            val ratio = com.streamflixreborn.streamflix.fragments.player.engine.SubtitleMatch.fpsRatio(subtitle.movieFPS, fps)
            val uri = OpenSubtitles.download(subtitle, ratio)
            _subtitleState.emit(SubtitleState.SuccessDownloadingOpenSubtitle(subtitle, uri))
        } catch (e: Exception) {
            Log.e(TAG, "OpenSubtitles download failed: ", e)
            _subtitleState.emit(SubtitleState.FailedDownloadingOpenSubtitle(e, subtitle))
        }
    }

    fun downloadStremioSubtitle(track: com.streamflixreborn.streamflix.torrent.StremioSubtitles.Track) = viewModelScope.launch(Dispatchers.IO) {
        _subtitleState.emit(SubtitleState.DownloadingStremioSubtitle(track))
        try {
            val hint = track.releaseName ?: "${track.label}.srt"
            val uri = com.streamflixreborn.streamflix.torrent.StremioSubtitles.download(track.url, hint)
            _subtitleState.emit(SubtitleState.SuccessDownloadingStremioSubtitle(track, uri))
        } catch (e: Exception) {
            Log.e(TAG, "Stremio subtitle download failed: ", e)
            _subtitleState.emit(SubtitleState.FailedDownloadingStremioSubtitle(e, track))
        }
    }

    fun downloadSubDLSubtitle(subtitle: SubDL.Subtitle) = viewModelScope.launch(Dispatchers.IO) {
        _subtitleState.emit(SubtitleState.DownloadingSubDLSubtitle)
        try {
            val uri = SubDL.download(subtitle)
            _subtitleState.emit(SubtitleState.SuccessDownloadingSubDLSubtitle(subtitle, uri))
        } catch (e: Exception) {
            Log.e(TAG, "SubDL download failed: ", e)
            _subtitleState.emit(SubtitleState.FailedDownloadingSubDLSubtitle(e, subtitle))
        }
    }

    sealed class State {
        data object LoadingServers : State()
        data class SuccessLoadingServers(val servers: List<Video.Server>) : State()

        /** The addons answered after the list was shown; the full list is now [servers]. */
        data class ServersAdded(val servers: List<Video.Server>) : State()
        data class FailedLoadingServers(val error: Exception) : State()
        data class LoadingVideo(val server: Video.Server) : State()

        /** [failover] is true when this server replaces one that failed. */
        data class SuccessLoadingVideo(
            val video: Video,
            val server: Video.Server,
            val failover: Boolean = false,
        ) : State()

        /** All servers failed. */
        data class FailedLoadingVideo(val error: Exception, val server: Video.Server) : State()

        /** A server picked by hand did not work; the stream that was playing carries on. */
        data class ChoiceUnavailable(val server: Video.Server) : State()

        /** The hand-picked server stopped working; it is not replaced automatically. */
        data class ManualServerFailed(val server: Video.Server) : State()
    }

    sealed class SubtitleState {
        data object Loading : SubtitleState()
        /** [ranked]: ordered for the playing file (see [onStreamForSubtitles]). */
        data class SuccessOpenSubtitles(val subtitles: List<OpenSubtitles.Subtitle>, val ranked: Boolean = false) : SubtitleState()
        data class FailedOpenSubtitles(val error: Exception) : SubtitleState()
        data object DownloadingOpenSubtitle : SubtitleState()
        data class SuccessDownloadingOpenSubtitle(val subtitle: OpenSubtitles.Subtitle, val uri: Uri) : SubtitleState()
        data class FailedDownloadingOpenSubtitle(val error: Exception, val subtitle: OpenSubtitles.Subtitle) : SubtitleState()

        data class DownloadingStremioSubtitle(val track: com.streamflixreborn.streamflix.torrent.StremioSubtitles.Track) : SubtitleState()
        data class SuccessDownloadingStremioSubtitle(val track: com.streamflixreborn.streamflix.torrent.StremioSubtitles.Track, val uri: Uri) : SubtitleState()
        data class FailedDownloadingStremioSubtitle(val error: Exception, val track: com.streamflixreborn.streamflix.torrent.StremioSubtitles.Track) : SubtitleState()

        data class SuccessSubDLSubtitles(val subtitles: List<SubDL.Subtitle>) : SubtitleState()
        data class FailedSubDLSubtitles(val error: Exception) : SubtitleState()
        data object DownloadingSubDLSubtitle : SubtitleState()
        data class SuccessDownloadingSubDLSubtitle(val subtitle: SubDL.Subtitle, val uri: Uri) : SubtitleState()
        data class FailedDownloadingSubDLSubtitle(val error: Exception, val subtitle: SubDL.Subtitle) : SubtitleState()
    }

    companion object {
        /** Show id to the bingeGroup its last episode played on. */
        private val bingeGroups = ConcurrentHashMap<String, String>()

        private const val TAG = "PlayerViewModel"
        private const val MAX_PARALLEL_RESOLUTIONS = 4
        private const val RESOLVE_TIMEOUT_MS = 12_000L
        /** After the first server resolves, wait this long for better-ranked ones. */
        /** How long the player waits for the addons before choosing from the streams that did answer. */
        private const val STREAM_LIST_PATIENCE_MS = 45_000L
        private const val NEXT_ADDONS_PATIENCE_MS = 60_000L
        private const val FIRST_GOOD_GRACE_MS = 1_500L
        private const val FOUR_K_GRACE_MS = 5_000L
        private const val BASE_GRACE_MS = 300L
        private const val SLOWER_WAIT_MS = 10_000L
        private const val PICK_GRACE_MS = 700L
        private const val LATE_SWITCH_WINDOW_MS = 75_000L
        private const val MIN_TO_COMPARE = 3
        /** Started server + backups resolved ahead of time. */
        private const val MAX_PRERESOLVED = 3
        private const val RESOLVED_MAX_AGE_MS = 10 * 60_000L
        private const val PREFETCH_ATTEMPTS = 3
        private const val FULL_HD = 1080
        private const val HD = 720
        private const val UPGRADE_DELAY_MS = 8_000L
        private const val TORRENT_PREWARM_MS = 90_000L
        private const val UPGRADE_MAX_PROBES = 6
        /** How long after start the other servers are checked for a sharper picture. */
        private const val UPGRADE_WINDOW_MS = 45_000L
        private const val PROBE_TIMEOUT_MS = 6_000L
        private const val DECODE_WAIT_MS = 15_000L
        /** Resolved servers whose speed is sampled before choosing the one to play. */
        private const val PROBE_CANDIDATES = 4
        private const val MEASURE_MAX_MS = 2_000L
        private const val MEASURE_GRACE_MS = 600L
    }
}
