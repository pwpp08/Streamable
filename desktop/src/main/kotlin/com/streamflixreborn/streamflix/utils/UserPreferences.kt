package com.streamflixreborn.streamflix.utils

import com.streamflixreborn.streamflix.StreamFlixApp
import com.streamflixreborn.streamflix.providers.Provider
import com.streamflixreborn.streamflix.providers.TmdbProvider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.util.Properties

/**
 * Desktop settings, in a properties file next to the library. Same names as the Android
 * UserPreferences where the shared code reads them; the desktop defaults differ where the
 * hardware does (quality is capped at 2160p, not 1080p).
 */
object UserPreferences {

    private const val DEFAULT_PROVIDER_NAME = "TMDb (en)"
    private const val DEFAULT_STREAMINGCOMMUNITY_DOMAIN = "streamingunity.fun"

    /** Nothing below this is picked automatically: 1080p, or the start quality when that is lower. */
    val MIN_RESOLUTION: Int get() = minOf(1080, START_RESOLUTION)

    private val file = File(StreamFlixApp.instance.dataDir, "settings.properties")
    private val props = Properties().apply {
        runCatching { if (file.exists()) file.inputStream().use(::load) }
    }

    /** Bumps on every change so the UI can follow settings. */
    private val _revision = MutableStateFlow(0)
    val revision: StateFlow<Int> = _revision

    private fun get(key: String): String? = synchronized(props) { props.getProperty(key) }

    private fun set(key: String, value: String?) {
        synchronized(props) {
            if (value == null) props.remove(key) else props.setProperty(key, value)
            runCatching {
                val tmp = File(file.parentFile, "${file.name}.tmp")
                tmp.outputStream().use { props.store(it, "StreamFlix desktop settings") }
                if (!tmp.renameTo(file)) {
                    file.delete()
                    tmp.renameTo(file)
                }
            }
        }
        _revision.value++
    }

    private fun bool(key: String, default: Boolean) = get(key)?.toBooleanStrictOrNull() ?: default

    var currentProvider: Provider?
        get() {
            val name = get("CURRENT_PROVIDER") ?: DEFAULT_PROVIDER_NAME
            if (name.startsWith("TMDb (") && name.endsWith(")")) return TmdbProvider(name.substringAfter("TMDb (").substringBefore(")"))
            return Provider.providers.keys.find { it.name == name } ?: TmdbProvider("en")
        }
        set(value) = set("CURRENT_PROVIDER", value?.name)

    var providerLanguage: String?
        get() = get("PROVIDER_LANGUAGE")
        set(value) = set("PROVIDER_LANGUAGE", value)

    /** Tallest stream the extractors may offer; the player itself starts at [START_RESOLUTION]. */
    var maxResolution: Int
        get() = 2160
        set(@Suppress("UNUSED_PARAMETER") value) = Unit

    /** The start qualities offered in Settings. */
    val START_CHOICES = listOf(720, 1080, 2160)

    /** Height playback starts at (Settings > Playback > Start quality); 1080p unless set. */
    val START_RESOLUTION: Int
        get() = get("START_RESOLUTION")?.toIntOrNull()?.takeIf { it in START_CHOICES } ?: 1080

    var startResolution: Int
        get() = START_RESOLUTION
        set(value) = set("START_RESOLUTION", value.toString())

    /** Whether to look for a working 4K server in the background and switch to it. */
    var upgrade4k: Boolean
        get() = bool("UPGRADE_4K", true)
        set(value) = set("UPGRADE_4K", value.toString())

    var serverAutoSubtitlesDisabled: Boolean
        get() = bool("SERVER_AUTO_SUBTITLES_DISABLED", true)
        set(value) = set("SERVER_AUTO_SUBTITLES_DISABLED", value.toString())

    var tmdbApiKey: String
        get() = get("TMDB_API_KEY").orEmpty()
        set(value) = set("TMDB_API_KEY", value.ifBlank { null })

    /** Torrents were removed (as on the phone and projector); kept so the shared code still reads it. */
    var torrentEnabled: Boolean
        get() = false
        set(@Suppress("UNUSED_PARAMETER") value) = Unit

    /** Volume leveling: 0 off, 1 light, 2 medium, 3 strong. Read when the player engine starts. */
    var audioLeveling: Int
        get() = get("AUDIO_LEVELING")?.toIntOrNull()?.coerceIn(0, 3) ?: 0
        set(value) = set("AUDIO_LEVELING", value.coerceIn(0, 3).toString())

    /** Hides TMDb entries with no poster and no votes (stubs, clips and the like). */
    var hideObscureTitles: Boolean
        get() = bool("HIDE_OBSCURE_TITLES", true)
        set(value) = set("HIDE_OBSCURE_TITLES", value.toString())

    /** Extra Stremio addons, one manifest link per line. */
    var stremioAddons: String
        get() = get("STREMIO_ADDONS").orEmpty()
        set(value) = set("STREMIO_ADDONS", value.ifBlank { null })

    var enableTmdb: Boolean
        get() = bool("ENABLE_TMDB", true)
        set(value) = set("ENABLE_TMDB", value.toString())

    var tmdbCategories: Set<String>
        get() = get("TMDB_CATEGORIES")?.split(',')?.filter { it.isNotBlank() }?.toSet()
            ?: setOf("featured", "trending", "popular_movies", "popular_tv", "popular_anime", "netflix", "amazon", "disney", "hulu", "apple", "hbo")
        set(value) = set("TMDB_CATEGORIES", value.joinToString(","))

    var streamingcommunityDomain: String
        get() = get("STREAMINGCOMMUNITY_DOMAIN")?.takeIf { it.isNotBlank() } ?: DEFAULT_STREAMINGCOMMUNITY_DOMAIN
        set(value) = set("STREAMINGCOMMUNITY_DOMAIN", value.ifBlank { null })

    var dohProviderUrl: String
        get() = get("DOH_PROVIDER_URL") ?: "https://cloudflare-dns.com/dns-query"
        set(value) {
            set("DOH_PROVIDER_URL", value)
            DnsResolver.setDnsUrl(value)
        }

    var uprotConfigJson: String?
        get() = get("UPROT_CONFIG_JSON")
        set(value) = set("UPROT_CONFIG_JSON", value)

    var maxstreamEmbedBase: String?
        get() = get("MAXSTREAM_EMBED_BASE")
        set(value) = set("MAXSTREAM_EMBED_BASE", value)

    fun clearProviderCache(@Suppress("UNUSED_PARAMETER") providerName: String) = Unit

    // ---- Desktop-only ----------------------------------------------------------------------

    /** Subtitle language to switch on automatically ("" = off). */
    var subtitleLanguage: String
        get() = get("SUBTITLE_LANGUAGE") ?: ""
        set(value) = set("SUBTITLE_LANGUAGE", value)

    var volume: Int
        get() = get("VOLUME")?.toIntOrNull() ?: 100
        set(value) = set("VOLUME", value.toString())

    var themeMode: String
        get() = get("THEME_MODE")?.takeIf { it in setOf("sage", "crimson", "amoled") } ?: "sage"
        set(value) = set("THEME_MODE", value)

    var autoplayNext: Boolean
        get() = bool("AUTOPLAY_NEXT", true)
        set(value) = set("AUTOPLAY_NEXT", value.toString())

    var vlcPath: String
        get() = get("VLC_PATH").orEmpty()
        set(value) = set("VLC_PATH", value.ifBlank { null })

    fun getString(key: String): String? = get(key)
    fun setString(key: String, value: String?) = set(key, value)
}
