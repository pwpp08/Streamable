package com.streamflixreborn.streamflix.fragments.player.engine

import androidx.media3.common.C
import androidx.media3.common.Tracks
import com.streamflixreborn.streamflix.utils.LanguageMatcher
import com.streamflixreborn.streamflix.utils.OpenSubtitles
import com.streamflixreborn.streamflix.utils.UserPreferences

/**
 * "Subtitles: always on" with a stream that came without any subtitle: once the stream's tracks are
 * known and none is showing, the best OpenSubtitles result in the viewer's language is loaded
 * automatically. Does nothing in the other subtitle modes, and only ever fires once per player.
 */
class AutoSubtitleFetch {

    private var results: List<OpenSubtitles.Subtitle>? = null
    private var stremioResults: List<com.streamflixreborn.streamflix.torrent.StremioSubtitles.Track>? = null
    private var ranked = false
    private var tracksKnown = false
    private var hasShownText = false
    private var addonShowing = false
    private var fired = false

    /** [ranked]: ordered for the playing file. Nothing is picked before that, or it would be picked by downloads alone. */
    fun onResults(subtitles: List<OpenSubtitles.Subtitle>, ranked: Boolean = true) {
        results = subtitles
        this.ranked = ranked
    }

    fun onStremioResults(tracks: List<com.streamflixreborn.streamflix.torrent.StremioSubtitles.Track>) {
        stremioResults = tracks
    }

    /**
     * [textOff]: the viewer switched subtitles off. Then nothing is fetched behind their back: before,
     * picking "Off" after an addon subtitle made a different subtitle appear.
     */
    fun onTracks(tracks: Tracks, textOff: Boolean = false, embedded: Boolean = false) {
        tracksKnown = tracks.groups.any { it.type == C.TRACK_TYPE_VIDEO || it.type == C.TRACK_TYPE_AUDIO }
        // An addon subtitle (Stremio OpenSubtitles) is matched by title only and often out of sync;
        // the OpenSubtitles pick below is the better automatic choice, so it still replaces one.
        hasShownText = textOff || tracks.groups.any { group ->
            group.type == C.TRACK_TYPE_TEXT && group.isSelected &&
                (0 until group.length).none { i ->
                    group.isTrackSelected(i) &&
                        com.streamflixreborn.streamflix.torrent.StremioSubtitles.isAddonLabel(group.getTrackFormat(i).label)
                }
        }
        addonShowing = !textOff && tracks.groups.any { group ->
            group.type == C.TRACK_TYPE_TEXT && group.isSelected &&
                (0 until group.length).any { i ->
                    group.isTrackSelected(i) &&
                        com.streamflixreborn.streamflix.torrent.StremioSubtitles.isAddonLabel(group.getTrackFormat(i).label)
                }
        }
        // The file has its own subtitles: nothing is downloaded over them.
        if (embedded) fired = true
        if (textOff && tracksKnown) fired = true
    }

    /** The viewer turned subtitles off: no automatic pick for this player any more. */
    fun stop() {
        fired = true
    }

    /** The subtitle to download now, or null. Returns each player's one automatic pick only once. */
    fun next(sideloadedShowing: Boolean): OpenSubtitles.Subtitle? {
        if (fired) return null
        val found = results ?: return null
        if (!ranked || !tracksKnown || hasShownText || sideloadedShowing) return null
        // Outside "always on", only an addon subtitle the viewer is already watching (matched by
        // title alone) is swapped, and only for one made for this exact file.
        val always = UserPreferences.subtitleMode == UserPreferences.SubtitleMode.ALWAYS
        val candidates = if (always) found else if (addonShowing) found.filter(SubtitleMatch::isExact) else return null
        val pick = pick(candidates, UserPreferences.spokenLanguages, keepOrder = true) ?: return null
        fired = true
        return pick
    }

    /** Fallback Stremio track when OpenSubtitles REST returned nothing in the user's spoken language. */
    fun nextStremioFallback(sideloadedShowing: Boolean): com.streamflixreborn.streamflix.torrent.StremioSubtitles.Track? {
        if (fired || !tracksKnown || hasShownText || sideloadedShowing) return null
        if (UserPreferences.subtitleMode != UserPreferences.SubtitleMode.ALWAYS) return null
        val tracks = stremioResults ?: return null
        // Only fall back when OpenSubtitles REST has either finished empty or returned no match.
        val osList = results
        if (osList == null) return null
        if (pick(osList, UserPreferences.spokenLanguages, keepOrder = true) != null) return null
        val pick = pickStremio(tracks, UserPreferences.spokenLanguages) ?: return null
        fired = true
        return pick
    }

    companion object {
        /**
         * The first spoken language that has a result wins; inside it, normal subtitles (not
         * hearing-impaired or machine-translated) with the most downloads come first.
         */
        fun pick(subtitles: List<OpenSubtitles.Subtitle>, spokenIso1: List<String>, keepOrder: Boolean = false): OpenSubtitles.Subtitle? {
            val usable = subtitles.filter {
                it.subDownloadLink.isNotBlank() && !it.subFileName.isNullOrBlank() && it.subBad != "1"
            }
            for (iso1 in spokenIso1) {
                val code = LanguageMatcher.toIso6392B(iso1)
                val inLanguage = usable.filter { subtitle ->
                    subtitle.subLanguageID.equals(code, ignoreCase = true) ||
                        subtitle.iso639.equals(iso1, ignoreCase = true)
                }
                if (inLanguage.isEmpty()) continue
                // Already ranked for the file: only push hearing-impaired and machine translations back.
                if (keepOrder) {
                    return inLanguage.sortedWith(
                        compareBy<OpenSubtitles.Subtitle> { it.subHearingImpaired == "1" && !SubtitleMatch.isExact(it) }
                            .thenBy { it.subAutoTranslation == "1" },
                    ).first()
                }
                return inLanguage.sortedWith(
                    compareBy<OpenSubtitles.Subtitle> { it.subHearingImpaired == "1" }
                        .thenBy { it.subAutoTranslation == "1" }
                        .thenByDescending { it.subDownloadsCnt?.toLongOrNull() ?: 0L }
                        .thenByDescending { it.score ?: 0.0 },
                ).first()
            }
            return null
        }

        fun pickStremio(
            tracks: List<com.streamflixreborn.streamflix.torrent.StremioSubtitles.Track>,
            spokenIso1: List<String>,
        ): com.streamflixreborn.streamflix.torrent.StremioSubtitles.Track? {
            for (iso1 in spokenIso1) {
                val matches = tracks.filter { (it.iso1 ?: LanguageMatcher.normalize(it.lang)).equals(iso1, ignoreCase = true) }
                if (matches.isEmpty()) continue
                return matches.firstOrNull { it.hashMatched } ?: matches.first()
            }
            return null
        }
    }
}
