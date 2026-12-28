package com.streamflixreborn.streamflix.adapters.viewholders

import com.streamflixreborn.streamflix.utils.FavoriteSync
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.KeyEvent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewGroup
import android.view.animation.AnimationUtils
import android.widget.ImageView
import android.widget.Toast
import android.widget.TextView
import com.google.android.material.button.MaterialButton
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.streamflixreborn.streamflix.ui.details.DetailsUi
import com.streamflixreborn.streamflix.ui.details.DetailsUi.setTextOrGone
import android.util.Log
import androidx.core.net.toUri
import androidx.core.view.isVisible
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.navigation.NavController
import androidx.navigation.findNavController
import androidx.recyclerview.widget.RecyclerView
import androidx.viewbinding.ViewBinding
import com.streamflixreborn.streamflix.providers.IptvProvider
import com.bumptech.glide.Glide
import com.bumptech.glide.load.resource.drawable.DrawableTransitionOptions
import com.streamflixreborn.streamflix.R
import com.streamflixreborn.streamflix.adapters.AppAdapter
import com.streamflixreborn.streamflix.database.AppDatabase
import com.streamflixreborn.streamflix.databinding.*
import com.streamflixreborn.streamflix.fragments.home.HomeTvFragment
import com.streamflixreborn.streamflix.fragments.home.HomeTvFragmentDirections
import androidx.core.content.ContextCompat
import android.app.AlertDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import com.streamflixreborn.streamflix.downloads.DownloadUtil
import com.streamflixreborn.streamflix.downloads.SeasonDownloads
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.streamflixreborn.streamflix.fragments.movie.MovieMobileFragmentDirections
import com.streamflixreborn.streamflix.fragments.tv_show.TvShowMobileFragmentDirections
import com.streamflixreborn.streamflix.fragments.tv_show.TvShowTvFragmentDirections
import com.streamflixreborn.streamflix.fragments.movies.MoviesMobileFragmentDirections
import com.streamflixreborn.streamflix.fragments.movies.MoviesTvFragmentDirections
import com.streamflixreborn.streamflix.fragments.search.SearchMobileFragmentDirections
import com.streamflixreborn.streamflix.fragments.search.SearchTvFragmentDirections
import com.streamflixreborn.streamflix.fragments.genre.GenreMobileFragmentDirections
import com.streamflixreborn.streamflix.fragments.genre.GenreTvFragmentDirections
import com.streamflixreborn.streamflix.fragments.people.PeopleMobileFragmentDirections
import com.streamflixreborn.streamflix.fragments.people.PeopleTvFragmentDirections
import com.streamflixreborn.streamflix.fragments.home.HomeMobileFragmentDirections
import com.streamflixreborn.streamflix.models.Episode
import com.streamflixreborn.streamflix.models.Movie
import com.streamflixreborn.streamflix.models.Season
import com.streamflixreborn.streamflix.models.TvShow
import com.streamflixreborn.streamflix.models.Video
import com.streamflixreborn.streamflix.ui.SpacingItemDecoration
import com.streamflixreborn.streamflix.ui.browse.BrowseCards
import com.streamflixreborn.streamflix.ui.ShowOptionsMobileDialog
import com.streamflixreborn.streamflix.ui.ShowOptionsTvDialog
import com.streamflixreborn.streamflix.utils.UserPreferences
import com.streamflixreborn.streamflix.utils.format
import com.streamflixreborn.streamflix.utils.toActivity
import com.streamflixreborn.streamflix.utils.getCurrentFragment
import com.streamflixreborn.streamflix.utils.dp
import com.streamflixreborn.streamflix.utils.loadTvShowBanner
import com.streamflixreborn.streamflix.utils.loadTvShowCardArtwork
import com.streamflixreborn.streamflix.utils.loadTvShowPoster
import com.streamflixreborn.streamflix.utils.ArtworkRepair
import com.streamflixreborn.streamflix.providers.Provider
import java.util.Locale

