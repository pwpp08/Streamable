package com.streamflixreborn.streamflix.torrent

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.streamflixreborn.streamflix.models.Video
import com.streamflixreborn.streamflix.utils.ContainerProbe
import com.streamflixreborn.streamflix.utils.NetworkClient
import com.streamflixreborn.streamflix.utils.UserPreferences
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Stremio addons the viewer added in Settings > Sources (one manifest link per line). Each one is
 * asked for a title's streams the way Stremio asks: `<base>/stream/<type>/<imdb>.json`. Torrent
 * answers go through the same rules as Torrentio's; direct web links become servers of their own.
 */
object StremioAddons {

    data class Addon(val baseUrl: String, val name: String)

    /** One addon link as pasted: `stremio://`, a `/manifest.json` link or the bare base all work. */
    fun normalize(raw: String): String? {
        var url = raw.trim()
        if (url.isEmpty() || url.startsWith("#")) return null
        if (url.startsWith("stremio://", ignoreCase = true)) url = "https://" + url.substring("stremio://".length)
        if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) return null
        url = url.substringBefore('#').trimEnd('/')
        if (url.endsWith("/manifest.json", ignoreCase = true)) url = url.dropLast("/manifest.json".length)
        // Torrentio is built in (Settings > Sources > Torrent); a pasted copy would only list it twice.
        if (url.substringAfter("://").substringBefore('/').equals("torrentio.strem.fun", true)) return null
        return url.takeIf { it.length > 10 }
    }

    /**
     * Free web-stream addons built in for everyone (no account, no personal settings in the link).
     * Measured 2026-12-06: PlavioHD real 4K/1080p starting in about 0.5 s; HdHub answers in about 0.3 s
     * with fast 1080p links.
     */
    private val BUILT_IN = listOf(
        "https://hd.plavio.site",
        "https://hdhub.thevolecitor.qzz.io/eyJ0b3Jib3giOiJ1bnNldCIsInF1YWxpdGllcyI6IjIxNjBwLDEwODBwLDcyMHAiLCJzb3J0IjoiZGVzYyJ9",
    )

    /** Links built into the app at build time (separated by |), the free built-in ones, then the ones the viewer pasted. */
    fun configured(text: String = UserPreferences.stremioAddons): List<String> =
        (com.streamflixreborn.streamflix.BuildConfig.DEFAULT_ADDONS.split('|') + BUILT_IN + text.lines()).mapNotNull(::normalize).distinct()

    private val names = ConcurrentHashMap<String, String>()

    /** Types and id prefixes an addon's manifest lists; empty means "anything". */
    class Support(val types: Set<String>, val prefixes: List<String>)
    private val support = ConcurrentHashMap<String, Support>()

    /**
     * The request path for [base], in the id form its manifest asks for (IMDb "tt…" or "tmdb:…"), or null when the
     * addon says it does not do this type. An addon whose manifest can't be read is asked with the IMDb id.
     */
    private suspend fun pathFor(base: String, videoType: Video.Type, imdb: suspend (Long) -> String?): String? {
        if (!support.containsKey(base)) {
            // Read on an earlier run: used at once and read again in the background.
            val saved = runCatching { store?.loadManifest(base) }.getOrNull()
            if (saved != null && runCatching { readManifest(base, saved) }.getOrNull() != null) background.launch { manifest(base) }
            else withTimeoutOrNull(MANIFEST_TIMEOUT_MS) { manifest(base) }
        }
        val s = support[base]
        val type = if (videoType is Video.Type.Movie) "movie" else "series"
        if (s != null && s.types.isNotEmpty() && type !in s.types) return null
        val wantsImdb = s == null || s.prefixes.isEmpty() || s.prefixes.any { it.startsWith("tt") }
        val tmdbPrefix = s?.prefixes?.firstOrNull { it.startsWith("tmdb") }
        val tmdbId = when (videoType) {
            is Video.Type.Movie -> videoType.id
            is Video.Type.Episode -> videoType.tvShow.id
        }.takeIf { it.isNotEmpty() && it.all(Char::isDigit) }
        val tmdbPath = if (tmdbPrefix != null && tmdbId != null) tmdbPrefix.removeSuffix(":") + ":" + tmdbId else null
        // An addon that also takes TMDb ids is not held up by a slow IMDb lookup.
        val id = (if (wantsImdb) imdb(if (tmdbPath != null) QUICK_IMDB_MS else IMDB_WAIT_MS) else null)
            ?: tmdbPath ?: return null
        return when (videoType) {
            is Video.Type.Movie -> "movie/$id"
            is Video.Type.Episode -> "series/$id:${videoType.season.number}:${videoType.number}"
        }
    }

    /** Reads an addon's manifest; null when it isn't a Stremio addon that offers streams. */
    suspend fun manifest(baseUrl: String, client: OkHttpClient = NetworkClient.default): Addon? = withContext(io) {
        runCatching {
            // A hard limit: the stream list waits for this, and the shared client allows 30 s per step.
            val quick = client.newBuilder().callTimeout(MANIFEST_TIMEOUT_MS, TimeUnit.MILLISECONDS).build()
            val body = quick.newCall(Request.Builder().url("$baseUrl/manifest.json").build()).execute().use {
                if (it.isSuccessful) it.body?.string() else null
            } ?: return@runCatching null
            readManifest(baseUrl, body)?.also { runCatching { store?.saveManifest(baseUrl, body) } }
        }.getOrNull()
    }

    /** Learns an addon's name and what it answers from its manifest; null when it offers no streams. */
    private fun readManifest(baseUrl: String, body: String): Addon? {
        val json = JsonParser.parseString(body).asJsonObject
        val resources = json.getAsJsonArray("resources")?.mapNotNull { r ->
            when {
                r.isJsonPrimitive -> r.asString
                r.isJsonObject -> r.asJsonObject.get("name")?.asString
                else -> null
            }
        }.orEmpty()
        if ("stream" !in resources) return null
        val name = json.get("name")?.asString?.trim().orEmpty().ifBlank { "Addon" }
        names[baseUrl] = name
        // What the addon says it answers: types and id prefixes, for the stream resource or the whole addon.
        fun strings(o: JsonObject?, key: String) = o?.getAsJsonArray(key)?.mapNotNull { it.takeIf { e -> e.isJsonPrimitive }?.asString }
        val streamResource = json.getAsJsonArray("resources")?.firstOrNull { it.isJsonObject && it.asJsonObject.get("name")?.asString == "stream" }?.asJsonObject
        support[baseUrl] = Support(
            types = (strings(streamResource, "types") ?: strings(json, "types")).orEmpty().toSet(),
            prefixes = (strings(streamResource, "idPrefixes") ?: strings(json, "idPrefixes")).orEmpty(),
        )
        return Addon(baseUrl, name)
    }

    private fun hostOf(baseUrl: String) = baseUrl.substringAfter("://").substringBefore('/')

    suspend fun nameOf(baseUrl: String): String = names[baseUrl] ?: manifest(baseUrl)?.name ?: hostOf(baseUrl)

    /** Builds servers from every configured addon, asked in parallel; slow or broken ones are skipped. */
    class Servers(
        private val client: () -> OkHttpClient = { NetworkClient.default },
        private val imdbIdFor: suspend (Video.Type) -> String? = { TorrentImdb.resolve(it) },
        private val addons: () -> List<String> = { configured() },
        private val torrentsAllowed: () -> Boolean = { UserPreferences.torrentEnabled },
        private val patienceMs: Long = ADDON_TIMEOUT_MS,
    ) {
        suspend fun servers(videoType: Video.Type, refresh: Boolean = false): List<Video.Server> {
            val bases = addons()
            if (bases.isEmpty()) return emptyList()
            val imdb = withTimeoutOrNull(IMDB_WAIT_MS) { background.async { imdbIdFor(videoType) }.await() } ?: return emptyList()
            val path = pathFor(videoType, imdb)
            return coroutineScope {
                bases.mapIndexed { index, base ->
                    async(io) {
                        val started = System.currentTimeMillis()
                        val tag = "addon ${index + 1}/${bases.size}"
                        // The list waits a limited time; a slow addon keeps going in the background and its
                        // answer is kept, so the next time the title is opened its servers are there at once.
                        val addonName = async { nameOf(base) }
                        val streams = withTimeoutOrNull(patienceMs) { fetchJson(client(), "$base/stream/$path.json", tag, refresh).await() }
                        if (streams == null) {
                            logger("$tag: no answer in ${System.currentTimeMillis() - started} ms; still asking in the background")
                            return@async emptyList()
                        }
                        val result = runCatching { toServers(addonName.await(), streams, torrentsAllowed()) }
                            .onFailure { logger("$tag: ${it.javaClass.simpleName} while reading the answer") }
                            .getOrDefault(emptyList())
                        logger("$tag: ${result.size} servers in ${System.currentTimeMillis() - started} ms")
                        result
                    }
                }.awaitAll().flatten()
            }
        }
    }

    /**
     * Addons label files by what the release says, and a "1080p" file is sometimes 720p. Looks at the
     * header of the best-looking candidates and replaces the label's height with the real one.
     */
    suspend fun measured(streams: List<AddonStream>): List<AddonStream> = coroutineScope {
        val candidates = DirectPicker.pick(streams.mapNotNull { it.direct }, max = MEASURE_CANDIDATES, perSource = 4)
        // Each file gets its own limit: one slow host no longer throws away the heights already read.
        val heights = candidates.map { d ->
            async(Dispatchers.IO) {
                d.url to withTimeoutOrNull(MEASURE_TIMEOUT_MS) {
                    ContainerProbe.height(d.url, d.headers.takeIf { it.isNotEmpty() }, DirectPicker.mimeOf(d))
                }
            }
        }.awaitAll().mapNotNull { (url, h) -> h?.let { url to it } }.toMap()
        streams.map { s ->
            val d = s.direct ?: return@map s
            val real = heights[d.url] ?: return@map s
            s.copy(direct = d.copy(height = real, measured = true))
        }
    }

    /** Torrents: the usual 1080p rules, at most two per addon. Web links: the most playable few. */
    fun toServers(addon: String, streams: List<AddonStream>, torrentsAllowed: Boolean): List<Video.Server> {
        val torrents = if (!torrentsAllowed) emptyList() else
            TorrentServers.toServers(TorrentCandidateSelector.select(streams.mapNotNull { it.torrent }, max = 2))
                .map { s -> Video.Server(s.id, s.name.replace(Regex("\\(([^)]*)\\)"), "($addon)"), s.src) }
        val used = mutableSetOf<String>()
        // One server per source site, two for Cinejoy Sirius (full HD and 4K): copies of the same host
        // only slow the list down and fail together.
        val perSite = HashMap<String, Int>()
        val direct = DirectPicker.pick(streams.mapNotNull { it.direct }, perSource = 2).filter { d ->
            val key = DirectPicker.sourceOf(d.label) ?: "?"
            val limit = if (key.contains("sirius", ignoreCase = true)) 2 else 1
            (perSite.merge(key, 1, Int::plus) ?: 1) <= limit
        }.map { d ->
            val source = DirectPicker.sourceOf(d.label)
            val base = buildString {
                append(addon)
                // Only a height read from the file itself is shown; a release label can be wrong.
                if (d.measured && d.height > 0) append(' ').append(d.height).append('p')
                if (source != null) append(" \u00b7 ").append(source)
            }
            var name = base
            var n = 2
            while (!used.add(name)) name = "$base #${n++}"
            val id = "addon:${d.url.hashCode()}"
            releases[d.url] = d.label
            Video.Server(id = id, name = name, src = d.url).apply {
                video = Video(
                    source = d.url,
                    headers = d.headers.takeIf { it.isNotEmpty() },
                    type = DirectPicker.mimeOf(d),
                ).also { videos[id] = it }
            }
        }
        return direct + torrents
    }

    private class Cached(val at: Long, val streams: List<AddonStream>)

    private val answers = ConcurrentHashMap<String, Cached>()
    private val asking = ConcurrentHashMap<String, CompletableDeferred<List<AddonStream>?>>()
    /**
     * Addon requests each hold a thread while they wait. A pool of their own means other work filling the
     * shared IO threads (64 at most) can never hold the stream list back.
     */
    private val io = Dispatchers.IO.limitedParallelism(48)
    private val background = CoroutineScope(SupervisorJob() + io)

    /**
     * One addon request, kept alive in the background past the caller's patience. Answers are reused
     * for [ANSWER_TTL_MS]; [refresh] skips that, for links that stopped working.
     */
    private fun fetchJson(client: OkHttpClient, url: String, tag: String, refresh: Boolean): CompletableDeferred<List<AddonStream>?> {
        val key = System.identityHashCode(client).toString() + url
        if (refresh) answers.remove(key)
        val known = if (refresh) null else answers[key] ?: runCatching { store?.load(url) }.getOrNull()
            ?.let { (at, saved) -> Cached(at, saved).also { answers[key] = it } }
        if (known != null) {
            val age = System.currentTimeMillis() - known.at
            if (age < ANSWER_TTL_MS) {
                logger("$tag: answered from memory")
                return CompletableDeferred(known.streams)
            }
            if (age < KEEP_MS) {
                // Kept until the film is finished. Before it is used, the best link gets one quick look:
                // alive, it starts at once (a fresh answer is fetched behind it); dead, a fresh one is
                // asked for first, so playback never begins on a link that fails.
                val checked = CompletableDeferred<List<AddonStream>?>()
                background.launch {
                    try {
                        if (linkAlive(client, known.streams) == false) {
                            logger("$tag: the saved link (${age / 60_000} min old) no longer answers; asking for a fresh one")
                            answers.remove(key)
                            checked.complete(ask(client, url, tag, key).await())
                        } else {
                            logger("$tag: answered from the saved copy (${age / 60_000} min old), asking again in the background")
                            ask(client, url, tag, key)
                            checked.complete(known.streams)
                        }
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        // A saved copy that can't be used is dropped and asked for again; it must never end the app.
                        logger("$tag: the saved copy could not be used (${e.javaClass.simpleName}); asking for a fresh one")
                        answers.remove(key)
                        runCatching { store?.delete(url) }
                        runCatching { checked.complete(ask(client, url, tag, key).await()) }
                    }
                }
                return checked
            }
        }
        return ask(client, url, tag, key)
    }

    /**
     * One quick request to the first of the best links. false only when the host says the link is gone
     * (an error status, or something that is not a playlist); a slow answer or no network is not a verdict.
     */
    private suspend fun linkAlive(client: OkHttpClient, streams: List<AddonStream>): Boolean? {
        val d = DirectPicker.pick(streams.mapNotNull { it.direct }, max = 6, perSource = 2)
            .sortedBy { if (DirectPicker.sourceOf(it.label)?.contains("sirius", ignoreCase = true) == true) 0 else 1 }
            .firstOrNull() ?: return null
        val quick = client.newBuilder().callTimeout(ALIVE_TIMEOUT_MS, TimeUnit.MILLISECONDS).build()
        return withContext(io) {
            runCatching {
                val request = Request.Builder().url(d.url).apply {
                    d.headers.forEach { (k, v) -> runCatching { header(k, v) } }
                }.build()
                quick.newCall(request).execute().use { r ->
                    if (!r.isSuccessful) return@use false
                    val isPlaylist = DirectPicker.mimeOf(d)?.contains("mpegurl", ignoreCase = true) == true || d.url.contains(".m3u8")
                    if (!isPlaylist) return@use true
                    r.body?.source()?.let { s -> s.request(7); s.buffer.snapshot().utf8().startsWith("#EXTM3U") } ?: false
                }
            }.getOrNull()
        }
    }

    /** The saved answer for a title is no longer needed (the film is finished or left Continue Watching). */
    fun forget(videoType: Video.Type) {
        background.launch {
            runCatching {
                val bases = configured()
                if (bases.isEmpty()) return@launch
                val imdb = TorrentImdb.resolve(videoType) ?: return@launch
                val path = pathFor(videoType, imdb)
                bases.forEach { base ->
                    val url = "$base/stream/$path.json"
                    answers.keys.filter { it.endsWith(url) }.forEach { answers.remove(it) }
                    store?.delete(url)
                }
            }
        }
    }

    private fun pathFor(videoType: Video.Type, imdb: String) = when (videoType) {
        is Video.Type.Movie -> "movie/$imdb"
        is Video.Type.Episode -> "series/$imdb:${videoType.season.number}:${videoType.number}"
    }

    private fun ask(client: OkHttpClient, url: String, tag: String, key: String): CompletableDeferred<List<AddonStream>?> =
        asking.getOrPut(key) {
            val done = CompletableDeferred<List<AddonStream>?>()
            background.launch {
                val started = System.currentTimeMillis()
                // Asked once and waited for, the way Stremio does: PenguPlay prepares its answer on the
                // server, and repeated or parallel requests only make that slower.
                val patient = client.newBuilder().callTimeout(120, TimeUnit.SECONDS).readTimeout(120, TimeUnit.SECONDS).build()
                val outcome = runCatching {
                    patient.newCall(Request.Builder().url(url).build()).execute().use { r ->
                        if (r.isSuccessful) r.body?.string() else { logger("$tag: HTTP ${r.code}"); null }
                    }
                }
                val body = outcome.getOrNull()
                outcome.exceptionOrNull()?.let { logger("$tag: ${it.javaClass.simpleName} after ${System.currentTimeMillis() - started} ms") }
                val streams = body?.let { runCatching { AddonStreamParser.parse(it) }.getOrNull() }
                if (streams != null) {
                    val now = System.currentTimeMillis()
                    answers[key] = Cached(now, streams)
                    runCatching { store?.save(url, now, streams) }
                    logger("$tag: ${streams.size} streams ready in ${System.currentTimeMillis() - started} ms")
                }
                asking.remove(key)
                done.complete(streams)
            }
            done
        }

    /**
     * The first request to some links is slow (the host prepares the stream); asking once while no one
     * is waiting makes the real start quicker. Reads a few hundred bytes and reports how long it took.
     */
    private fun warm(client: OkHttpClient, streams: List<AddonStream>, tag: String) {
        val picks = DirectPicker.pick(streams.mapNotNull { it.direct }, max = 6, perSource = 2)
            .sortedBy { if (DirectPicker.sourceOf(it.label)?.contains("sirius", ignoreCase = true) == true) 0 else 1 }
            .take(WARM_LINKS)
        // The best link also gets its media playlist and first chunk fetched, so the host's caches are hot.
        picks.firstOrNull()?.let { best -> background.launch { runCatching { warmDeep(client, best, tag) } } }
        picks.forEach { d ->
            background.launch {
                val began = System.currentTimeMillis()
                val outcome = runCatching {
                    val request = Request.Builder().url(d.url).apply {
                        d.headers.forEach { (k, v) -> runCatching { header(k, v) } }
                    }.build()
                    client.newCall(request).execute().use { r ->
                        r.body?.source()?.request(512)
                        r.code
                    }
                }
                val result = outcome.getOrNull()?.let { "HTTP $it" } ?: outcome.exceptionOrNull()?.javaClass?.simpleName
                logger("$tag: warmed ${DirectPicker.sourceOf(d.label) ?: "?"}: $result in ${System.currentTimeMillis() - began} ms")
            }
        }
    }

    /** Master playlist, then the best variant's playlist, then the first bytes of its first chunk. */
    private fun warmDeep(client: OkHttpClient, d: AddonStream.Direct, tag: String) {
        val began = System.currentTimeMillis()
        val quick = client.newBuilder().callTimeout(12, TimeUnit.SECONDS).build()
        fun get(url: String, maxBytes: Long): String? = runCatching {
            val request = Request.Builder().url(url).apply { d.headers.forEach { (k, v) -> runCatching { header(k, v) } } }.build()
            quick.newCall(request).execute().use { r ->
                if (!r.isSuccessful) return@use null
                val source = r.body?.source() ?: return@use null
                source.request(maxBytes)
                source.buffer.snapshot().utf8()
            }
        }.getOrNull()

        val master = get(d.url, 256 * 1024)?.takeIf { it.startsWith("#EXTM3U") } ?: return
        var mediaUrl = d.url
        var media = master
        if (master.contains("#EXT-X-STREAM-INF")) {
            val lines = master.lines()
            var bestHeight = -1
            var bestUri: String? = null
            lines.forEachIndexed { i, line ->
                if (!line.startsWith("#EXT-X-STREAM-INF")) return@forEachIndexed
                val height = Regex("RESOLUTION=\\d+x(\\d+)").find(line)?.groupValues?.get(1)?.toIntOrNull() ?: 0
                val uri = lines.drop(i + 1).firstOrNull { it.isNotBlank() && !it.startsWith("#") }?.trim()
                if (uri != null && height > bestHeight) { bestHeight = height; bestUri = uri }
            }
            val variant = bestUri?.let { resolveUrl(d.url, it) } ?: return
            media = get(variant, 512 * 1024)?.takeIf { it.startsWith("#EXTM3U") } ?: return
            mediaUrl = variant
        }
        val segment = media.lines().firstOrNull { it.isNotBlank() && !it.startsWith("#") }?.trim()?.let { resolveUrl(mediaUrl, it) } ?: return
        get(segment, 768 * 1024)
        logger("$tag: warmed the playlist and first chunk of ${DirectPicker.sourceOf(d.label) ?: "?"} in ${System.currentTimeMillis() - began} ms")
    }

    private fun resolveUrl(base: String, relative: String): String? =
        runCatching { java.net.URI(base).resolve(relative).toString() }.getOrNull()

    /**
     * Starts asking the addons about [videoType] now, so the answer is ready when the player opens.
     * Quiet when nothing is configured or the title has no IMDb id.
     */
    fun prefetch(videoType: Video.Type) {
        background.launch {
            runCatching {
                val bases = configured()
                if (bases.isEmpty()) return@launch
                val imdb = TorrentImdb.resolve(videoType) ?: return@launch
                val path = pathFor(videoType, imdb)
                bases.forEachIndexed { i, base ->
                    fetchJson(NetworkClient.default, "$base/stream/$path.json", "prefetch ${i + 1}/${bases.size}", false)
                    background.launch { runCatching { nameOf(base) } }
                }
            }
        }
    }

    /** Keeps answers across app restarts; the Android app provides one, other apps may leave it out. */
    interface AnswerStore {
        fun load(url: String): Pair<Long, List<AddonStream>>?
        fun save(url: String, at: Long, streams: List<AddonStream>)
        fun delete(url: String)

        /** An addon's manifest, so a cold start asks for streams without reading the manifest first. */
        fun loadManifest(base: String): String? = null
        fun saveManifest(base: String, json: String) {}
    }

    @Volatile var store: AnswerStore? = null

    /** Where the addon loading reports what happened; the Android app points it at logcat. */
    @Volatile var logger: (String) -> Unit = {}

    /** A server's name without its measured height or "#2", so the same stream matches across fetches. */
    fun sameStream(name: String): String =
        name.replace(Regex(" \\d{3,4}p(?= |$)"), "").replace(Regex(" #\\d+$"), "").trim().lowercase()

    /**
     * Asks the addons again and returns fresh links by [sameStream] name. Addon links (Cinejoy's)
     * stop working after a while, so a stream that failed mid-film is retried with a new one.
     */
    suspend fun freshLinks(videoType: Video.Type): Map<String, Video> =
        Servers().servers(videoType, refresh = true).filter { isAddonServer(it) }
            .groupBy { sameStream(it.name) }
            .mapValues { (_, list) -> videoFor(list.first()) }

    /** What a failed link answers now, for the log: status, type and the first bytes, never the link. */
    suspend fun diagnose(video: Video): String = withContext(Dispatchers.IO) {
        runCatching {
            val request = Request.Builder().url(video.source).apply {
                video.headers?.forEach { (k, v) -> header(k, v) }
            }.build()
            NetworkClient.default.newCall(request).execute().use { r ->
                val head = r.body?.source()?.let { s -> s.request(80); s.buffer.snapshot().utf8().take(80) }.orEmpty()
                "HTTP ${r.code} ${r.header("Content-Type")} \"${head.replace(Regex("\\s+"), " ")}\""
            }
        }.getOrElse { "error ${it.javaClass.simpleName}: ${it.message}" }
    }

    /** Direct links keep their headers here, so a copied server object still plays. */
    private val videos = ConcurrentHashMap<String, Video>()
    private val releases = ConcurrentHashMap<String, String>()

    /** The release text an addon gave for a direct link (file name, source, size), for subtitle matching. */
    fun releaseOf(url: String): String? = releases[url]

    fun register(id: String, video: Video) {
        videos[id] = video
    }

    class Offer(val addon: String, val streams: List<AddonStream>)

    /**
     * Everything each source knows about a title, for the list a viewer picks from by hand. Sources are
     * asked in parallel and share their answers with the player's own requests, so opening the list also
     * warms playback. A source that does not answer within [patienceMs] is left out.
     */
    suspend fun offers(
        videoType: Video.Type,
        includeTorrentio: Boolean,
        patienceMs: Long = LIST_PATIENCE_MS,
        onEach: suspend (Offer) -> Unit = {},
    ): List<Offer> = coroutineScope {
        val began = System.currentTimeMillis()
        // Looked up on the side: a slow lookup holds back only the sources that can't do without it.
        val imdbJob = background.async { runCatching { TorrentImdb.resolve(videoType) }.getOrNull() }
        if (TorrentImdb.knownNow(videoType) == null) background.launch {
            val found = imdbJob.await()
            logger("IMDb id ${if (found != null) "found" else "not found"} in ${System.currentTimeMillis() - began} ms")
        }
        suspend fun imdbWithin(ms: Long): String? =
            if (imdbJob.isCompleted) imdbJob.await() else withTimeoutOrNull(ms) { imdbJob.await() }
        val client = NetworkClient.default
        val sources = buildList {
            configured().forEach { add(it) }
            if (includeTorrentio) add(TORRENTIO)
        }.distinct()
        sources.mapIndexed { index, base ->
            async(io) {
                val tag = "list ${index + 1}/${sources.size}"
                val path = if (base == TORRENTIO) imdbWithin(IMDB_WAIT_MS)?.let { pathFor(videoType, it) }
                else pathFor(base, videoType) { ms -> imdbWithin(ms) }
                if (path == null) {
                    logger("$tag: not asked (no id it takes, or not this type) after ${System.currentTimeMillis() - began} ms")
                    return@async null
                }
                val ready = System.currentTimeMillis() - began
                if (ready > 1_000) logger("$tag: asked only after $ready ms (id or manifest)")
                val name = if (base == TORRENTIO) "Torrentio" else names[base] ?: hostOf(base)
                val streams = withTimeoutOrNull(patienceMs) {
                    fetchJson(client, "$base/stream/$path.json", tag, false).await()
                }
                if (streams.isNullOrEmpty()) null else Offer(name, streams).also { onEach(it) }
            }
        }.awaitAll().filterNotNull()
    }

    private const val TORRENTIO = "https://torrentio.strem.fun/sort=qualitysize"
    private const val LIST_PATIENCE_MS = 25_000L

    fun isAddonServer(server: Video.Server) = server.id.startsWith("addon:")

    /**
     * The viewer's order of sources (2026-12-07): HdHub first, PlavioHD second, any other addon next,
     * PenguPlay last (its 4K is the fallback). Works on addon and server names.
     */
    fun priority(name: String): Int {
        val n = name.lowercase()
        return when {
            "hdhub" in n -> 0
            "plavio" in n -> 1
            "pengu" in n -> 3
            else -> 2
        }
    }

    fun videoFor(server: Video.Server): Video = server.video ?: videos[server.id] ?: Video(source = server.src)

    private const val ADDON_TIMEOUT_MS = 20_000L
    const val LATE_PATIENCE_MS = 90_000L
    private const val ANSWER_TTL_MS = 10 * 60_000L
    private const val KEEP_MS = 30L * 24 * 60 * 60_000L
    private const val ALIVE_TIMEOUT_MS = 3_000L
    private const val MANIFEST_TIMEOUT_MS = 6_000L
    /** How long a source that needs the IMDb id waits for it; one that can take the TMDb id waits [QUICK_IMDB_MS]. */
    private const val IMDB_WAIT_MS = 6_000L
    private const val QUICK_IMDB_MS = 1_500L
    private const val MEASURE_TIMEOUT_MS = 3_000L
    private const val MEASURE_CANDIDATES = 8
    private const val WARM_LINKS = 3
}

