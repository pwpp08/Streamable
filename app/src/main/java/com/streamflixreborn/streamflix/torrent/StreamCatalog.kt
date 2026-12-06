package com.streamflixreborn.streamflix.torrent

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.streamflixreborn.streamflix.models.Video

/** One stream a viewer can pick by hand: a web link or a torrent, with what its description says about it. */
data class StreamOption(
    val id: String,
    val addon: String,
    val torrent: Boolean,
    val title: String,
    /** 2160, 1080, 720, 480; 0 when the description does not say. */
    val resolution: Int,
    val source: String?,
    val codec: String?,
    val hdr: Boolean,
    val audio: String?,
    /** Two-letter codes, upper case ("EN", "HU"); empty when unknown. */
    val languages: List<String>,
    val host: String?,
    val sizeBytes: Long,
    val seeders: Int?,
    val server: Video.Server,
    /** Stremio's bingeGroup, so the next episode continues on the same kind of stream. */
    val group: String = "",
) {
    val sizeGb: Double get() = sizeBytes / (1024.0 * 1024.0 * 1024.0)
}

enum class StreamSort { QUALITY, SIZE, SEEDERS }

/** The filters of the stream list. Empty sets mean "any". Kept between launches (see [StreamFilterStore]). */
data class StreamFilter(
    val resolutions: Set<Int> = emptySet(),
    val sources: Set<String> = emptySet(),
    val codecs: Set<String> = emptySet(),
    val languages: Set<String> = emptySet(),
    val hdrOnly: Boolean = false,
    val showWeb: Boolean = true,
    val showTorrents: Boolean = true,
    val minSeeders: Int = 0,
    val maxSizeGb: Double? = null,
    val sort: StreamSort = StreamSort.QUALITY,
) {
    val active: Boolean
        get() = resolutions.isNotEmpty() || sources.isNotEmpty() || codecs.isNotEmpty() || languages.isNotEmpty() ||
            hdrOnly || !showWeb || !showTorrents || minSeeders > 0 || maxSizeGb != null

    fun toJson(): String = JsonObject().apply {
        add("res", JsonArray().also { a -> resolutions.forEach { a.add(it) } })
        add("src", JsonArray().also { a -> sources.forEach { a.add(it) } })
        add("cod", JsonArray().also { a -> codecs.forEach { a.add(it) } })
        add("lang", JsonArray().also { a -> languages.forEach { a.add(it) } })
        addProperty("hdr", hdrOnly)
        addProperty("web", showWeb)
        addProperty("tor", showTorrents)
        addProperty("seed", minSeeders)
        maxSizeGb?.let { addProperty("gb", it) }
        addProperty("sort", sort.name)
    }.toString()

    companion object {
        fun fromJson(text: String?): StreamFilter {
            if (text.isNullOrBlank()) return StreamFilter()
            return runCatching {
                val o = JsonParser.parseString(text).asJsonObject
                fun ints(k: String) = o.getAsJsonArray(k)?.map { it.asInt }?.toSet().orEmpty()
                fun strs(k: String) = o.getAsJsonArray(k)?.map { it.asString }?.toSet().orEmpty()
                StreamFilter(
                    resolutions = ints("res"),
                    sources = strs("src"),
                    codecs = strs("cod"),
                    languages = strs("lang"),
                    hdrOnly = o.get("hdr")?.asBoolean ?: false,
                    showWeb = o.get("web")?.asBoolean ?: true,
                    showTorrents = o.get("tor")?.asBoolean ?: true,
                    minSeeders = o.get("seed")?.asInt ?: 0,
                    maxSizeGb = o.get("gb")?.takeIf { !it.isJsonNull }?.asDouble,
                    sort = runCatching { StreamSort.valueOf(o.get("sort").asString) }.getOrDefault(StreamSort.QUALITY),
                )
            }.getOrDefault(StreamFilter())
        }
    }
}

object StreamCatalog {
    private val sizeRegex = Regex("([0-9]+(?:[.,][0-9]+)?)\\s*(TB|GB|MB)", RegexOption.IGNORE_CASE)
    private val heightRegex = Regex("(?<![0-9])(2160|1440|1080|720|576|480)p", RegexOption.IGNORE_CASE)
    private val fourK = Regex("(?<![a-z0-9])(4k|uhd)(?![a-z0-9])", RegexOption.IGNORE_CASE)
    private val audioLine = Regex("Audio:\\s*([^|\\u2022]*)", RegexOption.IGNORE_CASE)

