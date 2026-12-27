package com.streamflixreborn.streamflix.fragments.player.engine

import com.streamflixreborn.streamflix.torrent.StremioSubtitles
import com.streamflixreborn.streamflix.utils.LanguageMatcher
import com.streamflixreborn.streamflix.utils.OpenSubtitles
import com.streamflixreborn.streamflix.utils.SubDL
import java.util.Locale

/**
 * Unifies embedded stream tracks, OpenSubtitles REST results, Stremio OpenSubtitles v3 addon tracks,
 * and SubDL results into language-grouped, sync-ranked lists.
 */
object SubtitleCatalog {

    data class EmbeddedTrack(
        val id: String,
        val iso1: String?,
        val languageName: String,
        val label: String,
        val groupIndex: Int,
        val trackIndex: Int,
        val selected: Boolean,
    )

    sealed interface Entry {
        val id: String
        val iso1: String
        val languageName: String
        val title: String
        val meta: String?
        val badge: String?
        val rankScore: Int
        val downloads: Long

        data class Embedded(
            override val id: String,
            override val iso1: String,
            override val languageName: String,
            override val title: String,
            override val meta: String? = "Built-in",
            override val badge: String? = "In sync",
            val groupIndex: Int,
            val trackIndex: Int,
            val selected: Boolean,
        ) : Entry {
            override val rankScore: Int = 10_000
            override val downloads: Long = Long.MAX_VALUE
        }

        data class OpenSubtitle(
            override val id: String,
            override val iso1: String,
            override val languageName: String,
            override val title: String,
            override val meta: String?,
            override val badge: String?,
            override val rankScore: Int,
            override val downloads: Long,
            val exactMatch: Boolean,
            val subtitle: OpenSubtitles.Subtitle,
        ) : Entry

        data class Stremio(
            override val id: String,
            override val iso1: String,
            override val languageName: String,
            override val title: String,
            override val meta: String?,
            override val badge: String?,
            override val rankScore: Int,
            override val downloads: Long = 0L,
            val hashMatched: Boolean,
            val track: StremioSubtitles.Track,
        ) : Entry

        data class SubDl(
            override val id: String,
            override val iso1: String,
            override val languageName: String,
            override val title: String,
            override val meta: String?,
            override val badge: String?,
            override val rankScore: Int,
            override val downloads: Long = 0L,
            val subtitle: SubDL.Subtitle,
        ) : Entry
    }

    data class Group(
        val iso1: String,
        val languageName: String,
        val flag: String,
        val entries: List<Entry>,
    )

