package com.streamflixreborn.streamflix.fragments.player.engine

import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import com.streamflixreborn.streamflix.utils.LanguageMatcher
import com.streamflixreborn.streamflix.utils.UserPreferences

/**
 * Subtitles that are inside the video file were made for that exact release, so they are in sync.
 * They win over anything fetched from a subtitle service.
 */
class EmbeddedSubtitles {

    private var handled: String? = null

    /**
     * Call from onTracksChanged. [sideloaded] are the labels of the subtitle files added next to
     * the video, which are not part of it. Returns true when the file has its own subtitles in a
     * spoken language. Selects them once per stream; whatever the viewer picks afterwards stays.
     */
    fun onTracks(player: Player, tracks: Tracks, sideloaded: Set<String>, fileShowing: Boolean): Boolean {
        val (group, index) = find(tracks, sideloaded, UserPreferences.spokenLanguages) ?: return false
        val uri = player.currentMediaItem?.localConfiguration?.uri?.toString() ?: return true
        if (handled == uri || fileShowing || UserPreferences.subtitleMode == UserPreferences.SubtitleMode.OFF) return true
        val params = player.trackSelectionParameters
        // Subtitles are off for now (the automatic mode switches them on only for foreign audio).
        if (C.TRACK_TYPE_TEXT in params.disabledTrackTypes) return true
        val showing = tracks.groups.any { it.type == C.TRACK_TYPE_TEXT && it.isSelected }
        if (!showing && UserPreferences.subtitleMode != UserPreferences.SubtitleMode.ALWAYS) return true
        handled = uri
        if (!group.isTrackSelected(index)) {
            Log.i("EmbeddedSubtitles", "using the file's own subtitles")
            player.trackSelectionParameters = params.buildUpon()
                .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, index))
                .build()
        }
        return true
    }

    companion object {
        private val partial = Regex("forced|signs|songs|commentary", RegexOption.IGNORE_CASE)

        fun isFullEmbedded(format: Format, sideloaded: Set<String>): Boolean =
            format.label.let { it == null || it !in sideloaded && !partial.containsMatchIn(it) } &&
                format.selectionFlags and C.SELECTION_FLAG_FORCED == 0

        private fun find(tracks: Tracks, sideloaded: Set<String>, spoken: List<String>): Pair<Tracks.Group, Int>? {
            val texts = tracks.groups.filter { it.type == C.TRACK_TYPE_TEXT }
            for (iso1 in spoken) {
                for (group in texts) {
                    for (i in 0 until group.length) {
                        val format = group.getTrackFormat(i)
                        if (!group.isTrackSupported(i) || !isFullEmbedded(format, sideloaded)) continue
                        if (LanguageMatcher.detect(format.language, format.label) == iso1) return group to i
                    }
                }
            }
            return null
        }
    }
}