/** One stream an addon offered: a torrent, a direct web link, or something the app can't play. */
data class AddonStream(val torrent: TorrentStream? = null, val direct: Direct? = null) {
    data class Direct(
        val url: String,
        val height: Int,
        val label: String,
        val headers: Map<String, String>,
        val measured: Boolean = false,
        /** Stremio's bingeGroup: streams of the same group continue with each other from episode to episode. */
        val group: String = "",
    )
}

/** Reads Stremio stream answers from any addon (Torrentio's emoji lines, MediaFusion's, plain ones). */
object AddonStreamParser {
    private val hashRegex = Regex("[0-9a-f]{40}")
    private val seedersRegex = Regex("(?:👤|👥|seeders?:?)\\s*(\\d+)", RegexOption.IGNORE_CASE)
    private val sizeRegex = Regex("(?:💾|📦)?\\s*([\\d.,]+)\\s*(TB|GB|MB)\\b", RegexOption.IGNORE_CASE)
    private val heightRegex = Regex("(?<![0-9])(2160|1440|1080|720|576|480)p", RegexOption.IGNORE_CASE)
    private val fourK = Regex("(?<![a-z0-9])(4k|uhd)(?![a-z0-9])", RegexOption.IGNORE_CASE)
    // Placeholder entries some addons send ("You must sign in", "Configure me"); they aren't video.
    private val placeholder = Regex("sign ?in|log ?in|configure|authenticat|invalid|revoked|expired|error", RegexOption.IGNORE_CASE)