    fun build(
        embedded: List<EmbeddedTrack> = emptyList(),
        openSubtitles: List<OpenSubtitles.Subtitle> = emptyList(),
        stremioTracks: List<StremioSubtitles.Track> = emptyList(),
        subDlSubtitles: List<SubDL.Subtitle> = emptyList(),
        stream: SubtitleMatch.Stream? = null,
        spokenLanguages: List<String> = emptyList(),
    ): List<Group> {
        val seenIds = HashSet<String>()
        val seenUrls = HashSet<String>()
        val entries = ArrayList<Entry>(embedded.size + openSubtitles.size + stremioTracks.size + subDlSubtitles.size)

        for (t in embedded) {
            if (!seenIds.add(t.id)) continue
            val iso = normalizeIso(t.iso1 ?: LanguageMatcher.normalize(t.languageName) ?: LanguageMatcher.normalize(t.label))
            val name = LanguageFlags.displayName(iso, t.languageName.ifBlank { t.label })
            entries += Entry.Embedded(
                id = t.id,
                iso1 = iso,
                languageName = name,
                title = t.label.ifBlank { name },
                groupIndex = t.groupIndex,
                trackIndex = t.trackIndex,
                selected = t.selected,
            )
        }

        for (s in openSubtitles) {
            val url = s.subDownloadLink
            if (url.isBlank()) continue
            val dedupKey = s.idSubtitleFile?.takeIf { it.isNotBlank() }?.let { "os:$it" } ?: "os:${url.hashCode()}"
            if (!seenIds.add(dedupKey) || !seenUrls.add(url)) continue
            val iso = normalizeIso(s.iso639 ?: LanguageMatcher.normalize(s.subLanguageID) ?: LanguageMatcher.normalize(s.languageName))
            val name = LanguageFlags.displayName(iso, s.languageName ?: s.subLanguageID)
            val exact = SubtitleMatch.isExact(s)
            val rawName = (s.subFileName ?: s.movieReleaseName ?: name)
                .removePrefix(SubtitleMatch.EXACT_PREFIX)
                .trim()
            val matchScore = when {
                exact -> 2_000
                stream != null -> SubtitleMatch.score(s, stream).let { sc -> if (sc > 0) sc + 100 else sc }
                else -> (if (s.subFromTrusted == "1") 5 else 0) + (if (s.subBad == "1") -50 else 0)
            }
            val qualityPenalty = (if (s.subHearingImpaired == "1" && !exact) -3 else 0) +
                (if (s.subAutoTranslation == "1") -8 else 0)
            val downloads = s.subDownloadsCnt?.toLongOrNull() ?: 0L
            val badge = when {
                exact -> "Exact match"
                s.subFromTrusted == "1" -> "Trusted"
                s.subHearingImpaired == "1" -> "SDH"
                else -> null
            }
            val meta = buildList {
                add("OpenSubtitles")
                if (downloads > 0L) add("${formatCount(downloads)} dl")
                s.movieFPS?.toDoubleOrNull()?.takeIf { it > 0 }?.let { add("%.3g fps".format(Locale.ROOT, it)) }
                if (s.subAutoTranslation == "1") add("Auto-translated")
            }.joinToString(" • ")

            entries += Entry.OpenSubtitle(
                id = dedupKey,
                iso1 = iso,
                languageName = name,
                title = rawName.ifBlank { name },
                meta = meta,
                badge = badge,
                rankScore = matchScore + qualityPenalty,
                downloads = downloads,
                exactMatch = exact,
                subtitle = s,
            )
        }

        for (t in stremioTracks) {
            if (t.url.isBlank() || !seenUrls.add(t.url)) continue
            if (!seenIds.add(t.id)) continue
            val iso = normalizeIso(t.iso1 ?: LanguageMatcher.normalize(t.lang))
            val name = LanguageFlags.displayName(iso, t.lang)
            val releaseScore = stream?.let { scoreReleaseText(t.releaseName ?: t.label, it) } ?: 0
            // Unhashed Stremio tracks sit below IMDb/release-matched OpenSubtitles entries and preserve server order.
            val score = if (t.hashMatched) 1_500 + releaseScore else (-100 - t.orderIndex.coerceIn(0, 500)) + releaseScore
            val badge = if (t.hashMatched) "Hash match" else null
            val title = t.releaseName?.takeIf { it.isNotBlank() } ?: t.label
            val meta = if (t.hashMatched) "${t.addon} • Matched to file" else t.addon
            entries += Entry.Stremio(
                id = t.id,
                iso1 = iso,
                languageName = name,
                title = title,
                meta = meta,
                badge = badge,
                rankScore = score,
                hashMatched = t.hashMatched,
                track = t,
            )
        }

        for (s in subDlSubtitles) {
            val url = s.url ?: continue
            val dedupKey = "subdl:${url.hashCode()}"
            if (!seenIds.add(dedupKey) || !seenUrls.add(url)) continue
            val iso = normalizeIso(LanguageMatcher.normalize(s.lang) ?: LanguageMatcher.normalize(s.language))
            val name = LanguageFlags.displayName(iso, s.language ?: s.lang)
            val title = s.releaseName?.takeIf { it.isNotBlank() } ?: s.name?.takeIf { it.isNotBlank() } ?: name
            val releaseScore = stream?.let { scoreReleaseText(title, it) } ?: 0
            entries += Entry.SubDl(
                id = dedupKey,
                iso1 = iso,
                languageName = name,
                title = title,
                meta = "SubDL",
                badge = null,
                rankScore = releaseScore,
                subtitle = s,
            )
        }

        val spokenOrder = spokenLanguages
            .map { normalizeIso(it) }
            .distinct()
            .withIndex()
            .associate { it.value to it.index }

        val entryComparator = compareByDescending<Entry> { it.rankScore }
            .thenByDescending { it.downloads }
            .thenBy { it.title.lowercase(Locale.ROOT) }

        return entries
            .groupBy { it.iso1 }
            .map { (iso, list) ->
                val displayName = list.first().languageName
                Group(
                    iso1 = iso,
                    languageName = displayName,
                    flag = LanguageFlags.flagFor(iso),
                    entries = list.sortedWith(entryComparator),
                )
            }
            .sortedWith(
                compareBy<Group> { spokenOrder[it.iso1] ?: Int.MAX_VALUE }
                    .thenBy { it.languageName.lowercase(Locale.ROOT) },
            )
    }

    /** Picks the single best subtitle to auto-load when none is embedded and the user hasn't turned subs off. */
    fun bestAutoPick(groups: List<Group>, spokenLanguages: List<String>): Entry? {
        val byIso = groups.associateBy { it.iso1 }
        for (raw in spokenLanguages) {
            val iso = normalizeIso(raw)
            val group = byIso[iso] ?: continue
            val candidate = group.entries.firstOrNull { entry ->
                when (entry) {
                    is Entry.Embedded -> false // Handled natively by EmbeddedSubtitles
                    is Entry.OpenSubtitle -> entry.subtitle.subBad != "1"
                    is Entry.Stremio -> true
                    is Entry.SubDl -> true
                }
            }
            if (candidate != null) return candidate
        }
        return null
    }

    private fun scoreReleaseText(text: String?, stream: SubtitleMatch.Stream): Int {
        if (text.isNullOrBlank()) return 0
        var score = 0
        val wantSource = SubtitleMatch.sourceOf(stream.release)
        val hasSource = SubtitleMatch.sourceOf(text)
        if (wantSource != null && hasSource != null) score += if (wantSource == hasSource) 30 else -20
        val wantEdition = SubtitleMatch.editionOf(stream.release)
        val hasEdition = SubtitleMatch.editionOf(text)
        if (wantEdition != hasEdition && (wantEdition != null || hasEdition != null)) score -= 25
        val group = SubtitleMatch.groupOf(stream.release)
        if (group != null && text.lowercase(Locale.ROOT).contains(group)) score += 40
        return score
    }

    private fun normalizeIso(raw: String?): String {
        val code = raw?.trim()?.lowercase(Locale.ROOT)?.substringBefore('-')?.substringBefore('_')
        return if (code.isNullOrBlank() || code == "und" || code == "unknown") "und" else code
    }

    internal fun formatCount(n: Long): String = when {
        n >= 1_000_000 -> String.format(Locale.ROOT, "%.1fM", n / 1_000_000.0)
        n >= 1_000 -> String.format(Locale.ROOT, "%.1fk", n / 1_000.0)
        else -> n.toString()
    }
}