    private val languageNames = listOf(
        "EN" to "english|(?<![a-z])eng(?![a-z])",
        "HU" to "hungarian|magyar|(?<![a-z])hun(?![a-z])",
        "DE" to "german|deutsch|(?<![a-z])ger(?![a-z])",
        "FR" to "french|fran[cç]ais|(?<![a-z])fre(?![a-z])",
        "ES" to "spanish|espa[nñ]ol|latino|castellano|(?<![a-z])spa(?![a-z])",
        "IT" to "italian|italiano|(?<![a-z])ita(?![a-z])",
        "PT" to "portuguese|portugu[eê]s|(?<![a-z])por(?![a-z])",
        "RU" to "russian|(?<![a-z])rus(?![a-z])",
        "PL" to "polish|polski|(?<![a-z])pol(?![a-z])",
        "NL" to "dutch|(?<![a-z])dut(?![a-z])",
        "TR" to "turkish|(?<![a-z])tur(?![a-z])",
        "HI" to "hindi",
        "TA" to "tamil",
        "TE" to "telugu",
        "JA" to "japanese|(?<![a-z])jpn(?![a-z])",
        "KO" to "korean|(?<![a-z])kor(?![a-z])",
        "ZH" to "chinese|mandarin|cantonese|(?<![a-z])chi(?![a-z])",
        "AR" to "arabic",
        "CS" to "czech",
        "RO" to "romanian",
        "SV" to "swedish",
        "UK" to "ukrainian",
    ).map { (code, pattern) -> code to Regex(pattern, RegexOption.IGNORE_CASE) }

    // Torrentio marks languages with flags: pairs of regional-indicator letters.
    private val flagToLanguage = mapOf(
        "GB" to "EN", "US" to "EN", "HU" to "HU", "DE" to "DE", "FR" to "FR", "ES" to "ES", "MX" to "ES",
        "IT" to "IT", "PT" to "PT", "BR" to "PT", "RU" to "RU", "PL" to "PL", "NL" to "NL", "TR" to "TR",
        "IN" to "HI", "JP" to "JA", "KR" to "KO", "CN" to "ZH", "TW" to "ZH", "SA" to "AR", "CZ" to "CS",
        "RO" to "RO", "SE" to "SV", "UA" to "UK",
    )

    fun languagesOf(text: String): List<String> {
        val found = LinkedHashSet<String>()
        var i = 0
        while (i < text.length) {
            val a = text.codePointAt(i)
            val len = Character.charCount(a)
            if (a in 0x1F1E6..0x1F1FF && i + len < text.length) {
                val b = text.codePointAt(i + len)
                if (b in 0x1F1E6..0x1F1FF) {
                    val code = "" + ('A' + (a - 0x1F1E6)) + ('A' + (b - 0x1F1E6))
                    flagToLanguage[code]?.let { found += it }
                    i += len + Character.charCount(b)
                    continue
                }
            }
            i += len
        }
        languageNames.forEach { (code, re) -> if (re.containsMatchIn(text)) found += code }
        return found.toList()
    }

    private fun bytesIn(text: String): Long {
        val m = sizeRegex.find(text) ?: return 0L
        val n = m.groupValues[1].replace(',', '.').toDoubleOrNull() ?: return 0L
        val unit = when (m.groupValues[2].uppercase()) { "TB" -> 1L shl 40; "GB" -> 1L shl 30; else -> 1L shl 20 }
        return (n * unit).toLong()
    }

    private fun bucket(height: Int) = when {
        height <= 0 -> 0
        else -> TorrentBrowser.resolutionBucket(height)
    }

    /** Every stream every source offered, as one list. The same torrent from two sources shows once. */
    fun build(offers: List<StremioAddons.Offer>, torrentsAllowed: Boolean): List<StreamOption> {
        val out = ArrayList<StreamOption>()
        val seenUrls = HashSet<String>()
        val bestTorrent = HashMap<String, StreamOption>()
        for (offer in offers) {
            for (s in offer.streams) {
                val t = s.torrent
                val d = s.direct
                when {
                    t != null && torrentsAllowed -> {
                        val option = TorrentBrowser.describe(t, offer.addon)
                        val info = t.info
                        val full = t.release + " " + t.fileName.orEmpty() + " " + info
                        val tags = TorrentBrowser.tagsOf(full)
                        val server = TorrentBrowser.toServer(option)
                        val candidate = StreamOption(
                            id = server.id,
                            addon = offer.addon,
                            torrent = true,
                            title = option.title,
                            resolution = bucket(t.height),
                            source = tags.source,
                            codec = tags.codec,
                            hdr = tags.hdr,
                            audio = tags.audio,
                            languages = languagesOf(full),
                            host = null,
                            sizeBytes = t.sizeBytes,
                            seeders = t.seeders,
                            server = server,
                            group = t.group,
                        )
                        val known = bestTorrent[candidate.id]
                        if (known == null || (known.seeders ?: 0) < (candidate.seeders ?: 0)) bestTorrent[candidate.id] = candidate
                    }
                    d != null -> {
                        if (!seenUrls.add(d.url.substringBefore('?'))) continue
                        out += webOption(offer.addon, d)
                    }
                }
            }
        }
        return out + bestTorrent.values
    }