    /** Subtitles burned into the picture: release names say so with these tags. */
    val hardcodedSubs = Regex(
        "(?<![a-z0-9])(hc|hardsub(bed|s)?|hard[ .-]?coded|hcsub(s)?|korsub|hc[ .-]?subs?)(?![a-z0-9])",
        RegexOption.IGNORE_CASE,
    )

    fun parse(json: String): List<AddonStream> {
        val streams = runCatching { JsonParser.parseString(json).asJsonObject.getAsJsonArray("streams") }.getOrNull()
            ?: return emptyList()
        return streams.mapNotNull { e -> (e as? JsonObject)?.let { runCatching { parseOne(it) }.getOrNull() } }
    }

    private fun str(o: JsonObject?, key: String): String? = o?.get(key)?.takeIf { it.isJsonPrimitive }?.asString

    private fun parseOne(o: JsonObject): AddonStream? {
        val name = str(o, "name").orEmpty()
        val title = str(o, "title").orEmpty()
        val description = str(o, "description").orEmpty()
        val text = listOf(name, title, description).filter { it.isNotBlank() }.joinToString("\n")
        val hints = o.getAsJsonObject("behaviorHints")
        val fileName = str(hints, "filename")
        val height = heightRegex.find(text)?.groupValues?.get(1)?.toIntOrNull()
            ?: if (fourK.containsMatchIn(text)) 2160 else 0

        val group = str(hints, "bingeGroup").orEmpty()
        val magnetUrl = str(o, "url")?.takeIf { it.startsWith("magnet:", true) }
        // A torrent can also come as a magnet link in "url".
        val hash = (str(o, "infoHash") ?: magnetUrl?.let { Regex("btih:([0-9a-fA-F]{40})").find(it)?.groupValues?.get(1) })?.lowercase()
        if (hash != null) {
            if (!hashRegex.matches(hash)) return null
            val lines = (title.ifBlank { description }).lines().map { it.trim() }.filter { it.isNotEmpty() }
            val release = lines.firstOrNull() ?: fileName ?: return null
            val size = sizeRegex.find(text)?.let {
                val n = it.groupValues[1].replace(',', '.').toDoubleOrNull() ?: return@let 0L
                val unit = when (it.groupValues[2].uppercase()) { "TB" -> 1L shl 40; "GB" -> 1L shl 30; else -> 1L shl 20 }
                (n * unit).toLong()
            } ?: 0L
            val trackers = o.getAsJsonArray("sources")
                ?.mapNotNull { s -> s.takeIf { it.isJsonPrimitive }?.asString }
                ?.filter { it.startsWith("tracker:") }
                ?.map { it.removePrefix("tracker:") }
                .orEmpty()
            return AddonStream(
                torrent = TorrentStream(
                    infoHash = hash,
                    fileIdx = o.get("fileIdx")?.takeIf { it.isJsonPrimitive }?.asInt,
                    release = release,
                    fileName = fileName ?: lines.getOrNull(1),
                    // Addons that don't report seeders still list live torrents; count them as healthy.
                    seeders = seedersRegex.find(text)?.groupValues?.get(1)?.toIntOrNull() ?: TorrentCandidateSelector.MIN_SEEDERS,
                    sizeBytes = size,
                    site = "",
                    languages = "",
                    height = height,
                    trackers = trackers,
                    info = lines.drop(1).joinToString(" | ").take(400),
                    group = group,
                ),
            )
        }

        val url = str(o, "url") ?: return null
        if (!url.startsWith("http", true)) return null
        if (height == 0 && placeholder.containsMatchIn(text)) return null
        val headers = hints?.getAsJsonObject("proxyHeaders")?.getAsJsonObject("request")
            ?.entrySet()?.mapNotNull { (k, v) -> v.takeIf { it.isJsonPrimitive }?.let { k to it.asString } }?.toMap()
            .orEmpty()
        return AddonStream(direct = AddonStream.Direct(url, height, (text + "\n" + fileName.orEmpty()).replace("\n", " | "), headers, group = group))
    }
}