class TvShowViewHolder(
    private val _binding: ViewBinding
) : RecyclerView.ViewHolder(
    _binding.root
) {

    private val context = itemView.context
    private val database: AppDatabase
        get() = AppDatabase.getInstance(context)
    private lateinit var tvShow: TvShow
    private var onTvShowClick: ((TvShow) -> Unit)? = null
    private var onTvShowLongClick: ((TvShow) -> Unit)? = null
    private var onTvShowKey: ((TvShow, KeyEvent) -> Boolean)? = null
    private var itemSelected: Boolean = false
    private var ribbonStateJob: Job? = null

    val childRecyclerView: RecyclerView?
        get() = when (_binding) {
            is ContentTvShowSeasonsMobileBinding -> _binding.rvTvShowSeasons
            is ContentTvShowSeasonsTvBinding -> _binding.hgvTvShowSeasons
            is ContentTvShowCastMobileBinding -> _binding.rvTvShowCast
            is ContentTvShowCastTvBinding -> _binding.hgvTvShowCast
            is ContentTvShowRecommendationsMobileBinding -> _binding.rvTvShowRecommendations
            is ContentTvShowRecommendationsTvBinding -> _binding.hgvTvShowRecommendations
            else -> null
        }

    fun bind(
        tvShow: TvShow,
        onTvShowClick: ((TvShow) -> Unit)? = null,
        onTvShowLongClick: ((TvShow) -> Unit)? = null,
        onTvShowKey: ((TvShow, KeyEvent) -> Boolean)? = null,
        itemSelected: Boolean = false,
        rank: Int = 0,
    ) {
        this.tvShow = tvShow
        this.onTvShowClick = onTvShowClick
        this.onTvShowLongClick = onTvShowLongClick
        this.onTvShowKey = onTvShowKey
        this.itemSelected = itemSelected

        when (_binding) {
            is ItemTvShowMobileBinding -> displayMobileItem(_binding, rank)
            is ItemTvShowTvBinding -> displayTvItem(_binding)
            is ItemTvShowGridMobileBinding -> displayGridMobileItem(_binding)
            is ItemTvShowGridBinding -> displayGridTvItem(_binding)
            is ItemCategorySwiperMobileBinding -> displaySwiperMobileItem(_binding)

            is ContentTvShowMobileBinding -> displayTvShowMobile(_binding)
            is ContentTvShowTvBinding -> displayTvShowTv(_binding)
            is ContentTvShowSeasonsMobileBinding -> displaySeasonsMobile(_binding)
            is ContentTvShowSeasonsTvBinding -> displaySeasonsTv(_binding)
            is ContentTvShowDirectorsMobileBinding -> displayDirectorsMobile(_binding)
            is ContentTvShowDirectorsTvBinding -> displayDirectorsTv(_binding)
            is ContentTvShowCastMobileBinding -> displayCastMobile(_binding)
            is ContentTvShowCastTvBinding -> displayCastTv(_binding)
            is ContentTvShowRecommendationsMobileBinding -> displayRecommendationsMobile(_binding)
            is ContentTvShowRecommendationsTvBinding -> displayRecommendationsTv(_binding)
        }
    }

    fun setItemSelected(selected: Boolean) {
        itemSelected = selected
        when (_binding) {
            is ItemTvShowGridMobileBinding -> {
                _binding.root.isActivated = selected
                applyMobileSelection(_binding.root)
            }
            is ItemTvShowGridBinding -> _binding.root.isActivated = selected
        }
    }

    private fun isIptvProvider(): Boolean {
        val name = tvShow.providerName ?: UserPreferences.currentProvider?.name ?: ""
        val provider = Provider.providers.keys.find { it.name == name }
        return provider is IptvProvider
    }

    private fun episodeBadgeText(): String {
        if (isIptvProvider()) return ""
        return tvShow.lastPlayedEpisode?.let { "E${it.number}" }
            ?: tvShow.seasons.lastOrNull()?.episodes?.lastOrNull()?.let { "E${it.number}" }
            ?: tvShow.released?.format("yyyy")
            ?: context.getString(R.string.tv_show_item_type)
    }

    private fun checkProviderAndRun(action: () -> Unit) {
        if (!tvShow.providerName.isNullOrBlank() && tvShow.providerName != UserPreferences.currentProvider?.name) {
            Provider.providers.keys.find { it.name == tvShow.providerName }?.let {
                UserPreferences.currentProvider = it
            }
        }
        action()
    }

    private fun handleDirectPlay(navController: NavController) {
        val videoType = Video.Type.Episode(
            id = tvShow.id,
            number = 1,
            title = tvShow.title,
            poster = tvShow.poster,
            overview = tvShow.overview,
            tvShow = Video.Type.Episode.TvShow(
                id = tvShow.id,
                title = tvShow.title,
                poster = tvShow.poster,
                banner = tvShow.banner,
                releaseDate = tvShow.released?.format("yyyy-MM-dd"),
                imdbId = tvShow.imdbId,
            ),
            season = Video.Type.Episode.Season(
                number = 1,
                title = "Live",
            ),
        )
        
        val args = Bundle().apply {
            putString("id", tvShow.id)
            putString("title", tvShow.title)
            putString("subtitle", tvShow.title)
            putSerializable("videoType", videoType)
        }
        navController.navigate(R.id.player, args)
    }

    private fun tvShowArgs(): Bundle {
        return Bundle().apply {
            putString("id", tvShow.id)
            putString("poster", tvShow.poster)
            putString("banner", tvShow.banner)
        }
    }

    private fun resolveEpisodeSeason(episode: Episode?): Season? {
        if (episode == null) return null

        val currentSeason = episode.season
        val seasonKey = episode.id.substringBeforeLast("/", "")
            .takeIf { it.isNotBlank() }
        if (currentSeason != null && currentSeason.number != 0) {
            return currentSeason
        }

        return tvShow.seasons.firstOrNull { season ->
            season.id == seasonKey ||
                season.id == currentSeason?.id ||
                season.episodes.any { it.id == episode.id } ||
                (episode.number != 0 && season.episodes.any { it.number == episode.number && it.title == episode.title })
        } ?: currentSeason
    }

    private fun setPoster(imageView: ImageView) {
        imageView.scaleType = if (isIptvProvider()) ImageView.ScaleType.FIT_CENTER else ImageView.ScaleType.CENTER_CROP
        imageView.loadTvShowPoster(tvShow) {
            transition(DrawableTransitionOptions.withCrossFade())
        }
    }

    private fun displayMobileItem(binding: ItemTvShowMobileBinding, rank: Int = 0) {
        BrowseCards.attachPress(binding.root)
        binding.root.setOnClickListener {
            onTvShowClick?.let { listener ->
                listener(tvShow)
                return@setOnClickListener
            }
            checkProviderAndRun {
                if (isIptvProvider()) {
                    handleDirectPlay(binding.root.findNavController())
                } else {
                    binding.root.findNavController().navigate(R.id.tv_show, tvShowArgs())
                }
            }
        }
        binding.root.setOnLongClickListener {
            onTvShowLongClick?.let { listener ->
                listener(tvShow)
                return@setOnLongClickListener true
            }
            ShowOptionsMobileDialog(context, tvShow).show()
            true
        }
        binding.tvTvShowInitial.text = BrowseCards.initial(tvShow.title)
        setPoster(binding.ivTvShowPoster)
        bindRibbons(binding.ivTvShowFavoriteRibbon, binding.ivTvShowWatchedRibbon)
        BrowseCards.bindRating(binding.tvTvShowRating, tvShow.rating, tvShow.released)
        binding.tvRankNumber.apply {
            if (rank > 0) {
                text = rank.toString()
                visibility = View.VISIBLE
            } else {
                visibility = View.GONE
            }
        }
        binding.tvTvShowQuality.apply {
            text = tvShow.quality ?: ""
            isVisible = !text.isNullOrEmpty()
        }
        binding.pbTvShowProgress.apply {
            val watchHistory = tvShow.episodeToWatch?.watchHistory
            progress = BrowseCards.progressPercent(watchHistory)
            isVisible = watchHistory != null
        }
        binding.tvTvShowLastEpisode.text = episodeBadgeText()
        binding.tvTvShowTitle.text = tvShow.title
    }

    private fun displayTvItem(binding: ItemTvShowTvBinding) {
        binding.root.apply {
            setOnClickListener {
                onTvShowClick?.let { listener ->
                    listener(tvShow)
                    return@setOnClickListener
                }
                checkProviderAndRun {
                    if (isIptvProvider()) {
                        handleDirectPlay(findNavController())
                    } else {
                        findNavController().navigate(R.id.tv_show, tvShowArgs())
                    }
                }
            }
            setOnLongClickListener {
                onTvShowLongClick?.let { listener ->
                    listener(tvShow)
                    return@setOnLongClickListener true
                }
                ShowOptionsTvDialog(context, tvShow).show()
                true
            }
        }
        BrowseCards.attachTvFocus(
            binding.root,
            binding.tvTvShowTitle,
            binding.tvTvShowLastEpisode,
            binding.tvTvShowQuality,
        ) { hasFocus ->
            (context.toActivity()?.getCurrentFragment() as? HomeTvFragment)?.let { fragment ->
                if (hasFocus) fragment.focusHero(tvShow) else fragment.releasePinnedBackground()
            }
        }
        binding.tvTvShowInitial.text = BrowseCards.initial(tvShow.title)
        setPoster(binding.ivTvShowPoster)
        bindRibbons(binding.ivTvShowFavoriteRibbon, binding.ivTvShowWatchedRibbon)
        BrowseCards.bindRating(binding.tvTvShowRating, tvShow.rating, tvShow.released)
        binding.tvTvShowQuality.apply {
            text = tvShow.quality ?: ""
            isVisible = !text.isNullOrEmpty()
        }
        binding.pbTvShowProgress.apply {
            val watchHistory = tvShow.episodeToWatch?.watchHistory
            progress = BrowseCards.progressPercent(watchHistory)
            isVisible = watchHistory != null
        }
        binding.tvTvShowLastEpisode.text = episodeBadgeText()
        binding.tvTvShowTitle.text = tvShow.title
    }

    private fun displayGridMobileItem(binding: ItemTvShowGridMobileBinding) {
        BrowseCards.attachPress(binding.root)
        binding.root.alpha = 1f
        binding.root.isActivated = itemSelected
        applyMobileSelection(binding.root)
        binding.root.setOnKeyListener { _, _, event -> onTvShowKey?.invoke(tvShow, event) ?: false }
        binding.root.setOnClickListener {
            onTvShowClick?.let { listener ->
                listener(tvShow)
                return@setOnClickListener
            }
            checkProviderAndRun {
                if (isIptvProvider()) {
                    handleDirectPlay(binding.root.findNavController())
                } else {
                    binding.root.findNavController().navigate(R.id.tv_show, tvShowArgs())
                }
            }
        }
        binding.root.setOnLongClickListener {
            onTvShowLongClick?.let { listener ->
                listener(tvShow)
                return@setOnLongClickListener true
            }
            ShowOptionsMobileDialog(context, tvShow).show()
            true
        }
        binding.tvTvShowInitial.text = BrowseCards.initial(tvShow.title)
        setPoster(binding.ivTvShowPoster)
        bindRibbons(binding.ivTvShowFavoriteRibbon, binding.ivTvShowWatchedRibbon)
        BrowseCards.bindRating(binding.tvTvShowRating, tvShow.rating, tvShow.released)
        binding.tvTvShowQuality.apply {
            text = tvShow.quality ?: ""
            isVisible = !text.isNullOrEmpty()
        }
        binding.pbTvShowProgress.apply {
            val watchHistory = tvShow.episodeToWatch?.watchHistory
            progress = BrowseCards.progressPercent(watchHistory)
            isVisible = watchHistory != null
        }
        binding.tvTvShowLastEpisode.text = episodeBadgeText()
        binding.tvTvShowTitle.text = tvShow.title
    }

    private fun displayGridTvItem(binding: ItemTvShowGridBinding) {
        binding.root.apply {
            alpha = 1f
            isActivated = itemSelected
            setOnKeyListener { _, _, event -> onTvShowKey?.invoke(tvShow, event) ?: false }
            setOnClickListener {
                onTvShowClick?.let { listener ->
                    listener(tvShow)
                    return@setOnClickListener
                }
                checkProviderAndRun {
                    if (isIptvProvider()) {
                        handleDirectPlay(findNavController())
                    } else {
                        findNavController().navigate(R.id.tv_show, tvShowArgs())
                    }
                }
            }
            setOnLongClickListener {
                onTvShowLongClick?.let { listener ->
                    listener(tvShow)
                    return@setOnLongClickListener true
                }
                ShowOptionsTvDialog(context, tvShow).show()
                true
            }
        }
        BrowseCards.attachTvFocus(
            binding.root,
            binding.tvTvShowTitle,
            binding.tvTvShowLastEpisode,
            binding.tvTvShowQuality,
        )
        binding.tvTvShowInitial.text = BrowseCards.initial(tvShow.title)
        setPoster(binding.ivTvShowPoster)
        bindRibbons(binding.ivTvShowFavoriteRibbon, binding.ivTvShowWatchedRibbon)
        BrowseCards.bindRating(binding.tvTvShowRating, tvShow.rating, tvShow.released)
        binding.tvTvShowQuality.apply {
            text = tvShow.quality ?: ""
            isVisible = !text.isNullOrEmpty()
        }
        binding.pbTvShowProgress.apply {
            val watchHistory = tvShow.episodeToWatch?.watchHistory
            progress = BrowseCards.progressPercent(watchHistory)
            isVisible = watchHistory != null
        }
        binding.tvTvShowLastEpisode.text = episodeBadgeText()
        binding.tvTvShowTitle.text = tvShow.title
    }

    private fun applyMobileSelection(view: View) {
        if (itemSelected) {
            val width = (4 * context.resources.displayMetrics.density).toInt()
            view.background = GradientDrawable().apply {
                setColor(Color.TRANSPARENT)
                setStroke(width, ContextCompat.getColor(context, R.color.favorite_selected))
            }
            view.setPadding(width, width, width, width)
        } else {
            view.background = null
            view.setPadding(0, 0, 0, 0)
        }
    }

    private fun isPackageInstalled(packageName: String): Boolean {
        return try {
            context.packageManager.getPackageInfo(packageName, 0)
            true
        } catch (e: Exception) {
            false
        }
    }

    private fun getInstalledSmartTubePackages(): List<String> {
        val installed = mutableListOf<String>()
        if (isPackageInstalled("org.smarttube.stable")) installed.add("org.smarttube.stable")
        if (isPackageInstalled("org.smarttube.beta")) installed.add("org.smarttube.beta")
        return installed
    }

    private fun launchSmartTube(packageName: String, trailerUrl: String) {
        val intent = Intent(Intent.ACTION_VIEW, trailerUrl.toUri())
        intent.setPackage(packageName)
        context.startActivity(intent)
    }

    private fun launchTizenTube(trailerUrl: String) {
        val intent = Intent(Intent.ACTION_VIEW, trailerUrl.toUri())
        intent.setPackage("io.gh.reisxd.tizentube.cobalt")
        context.startActivity(intent)
    }

    private fun showSmartTubeVersionDialog(packages: List<String>, trailerUrl: String, shouldSavePreference: Boolean) {

        val items = packages.map { pkg ->
            if (pkg == "org.smarttube.stable") context.getString(R.string.smarttube_stable)
            else context.getString(R.string.smarttube_beta)
        }.toTypedArray()

        AlertDialog.Builder(context)
            .setTitle(context.getString(R.string.choose_smarttube_version))
            .setItems(items) { _, which ->
                val selectedPackage = packages[which]

                if (shouldSavePreference) {
                    UserPreferences.setProfilePreferenceString("preferred_smarttube_package", selectedPackage)
                }

                launchSmartTube(selectedPackage, trailerUrl)
            }.show()
    }

    private fun handleSmartTubeSelection(trailerUrl: String) {
        val savedPackage = UserPreferences.getProfilePreferenceString("preferred_smarttube_package")
        val stPackages = getInstalledSmartTubePackages()

        if (stPackages.isEmpty()) {
            context.startActivity(Intent(Intent.ACTION_VIEW, trailerUrl.toUri()))
            return
        }

        if (stPackages.size == 1) {
            launchSmartTube(stPackages[0], trailerUrl)
            return
        }

        if (savedPackage != null && stPackages.contains(savedPackage)) {
            launchSmartTube(savedPackage, trailerUrl)
        } else {
            showSmartTubeVersionDialog(stPackages, trailerUrl, true)
        }
    }

    private fun safeLaunchYoutube(intent: Intent) {
        try {
            context.startActivity(intent)
        } catch (e: Exception) {
            Log.e("TvShowViewHolder", "Failed to launch YouTube intent", e)
            Toast.makeText(context, context.getString(R.string.player_external_player_error_video), Toast.LENGTH_SHORT).show()
        }
    }

    private fun handleTrailerClick(trailer: String) {
        val youtubeIntent = Intent(Intent.ACTION_VIEW, trailer.toUri())
        val preferredPlayer = UserPreferences.getProfilePreferenceString("preferred_player", "ask")

        when (preferredPlayer) {
            "smarttube" -> {
                handleSmartTubeSelection(trailer)
            }
            "smarttube_stable" -> {
                launchSmartTube("org.smarttube.stable", trailer)
            }
            "smarttube_beta" -> {
                launchSmartTube("org.smarttube.beta", trailer)
            }
            "tizentube" -> {
                if (isPackageInstalled("io.gh.reisxd.tizentube.cobalt")) {
                    launchTizenTube(trailer)
                } else {
                    safeLaunchYoutube(youtubeIntent)
                }
            }
            "youtube" -> {
                safeLaunchYoutube(youtubeIntent)
            }
            else -> {
                val stPackages = getInstalledSmartTubePackages()
                val isTizenInstalled = isPackageInstalled("io.gh.reisxd.tizentube.cobalt")

                val options = mutableListOf<Pair<String, () -> Unit>>()
                options.add(context.getString(R.string.youtube) to {
                    safeLaunchYoutube(youtubeIntent)
                })

                if (stPackages.isNotEmpty()) {
                    options.add(context.getString(R.string.smarttube) to {
                        if (stPackages.size > 1) {
                            showSmartTubeVersionDialog(stPackages, trailer, false)
                        } else {
                            launchSmartTube(stPackages[0], trailer)
                        }
                    })
                }

                if (isTizenInstalled) {
                    options.add(context.getString(R.string.tizentube) to {
                        launchTizenTube(trailer)
                    })
                }

                if (options.size > 1) {
                    AlertDialog.Builder(context)
                        .setTitle(context.getString(R.string.watch_trailer_with))
                        .setItems(options.map { it.first }.toTypedArray()) { _, which ->
                            options[which].second.invoke()
                        }.show()
                } else {
                    safeLaunchYoutube(youtubeIntent)
                }
            }
        }
    }

    private fun displaySwiperMobileItem(binding: ItemCategorySwiperMobileBinding) {
        BrowseCards.bindHeroMask(binding.mflSwiper, binding.clSwiperContent)
        binding.ivSwiperBackground.loadTvShowCardArtwork(tvShow) {
            centerCrop().transition(DrawableTransitionOptions.withCrossFade())
        }
        binding.tvSwiperTitle.text = tvShow.title
        binding.tvSwiperTvShowLastEpisode.text = if (isIptvProvider()) "" else tvShow.seasons.lastOrNull()?.episodes?.lastOrNull()?.let { "E${it.number}" } ?: context.getString(R.string.tv_show_item_type)
        binding.tvSwiperTvShowLastEpisode.isVisible = !binding.tvSwiperTvShowLastEpisode.text.isNullOrEmpty()

        binding.tvSwiperQuality.apply {
            text = tvShow.quality
            isVisible = !text.isNullOrEmpty()
        }

        binding.tvSwiperReleased.apply {
            text = tvShow.released?.format("yyyy")
            isVisible = !text.isNullOrEmpty()
        }

        binding.tvSwiperRating.apply {
            text = BrowseCards.ratingValue(tvShow.rating)
            isVisible = !text.isNullOrEmpty()
        }
        binding.ivSwiperRatingIcon.isVisible = binding.tvSwiperRating.isVisible

        binding.tvSwiperOverview.text = tvShow.overview

        val openDetails = { binding.root.findNavController().navigate(R.id.tv_show, tvShowArgs()) }
        binding.root.setOnClickListener {
            if (isIptvProvider()) handleDirectPlay(binding.root.findNavController()) else openDetails()
        }
        binding.root.setOnLongClickListener {
            ShowOptionsMobileDialog(context, tvShow).show()
            true
        }
        if (isIptvProvider()) {
            // Live channel: Play starts it, More info opens the channel page.
            binding.btnSwiperWatchNow.setText(R.string.browse_play)
            binding.btnSwiperWatchNow.setOnClickListener { handleDirectPlay(binding.root.findNavController()) }
            binding.btnSwiperMoreInfo.isVisible = false
            binding.btnSwiperMoreInfo.setOnClickListener(null)
        } else {
            // Episodes are picked on the show page, so a single "Watch now" action leads there.
            binding.btnSwiperWatchNow.setText(R.string.home_swiper_watch_now)
            binding.btnSwiperWatchNow.setOnClickListener { openDetails() }
            binding.btnSwiperMoreInfo.isVisible = false
            binding.btnSwiperMoreInfo.setOnClickListener(null)
        }
        binding.pbSwiperProgress.isVisible = false
    }

    private fun bindRibbons(favoriteRibbon: View, watchedRibbon: View) {
        ribbonStateJob?.cancel()

        val boundTvShowId = tvShow.id
        favoriteRibbon.isVisible = tvShow.isFavorite
        watchedRibbon.isVisible = false
        val lifecycleOwner = itemView.findViewTreeLifecycleOwner()
            ?: context.toActivity()
            ?: return

        ribbonStateJob = lifecycleOwner.lifecycleScope.launch {
            combine(
                database.tvShowDao().getByIdAsFlow(boundTvShowId),
                database.episodeDao().isTvShowFullyWatchedAsFlow(boundTvShowId),
            ) { persistedTvShow, isFullyWatched ->
                (persistedTvShow?.isFavorite ?: tvShow.isFavorite) to isFullyWatched
            }.collect { (isFavorite, isFullyWatched) ->
                if (tvShow.id == boundTvShowId) {
                    favoriteRibbon.isVisible = isFavorite
                    watchedRibbon.isVisible = isFullyWatched
                }
            }
        }
    }

    /** Shared header metadata: title, year · runtime · rating · quality, overview. */
    private fun bindTvShowMeta(
        title: TextView,
        released: TextView,
        runtime: TextView,
        rating: TextView,
        quality: TextView,
        overview: TextView,
    ) {
        title.text = tvShow.title
        released.setTextOrGone(tvShow.released?.format("yyyy"))
        runtime.setTextOrGone(
            DetailsUi.runtime(context, tvShow.runtime, R.string.tv_show_runtime_hours_minutes, R.string.tv_show_runtime_minutes)
        )
        rating.text = DetailsUi.rating(tvShow.rating)
        (rating.parent as? View)?.contentDescription =
            context.getString(R.string.details_rating_content_description, rating.text)
        quality.setTextOrGone(tvShow.quality)
        overview.text = tvShow.overview
    }

    /** Play the next episode to watch (or the IPTV stream); same navigation as before. */
    private fun bindTvShowWatchNow(button: MaterialButton, progressBar: LinearProgressIndicator) {
        val episodeToWatch = tvShow.episodeToWatch
        val episodeSeason = resolveEpisodeSeason(episodeToWatch)
        button.apply {
            isVisible = episodeToWatch != null
            setOnClickListener {
                if (isIptvProvider()) {
                    handleDirectPlay(findNavController())
                } else {
                    val videoType = Video.Type.Episode(
                        id = episodeToWatch!!.id,
                        number = episodeToWatch.number,
                        title = episodeToWatch.title,
                        poster = episodeToWatch.poster,
                        overview = episodeToWatch.overview,
                        tvShow = Video.Type.Episode.TvShow(
                            id = tvShow.id,
                            title = tvShow.title,
                            poster = tvShow.poster,
                            banner = tvShow.banner,
                            releaseDate = tvShow.released?.format("yyyy-MM-dd"),
                            imdbId = tvShow.imdbId,
                        ),
                        season = Video.Type.Episode.Season(
                            number = episodeSeason?.number ?: 1,
                            title = episodeSeason?.title ?: "",
                        ),
                    )
                    val args = Bundle().apply {
                        putString("id", episodeToWatch.id)
                        putString("title", tvShow.title)
                        putString("subtitle", "S${videoType.season.number} E${videoType.number}  •  ${videoType.title}")
                        putSerializable("videoType", videoType)
                    }
                    findNavController().navigate(R.id.player, args)
                }
            }
            text = if (isIptvProvider()) context.getString(R.string.movie_watch_now) else context.getString(R.string.tv_show_watch_season_episode, episodeSeason?.number ?: 1, episodeToWatch?.number ?: 1)
        }

        val watchHistory = episodeToWatch?.watchHistory
        progressBar.progress = DetailsUi.progressPercent(watchHistory) ?: 0
        progressBar.isVisible = watchHistory != null
    }

    private fun bindTvShowTrailer(button: View) {
        val trailer = tvShow.trailer
        button.setOnClickListener {
            if (trailer != null) handleTrailerClick(trailer)
        }
        button.isVisible = trailer != null
    }

    private fun bindTvShowFavorite(button: MaterialButton) {
        button.setOnClickListener {
            // The coroutine below sets the real state; undo the button's own toggle meanwhile.
            button.isChecked = tvShow.isFavorite
            checkProviderAndRun {
                itemView.findViewTreeLifecycleOwner()?.lifecycleScope?.launch(Dispatchers.IO) {
                    val dao = database.tvShowDao()
                    val current = dao.getById(tvShow.id)?.isFavorite ?: false
                    val newValue = !current
                    val resolvedTvShow = ArtworkRepair.resolveTvShowForFavorite(context, tvShow, newValue)

                    dao.upsertFavorite(resolvedTvShow, newValue)
                    FavoriteSync.tvShow(context, resolvedTvShow, newValue)

                    withContext(Dispatchers.Main) {
                        tvShow.poster = resolvedTvShow.poster
                        tvShow.banner = resolvedTvShow.banner
                        tvShow.isFavorite = newValue
                        button.isChecked = newValue
                    }
                }
            }
        }
        button.isChecked = tvShow.isFavorite
    }

    private fun displayTvShowMobile(binding: ContentTvShowMobileBinding) {
        binding.ivTvShowPoster.visibility = View.GONE
        bindTvShowMeta(
            binding.tvTvShowTitle,
            binding.tvTvShowReleased,
            binding.tvTvShowRuntime,
            binding.tvTvShowRating,
            binding.tvTvShowQuality,
            binding.tvTvShowOverview,
        )
        DetailsUi.bindGenreChips(binding.cgTvShowGenres, binding.hsvTvShowGenres, tvShow.genres)

        // Collapsible overview ("Read more" / "Show less")
        binding.tvTvShowOverview.maxLines = 3
        var expanded = false
        binding.tvTvShowOverviewToggle.visibility = View.GONE
        binding.tvTvShowOverviewToggle.text = "Read more"
        binding.tvTvShowOverview.post {
            val layout = binding.tvTvShowOverview.layout
            val truncated = layout != null && layout.lineCount > 0 && layout.getEllipsisCount(layout.lineCount - 1) > 0
            binding.tvTvShowOverviewToggle.isVisible = truncated
        }
        binding.tvTvShowOverviewToggle.setOnClickListener {
            expanded = !expanded
            binding.tvTvShowOverview.maxLines = if (expanded) Int.MAX_VALUE else 3
            binding.tvTvShowOverviewToggle.text = if (expanded) "Show less" else "Read more"
        }

        // Material You 3 Details Info Card
        val runtimeText = tvShow.runtime?.takeIf { it > 0 }?.let { "$it min" }
        val releaseText = tvShow.released?.let {
            java.text.SimpleDateFormat("MMM d, yyyy", java.util.Locale.getDefault()).format(it.time)
        }
        val ratingText = tvShow.rating?.takeIf { it > 0 }?.let {
            String.format(java.util.Locale.ROOT, "★ %.1f / 10", it)
        }
        val creatorsText = tvShow.directors.mapNotNull { it.name.takeIf(String::isNotBlank) }
            .joinToString(", ")
            .takeIf { it.isNotBlank() }

        binding.rowTvShowInfoRuntime.isVisible = runtimeText != null
        binding.tvTvShowInfoRuntime.text = runtimeText.orEmpty()

        binding.divTvShowInfoRelease.isVisible = runtimeText != null && releaseText != null
        binding.rowTvShowInfoRelease.isVisible = releaseText != null
        binding.tvTvShowInfoRelease.text = releaseText.orEmpty()

        val hasBeforeRating = runtimeText != null || releaseText != null
        binding.divTvShowInfoRating.isVisible = hasBeforeRating && ratingText != null
        binding.rowTvShowInfoRating.isVisible = ratingText != null
        binding.tvTvShowInfoRating.text = ratingText.orEmpty()

        val hasBeforeDirectors = hasBeforeRating || ratingText != null
        binding.divTvShowInfoDirectors.isVisible = hasBeforeDirectors && creatorsText != null
        binding.rowTvShowInfoDirectors.isVisible = creatorsText != null
        binding.tvTvShowInfoDirectors.text = creatorsText.orEmpty()

        binding.cardTvShowInfo.isVisible = runtimeText != null || releaseText != null || ratingText != null || creatorsText != null

        bindTvShowWatchNow(binding.btnTvShowWatchNow, binding.pbTvShowProgressEpisode)
        binding.sbTvShowPlay.isVisible = binding.btnTvShowWatchNow.isVisible

        binding.btnTvShowPlayOptions.setOnClickListener {
            val actions = buildList {
                tvShow.trailer?.let { trailer ->
                    add(DetailsUi.MenuAction(context.getString(R.string.tv_show_trailer)) {
                        handleTrailerClick(trailer)
                    })
                }
                add(DetailsUi.MenuAction(context.getString(R.string.details_more_options)) {
                    ShowOptionsMobileDialog(context, tvShow).show()
                })
            }
            DetailsUi.showSplitMenu(binding.btnTvShowPlayOptions, binding.sbTvShowPlay, actions)
        }

        bindTvShowTrailer(binding.btnTvShowTrailer)
        bindTvShowFavorite(binding.btnTvShowFavorite)
        bindTvShowDownload(binding.btnTvShowDownload)
    }

    /** Download tile: pick a season (unwatched only), all seasons, or a single episode. */
    private fun bindTvShowDownload(button: View) {
        val seasons = tvShow.seasons.sortedBy { it.number }
        button.isVisible = DownloadUtil.isSupported(context) && seasons.isNotEmpty()
        button.setOnClickListener {
            val popup = android.widget.PopupMenu(context, button)
            val idAll = seasons.size
            val idPickEpisode = seasons.size + 1
            popup.menu.add(0, idPickEpisode, 0, context.getString(R.string.downloads_choose_episode))
            seasons.forEachIndexed { index, season ->
                popup.menu.add(0, index, index + 1, season.title?.takeIf { it.isNotBlank() }
                    ?: context.getString(R.string.downloads_season_n, season.number))
            }
            if (seasons.size > 1) popup.menu.add(0, idAll, seasons.size + 1, context.getString(R.string.downloads_all_seasons))
            popup.setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    idPickEpisode -> {
                        if (seasons.size == 1) {
                            showEpisodeDownloadPicker(seasons.first())
                        } else {
                            val labels = seasons.map { s ->
                                s.title?.takeIf { it.isNotBlank() }
                                    ?: context.getString(R.string.downloads_season_n, s.number)
                            }.toTypedArray()
                            com.google.android.material.dialog.MaterialAlertDialogBuilder(context)
                                .setTitle(R.string.downloads_pick_season)
                                .setItems(labels) { _, which -> showEpisodeDownloadPicker(seasons[which]) }
                                .setNegativeButton(R.string.download_cancel, null)
                                .show()
                        }
                    }
                    else -> {
                        val chosen = if (item.itemId == idAll) seasons else listOf(seasons[item.itemId])
                        MainScope().launch {
                            val queued = withContext(Dispatchers.IO) {
                                SeasonDownloads.downloadSeasons(context, tvShow, chosen, skipWatched = true)
                            }
                            android.widget.Toast.makeText(
                                context,
                                if (queued > 0) context.getString(R.string.downloads_season_started, queued)
                                else context.getString(R.string.downloads_season_nothing_new),
                                android.widget.Toast.LENGTH_SHORT,
                            ).show()
                        }
                    }
                }
                true
            }
            popup.show()
        }
    }

    private fun showEpisodeDownloadPicker(season: com.streamflixreborn.streamflix.models.Season) {
        MainScope().launch {
            val episodes = withContext(Dispatchers.IO) {
                com.streamflixreborn.streamflix.sync.SyncProviders.switchTo(tvShow.providerName)
                val provider = UserPreferences.currentProvider ?: return@withContext emptyList()
                SeasonDownloads.loadEpisodes(provider, tvShow, listOf(season), context)
                    .sortedBy { it.number }
            }
            if (episodes.isEmpty()) {
                android.widget.Toast.makeText(context, R.string.download_error_no_servers, android.widget.Toast.LENGTH_SHORT).show()
                return@launch
            }
            val labels = episodes.map { ep ->
                val title = ep.title?.takeIf { it.isNotBlank() } ?: context.getString(R.string.episode_number, ep.number)
                val tags = buildList {
                    if (ep.isWatched) add(context.getString(R.string.downloads_episode_watched))
                    val target = SeasonDownloads.targetFor(context, ep)
                    if (target != null && com.streamflixreborn.streamflix.downloads.DownloadTracker.item(target.id)?.status ==
                        com.streamflixreborn.streamflix.downloads.DownloadTracker.Status.COMPLETED
                    ) {
                        add(context.getString(R.string.download_state_completed))
                    }
                }
                val suffix = if (tags.isEmpty()) "" else " (${tags.joinToString(", ")})"
                "E${ep.number} · $title$suffix"
            }.toTypedArray()
            val seasonTitle = season.title?.takeIf { it.isNotBlank() }
                ?: context.getString(R.string.downloads_season_n, season.number)
            com.google.android.material.dialog.MaterialAlertDialogBuilder(context)
                .setTitle(seasonTitle)
                .setItems(labels) { _, which ->
                    val ep = episodes[which]
                    val target = SeasonDownloads.targetFor(context, ep) ?: return@setItems
                    com.streamflixreborn.streamflix.downloads.DownloadActions.requestNotificationPermission(
                        com.streamflixreborn.streamflix.downloads.DownloadActions.activityOf(context)
                    )
                    com.streamflixreborn.streamflix.sync.SyncProviders.switchTo(tvShow.providerName)
                    com.streamflixreborn.streamflix.downloads.DownloadStarter.start(context, target)
                }
                .setNegativeButton(R.string.download_cancel, null)
                .show()
        }
    }

    private fun displayTvShowTv(binding: ContentTvShowTvBinding) {
        bindTvShowMeta(
            binding.tvTvShowTitle,
            binding.tvTvShowReleased,
            binding.tvTvShowRuntime,
            binding.tvTvShowRating,
            binding.tvTvShowQuality,
            binding.tvTvShowOverview,
        )
        binding.tvTvShowGenres.setTextOrGone(tvShow.genres.joinToString("  ·  ") { it.name })

        bindTvShowWatchNow(binding.btnTvShowWatchNow, binding.pbTvShowProgressEpisode)
        bindTvShowTrailer(binding.btnTvShowTrailer)
        bindTvShowFavorite(binding.btnTvShowFavorite)

        DetailsUi.attachTvButtonFocus(
            binding.btnTvShowWatchNow,
            binding.btnTvShowTrailer,
            binding.btnTvShowFavorite,
        )
    }

    private fun displaySeasonsMobile(binding: ContentTvShowSeasonsMobileBinding) {
        binding.rvTvShowSeasons.apply {
            adapter = AppAdapter().apply { submitList(tvShow.seasons.onEach { it.itemType = AppAdapter.Type.SEASON_MOBILE_ITEM }) }
            if (itemDecorationCount == 0) {
                addItemDecoration(SpacingItemDecoration(10.dp(context)))
            }
        }
    }

    private fun displaySeasonsTv(binding: ContentTvShowSeasonsTvBinding) {
        binding.hgvTvShowSeasons.apply {
            setRowHeight(ViewGroup.LayoutParams.WRAP_CONTENT)
            adapter = AppAdapter().apply { submitList(tvShow.seasons.onEach { it.itemType = AppAdapter.Type.SEASON_TV_ITEM }) }
            setItemSpacing(20)
        }
    }

    private fun displayDirectorsMobile(binding: ContentTvShowDirectorsMobileBinding) { binding.rvTvShowDirectors.text = tvShow.directors.joinToString(", ") { it.name } }
    private fun displayDirectorsTv(binding: ContentTvShowDirectorsTvBinding) { binding.hgvTvShowDirectors.text = tvShow.directors.joinToString(", ") { it.name } }
    private fun displayCastMobile(binding: ContentTvShowCastMobileBinding) {
        binding.rvTvShowCast.apply {
            adapter = AppAdapter().apply {
                submitList(tvShow.cast.onEach {
                    it.itemType = AppAdapter.Type.PEOPLE_MOBILE_ITEM
                })
            }
            if (itemDecorationCount == 0) {
                addItemDecoration(SpacingItemDecoration(10.dp(context)))
            }
        }
    }

    private fun displayCastTv(binding: ContentTvShowCastTvBinding) {
        binding.hgvTvShowCast.apply {
            setRowHeight(ViewGroup.LayoutParams.WRAP_CONTENT)
            adapter = AppAdapter().apply {
                submitList(tvShow.cast.onEach {
                    it.itemType = AppAdapter.Type.PEOPLE_TV_ITEM
                })
            }
            setItemSpacing(20)
        }
    }
    private fun displayRecommendationsMobile(binding: ContentTvShowRecommendationsMobileBinding) {
        binding.rvTvShowRecommendations.apply {
            adapter = AppAdapter().apply {
                submitList(tvShow.recommendations.onEach {
                    when (it) {
                        is Movie -> it.itemType = AppAdapter.Type.MOVIE_MOBILE_ITEM
                        is TvShow -> it.itemType = AppAdapter.Type.TV_SHOW_MOBILE_ITEM
                    }
                })
            }
            if (itemDecorationCount == 0) {
                addItemDecoration(SpacingItemDecoration(10.dp(context)))
            }
        }
    }

    private fun displayRecommendationsTv(binding: ContentTvShowRecommendationsTvBinding) {
        binding.hgvTvShowRecommendations.apply {
            setRowHeight(ViewGroup.LayoutParams.WRAP_CONTENT)
            adapter = AppAdapter().apply {
                submitList(tvShow.recommendations.onEach {
                    when (it) {
                        is Movie -> it.itemType = AppAdapter.Type.MOVIE_TV_ITEM
                        is TvShow -> it.itemType = AppAdapter.Type.TV_SHOW_TV_ITEM
                    }
                })
            }
            setItemSpacing(20)
        }
    }
}
