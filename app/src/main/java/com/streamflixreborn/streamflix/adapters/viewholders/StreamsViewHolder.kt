package com.streamflixreborn.streamflix.adapters.viewholders

import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.navigation.findNavController
import androidx.recyclerview.widget.RecyclerView
import com.streamflixreborn.streamflix.NavMainGraphMobileDirections
import com.streamflixreborn.streamflix.fragments.streams.StreamListView
import com.streamflixreborn.streamflix.models.Movie
import com.streamflixreborn.streamflix.models.Video
import com.streamflixreborn.streamflix.torrent.TorrentChoice
import com.streamflixreborn.streamflix.utils.format

/** The stream list on a film's page. Tapping a stream plays that one, as if the viewer had picked its server by hand. */
class StreamsViewHolder private constructor(private val list: StreamListView, root: FrameLayout) : RecyclerView.ViewHolder(root) {

    private var loadedFor: String? = null

    fun bind(movie: Movie) {
        val type = Video.Type.Movie(
            id = movie.id,
            title = movie.title,
            releaseDate = movie.released?.format("yyyy-MM-dd") ?: "",
            poster = movie.poster ?: "",
            imdbId = movie.imdbId,
        )
        list.onPlay = { option ->
            TorrentChoice.set(movie.id, option.server)
            itemView.findNavController().navigate(
                NavMainGraphMobileDirections.actionGlobalPlayer(
                    id = movie.id,
                    title = movie.title,
                    subtitle = movie.released?.format("yyyy") ?: "",
                    videoType = type,
                ),
            )
        }
        if (loadedFor != movie.id) {
            loadedFor = movie.id
            list.load(type)
        }
    }

    companion object {
        fun create(parent: ViewGroup): StreamsViewHolder {
            val context = parent.context
            val dp = context.resources.displayMetrics.density
            val list = StreamListView(context)
            val root = FrameLayout(context).apply {
                layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                setPadding((20 * dp).toInt(), 0, (20 * dp).toInt(), 0)
                addView(list, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
            return StreamsViewHolder(list, root)
        }
    }
}