/**
 * Chooses which of an addon's direct links to offer. Addons like PenguPlay return dozens of files
 * per title; taking the first few in list order gave files with E-AC3/DTS audio, which many phones
 * and the projector play silently. Prefers 1080p, MP4/HLS, H.264 and AAC/AC3 audio, and drops
 * files that have no English audio or burned-in subtitles.
 */
object DirectPicker {
    private val riskyAudio = Regex("(?<![a-z0-9])(ddp|dd\\+|e-?ac-?3|dts(-?hd)?|truehd|atmos)(?![a-z0-9])", RegexOption.IGNORE_CASE)
    private val safeAudio = Regex("(?<![a-z0-9])(aac|ac-?3|dd ?5[. ]?1|dd ?2[. ]?0|opus|mp3)(?![a-z0-9])", RegexOption.IGNORE_CASE)
    private val hevc = Regex("(?<![a-z0-9])(x265|h[. ]?265|hevc|av1)(?![a-z0-9])", RegexOption.IGNORE_CASE)
    private val tenBit = Regex("(?<![a-z0-9])(10[ -]?bit|hi10p?)(?![a-z0-9])", RegexOption.IGNORE_CASE)
    private val hdr = Regex("(?<![a-z0-9])(hdr(10)?\\+?|dv|dovi|dolby[ .]?vision)(?![a-z0-9])", RegexOption.IGNORE_CASE)
    private val h264 = Regex("(?<![a-z0-9])(x264|h[. ]?264|avc)(?![a-z0-9])", RegexOption.IGNORE_CASE)
    private val sizeGb = Regex("([0-9]+(?:[.,][0-9]+)?)\\s*(GB|MB)", RegexOption.IGNORE_CASE)
    private val audioLine = Regex("Audio:\\s*([^|\\u2022]*)", RegexOption.IGNORE_CASE)
    private val englishOk = Regex("english|(?<![a-z])eng(?![a-z])|multi|dual", RegexOption.IGNORE_CASE)
    private val sourceName = Regex("Source:\\s*([^|]+)")
    private val sirius = Regex("sirius", RegexOption.IGNORE_CASE)
    private val cinejoy = Regex("cinejoy", RegexOption.IGNORE_CASE)

