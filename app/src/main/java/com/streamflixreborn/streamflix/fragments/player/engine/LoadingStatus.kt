package com.streamflixreborn.streamflix.fragments.player.engine

import android.content.Context
import android.text.format.Formatter
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.Player
import com.streamflixreborn.streamflix.R
import com.streamflixreborn.streamflix.models.Video
import com.streamflixreborn.streamflix.nextui.NextUiModel
import com.streamflixreborn.streamflix.torrent.TorrentEngine
import com.streamflixreborn.streamflix.torrent.TorrentSpec
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * The line under the player's spinner: what the wait is for. Addons being asked, the stream being started,
 * and for torrents the peers, the speed and how much of what comes next is already here, like Stremio shows.
 */
object LoadingStatus {
    fun run(
        owner: LifecycleOwner,
        context: Context,
        model: () -> NextUiModel?,
        player: () -> Player?,
        video: () -> Video?,
        step: () -> String?,
    ) {
        owner.lifecycleScope.launch {
            while (isActive) {
                delay(1_000)
                val m = model() ?: continue
                val loading = m.isLoading || player()?.playbackState == Player.STATE_BUFFERING
                m.loadingStatus = if (!loading) null else torrentLine(context, video()) ?: step()
            }
        }
    }

    private fun torrentLine(context: Context, video: Video?): String? {
        if (video == null || !TorrentSpec.isTorrentUri(video.source)) return null
        val p = TorrentEngine.progress() ?: return null
        return if (p.findingPeers) context.getString(R.string.torrent_status_finding, p.peers, p.seconds)
        else context.getString(R.string.torrent_status, p.peers, Formatter.formatShortFileSize(context, p.bytesPerSecond), p.bufferedPercent)
    }
}