    private fun webOption(addon: String, d: AddonStream.Direct): StreamOption {
        val label = d.label
        val tags = TorrentBrowser.tagsOf(label)
        val height = d.height.takeIf { it > 0 }
            ?: heightRegex.find(label)?.groupValues?.get(1)?.toIntOrNull()
            ?: if (fourK.containsMatchIn(label)) 2160 else 0
        val audioText = audioLine.find(label)?.groupValues?.get(1)
        val languages = languagesOf(audioText ?: label)
        val host = DirectPicker.sourceOf(label)
        val title = label.split(" | ").map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("Source:", true) && !it.startsWith("Audio:", true) }
            .distinct().take(3).joinToString(" · ").ifBlank { addon }
        val id = "addon:" + d.url.hashCode()
        val video = Video(source = d.url, headers = d.headers.takeIf { it.isNotEmpty() }, type = DirectPicker.mimeOf(d))
        StremioAddons.register(id, video)
        val name = buildString {
            append(addon)
            if (height > 0) append(' ').append(height).append('p')
            if (host != null) append(" · ").append(host)
        }
        return StreamOption(
            id = id,
            addon = addon,
            torrent = false,
            title = title,
            resolution = bucket(height),
            source = tags.source,
            codec = tags.codec,
            hdr = tags.hdr,
            audio = tags.audio,
            languages = languages,
            host = host,
            sizeBytes = bytesIn(label),
            seeders = null,
            server = Video.Server(id = id, name = name, src = d.url).apply { this.video = video },
            group = d.group,
        )
    }

    fun filter(options: List<StreamOption>, f: StreamFilter): List<StreamOption> = options.filter { o ->
        (if (o.torrent) f.showTorrents else f.showWeb) &&
            (f.resolutions.isEmpty() || o.resolution in f.resolutions) &&
            (f.sources.isEmpty() || (o.source != null && o.source in f.sources)) &&
            (f.codecs.isEmpty() || (o.codec != null && o.codec in f.codecs)) &&
            (f.languages.isEmpty() || o.languages.any { it in f.languages }) &&
            (!f.hdrOnly || o.hdr) &&
            (o.seeders == null || o.seeders >= f.minSeeders) &&
            (f.maxSizeGb == null || o.sizeBytes == 0L || o.sizeGb <= f.maxSizeGb)
    }

    private fun sourceRank(source: String?) = when (source) {
        "Remux" -> 6; "BluRay" -> 5; "WEB-DL" -> 4; "WEBRip" -> 3; "HDTV" -> 2; "DVD" -> 1; else -> 0
    }

    fun sort(options: List<StreamOption>, by: StreamSort): List<StreamOption> = when (by) {
        StreamSort.QUALITY -> options.sortedWith(
            compareByDescending<StreamOption> { it.resolution }
                .thenBy { it.torrent }
                .thenByDescending { sourceRank(it.source) }
                .thenByDescending { it.seeders ?: 0 },
        )
        StreamSort.SIZE -> options.sortedBy { if (it.sizeBytes == 0L) Long.MAX_VALUE else it.sizeBytes }
        StreamSort.SEEDERS -> options.sortedByDescending { it.seeders ?: Int.MAX_VALUE }
    }

    private const val WEB_PER_QUALITY = 2
    private const val TORRENTS_PER_QUALITY = 2

    /**
     * Fewer, better rows. Web links: per addon and quality at most [WEB_PER_QUALITY], one per host
     * (an addon's mirrors of one host fail together), Cinejoy Sirius kept first. Torrents: the best
     * [TORRENTS_PER_QUALITY] per quality (source, then seeders). Streams whose description names only
     * languages the viewer doesn't speak are dropped, unless the viewer filtered by language themselves.
     */
    fun tidy(options: List<StreamOption>, spoken: Collection<String>, keepAllLanguages: Boolean = false): List<StreamOption> {
        val langs = spoken.map { it.uppercase() }.toSet()
        fun understood(o: StreamOption) = keepAllLanguages || o.languages.isEmpty() || o.languages.any { it in langs }
        val kept = options.filter(::understood)

        val web = ArrayList<StreamOption>()
        kept.filter { !it.torrent }
            .groupBy { it.addon to it.resolution }
            .forEach { (_, group) ->
                val sirius = group.filter { it.host?.contains("sirius", ignoreCase = true) == true }
                val hosts = HashSet<String>()
                (sirius + (group - sirius.toSet())).forEach { o ->
                    val host = o.host ?: hostOf(o) ?: o.id
                    if (hosts.size < WEB_PER_QUALITY && hosts.add(host)) web += o
                }
            }
        val torrents = kept.filter { it.torrent }
            .groupBy { it.resolution }
            .flatMap { (_, group) ->
                group.sortedWith(compareByDescending<StreamOption> { sourceRank(it.source) }.thenByDescending { it.seeders ?: 0 })
                    .take(TORRENTS_PER_QUALITY)
            }
        // The original order is kept (it is each addon's own ranking); sorting happens afterwards.
        val keep = (web + torrents).map { it.id }.toHashSet()
        return options.filter { it.id in keep }
    }

    private fun hostOf(o: StreamOption): String? =
        runCatching { java.net.URI(o.server.src).host }.getOrNull()?.removePrefix("www.")

    /** The languages present in a list, most common first, for the filter's choices. */
    fun languagesIn(options: List<StreamOption>): List<String> =
        options.flatMap { it.languages }.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.map { it.key }
}