    fun sourceOf(label: String): String? =
        sourceName.find(label)?.groupValues?.get(1)?.trim()?.replace(Regex("\\s+"), " ")?.takeIf { it.isNotEmpty() }

    fun mimeOf(d: AddonStream.Direct): String? {
        val path = d.url.substringBefore('?').lowercase()
        return when {
            path.endsWith(".m3u8") || "/hls/" in path || Regex("(?<![a-z0-9])hls(?![a-z0-9])", RegexOption.IGNORE_CASE).containsMatchIn(d.label) -> "application/x-mpegURL"
            path.endsWith(".mp4") || Regex("(?<![a-z0-9])mp4(?![a-z0-9])", RegexOption.IGNORE_CASE).containsMatchIn(d.label) -> "video/mp4"
            path.endsWith(".mkv") || Regex("(?<![a-z0-9])mkv(?![a-z0-9])", RegexOption.IGNORE_CASE).containsMatchIn(d.label) -> "video/x-matroska"
            else -> null
        }
    }

    /** False when the file says what it is dubbed in and English isn't one of the languages. */
    fun hasEnglish(label: String): Boolean {
        val line = audioLine.find(label)?.groupValues?.get(1) ?: return true
        return line.isBlank() || englishOk.containsMatchIn(line)
    }

