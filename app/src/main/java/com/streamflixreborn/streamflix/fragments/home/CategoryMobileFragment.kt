package com.streamflixreborn.streamflix.fragments.home

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.navigation.fragment.findNavController
import androidx.navigation.fragment.navArgs
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.streamflixreborn.streamflix.R
import com.streamflixreborn.streamflix.adapters.AppAdapter
import com.streamflixreborn.streamflix.databinding.FragmentGenreMobileBinding
import com.streamflixreborn.streamflix.models.Episode
import com.streamflixreborn.streamflix.models.Movie
import com.streamflixreborn.streamflix.models.TvShow
import com.streamflixreborn.streamflix.sync.SyncProviders
import com.streamflixreborn.streamflix.ui.SpacingItemDecoration
import com.streamflixreborn.streamflix.ui.browse.BrowseCards

/**
 * Full grid page opened when tapping a category header / arrow on the mobile Home screen.
 * Reuses `fragment_genre_mobile.xml` to stay consistent with the Material You 3 browse chrome.
 */
class CategoryMobileFragment : Fragment() {

    private var _binding: FragmentGenreMobileBinding? = null
    private val binding get() = _binding!!

    private val args by navArgs<CategoryMobileFragmentArgs>()
    private val appAdapter = AppAdapter()

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        _binding = FragmentGenreMobileBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val category = CategoryPageCache.get(args.name)
        val items = category?.list.orEmpty()

        binding.isLoading.root.isVisible = false
        binding.ctlGenre.title = category?.name?.takeIf { it.isNotBlank() } ?: args.name
        binding.tbGenre.setNavigationOnClickListener {
            requireActivity().onBackPressedDispatcher.onBackPressed()
        }

        val gridItems = items.mapNotNull { item ->
            when (item) {
                is Movie -> item.copy().apply { itemType = AppAdapter.Type.MOVIE_GRID_MOBILE_ITEM }
                is TvShow -> item.copy().apply { itemType = AppAdapter.Type.TV_SHOW_GRID_MOBILE_ITEM }
                is Episode -> item.copy().apply { itemType = AppAdapter.Type.EPISODE_CONTINUE_WATCHING_MOBILE_ITEM }
                else -> null
            }
        }

        binding.rvGenre.apply {
            val spanCount = BrowseCards.gridSpanCount(context)
            layoutManager = GridLayoutManager(context, spanCount).also { lm ->
                lm.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
                    override fun getSpanSize(position: Int): Int {
                        val type = AppAdapter.Type.entries[appAdapter.getItemViewType(position)]
                        return if (type == AppAdapter.Type.EPISODE_CONTINUE_WATCHING_MOBILE_ITEM) spanCount else 1
                    }
                }
            }
            adapter = appAdapter.apply {
                stateRestorationPolicy = RecyclerView.Adapter.StateRestorationPolicy.PREVENT_WHEN_EMPTY
                onMovieClickListener = { movie ->
                    SyncProviders.switchTo(movie.providerName)
                    findNavController().navigate(
                        R.id.movie,
                        Bundle().apply { putString("id", movie.id) },
                    )
                }
                onTvShowClickListener = { tvShow ->
                    SyncProviders.switchTo(tvShow.providerName)
                    findNavController().navigate(
                        R.id.tv_show,
                        Bundle().apply {
                            putString("id", tvShow.id)
                            putString("poster", tvShow.poster)
                            putString("banner", tvShow.banner)
                        },
                    )
                }
            }
            addItemDecoration(
                SpacingItemDecoration(resources.getDimensionPixelSize(R.dimen.browse_row_item_gap))
            )
        }

        binding.emptyGenre.root.isVisible = gridItems.isEmpty()
        appAdapter.submitList(gridItems)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