    fun score(d: AddonStream.Direct): Int {
        val text = d.label
        var score = when {
            d.height == 1080 -> 300
            d.height in 1081..1440 -> 260
            d.height >= 2160 -> 200
            d.height == 720 -> 120
            d.height == 0 -> 150
            else -> 0
        }
        if (d.measured) score += 25
        val mime = mimeOf(d)
        if (mime == "video/mp4" || mime == "application/x-mpegURL") score += 40
        // PenguPlay's Cinejoy "Sirius" HLS streams are the dependable ones, at full HD.
        val haystack = text + " " + d.url
        if (sirius.containsMatchIn(haystack)) score += if (d.height >= 1000 || d.height == 0) 250 else 60
        else if (cinejoy.containsMatchIn(haystack)) score += 80
        if (h264.containsMatchIn(text)) score += 40
        if (hevc.containsMatchIn(text)) score -= 30
        if (tenBit.containsMatchIn(text)) score -= 20
        if (hdr.containsMatchIn(text)) score -= 25
        if (riskyAudio.containsMatchIn(text) && !safeAudio.containsMatchIn(text)) score -= 150
        val gb = sizeGb.find(text)?.let {
            val n = it.groupValues[1].replace(',', '.').toDoubleOrNull() ?: return@let null
            if (it.groupValues[2].equals("MB", true)) n / 1024 else n
        }
        if (gb != null) score += when {
            gb in 2.0..10.0 -> 30
            gb < 1.0 -> -30
            gb > 25 -> -40
            else -> 0
        }
        return score
    }

    /** The best few, at most two per source site so one failing host can't take them all. */
    fun pick(all: List<AddonStream.Direct>, max: Int = 6, perSource: Int = 2): List<AddonStream.Direct> {
        val usable = all
            .filter { it.height == 0 || it.height >= 720 }
            .filterNot { AddonStreamParser.hardcodedSubs.containsMatchIn(it.label) }
            .filter { hasEnglish(it.label) }
            .distinctBy { it.url.substringBefore('?') }
        val counts = HashMap<String, Int>()
        return usable.sortedByDescending(::score).filter { d ->
            val key = sourceOf(d.label) ?: "?"
            val count = counts.merge(key, 1, Int::plus) ?: 1
            count <= perSource
        }.take(max)
    }
}
