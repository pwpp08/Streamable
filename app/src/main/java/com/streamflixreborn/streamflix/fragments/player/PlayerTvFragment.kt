package com.streamflixreborn.streamflix.fragments.player

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.isGone
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.flowWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.ui.SubtitleView
import androidx.navigation.NavOptions
import androidx.navigation.fragment.findNavController
import androidx.navigation.fragment.navArgs
import com.streamflixreborn.streamflix.R
import com.streamflixreborn.streamflix.fragments.player.settings.PlayerSettingsView
import com.streamflixreborn.streamflix.database.AppDatabase
import com.streamflixreborn.streamflix.databinding.FragmentPlayerTvBinding
import com.streamflixreborn.streamflix.models.Episode
import com.streamflixreborn.streamflix.models.Movie
import com.streamflixreborn.streamflix.models.Season
import com.streamflixreborn.streamflix.models.TvShow
import com.streamflixreborn.streamflix.models.Video
import com.streamflixreborn.streamflix.models.WatchItem
import com.streamflixreborn.streamflix.sync.CloudSyncHooks
import com.streamflixreborn.streamflix.utils.EpisodeManager
import com.streamflixreborn.streamflix.utils.MediaServer
import com.streamflixreborn.streamflix.utils.IdleDimHost
import com.streamflixreborn.streamflix.utils.UserPreferences
import com.streamflixreborn.streamflix.utils.UserDataCache
import com.streamflixreborn.streamflix.utils.dp
import com.streamflixreborn.streamflix.utils.getFileName
import com.streamflixreborn.streamflix.utils.next
import com.streamflixreborn.streamflix.utils.plus
import com.streamflixreborn.streamflix.utils.setMediaServerId
import com.streamflixreborn.streamflix.utils.setMediaServers
import com.streamflixreborn.streamflix.utils.toSubtitleMimeType
import com.streamflixreborn.streamflix.utils.viewModelsFactory
import kotlinx.coroutines.launch
import java.util.Calendar
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import java.util.Base64
import java.io.File
import java.io.FileOutputStream
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import com.streamflixreborn.streamflix.utils.UserDataCache.toEpisode
import com.streamflixreborn.streamflix.utils.UserDataCache.toMovie
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import com.streamflixreborn.streamflix.fragments.player.engine.NextUiBinder
import com.streamflixreborn.streamflix.fragments.player.engine.OverlayUi
import com.streamflixreborn.streamflix.nextui.NextUiCallbacks
import com.streamflixreborn.streamflix.nextui.model.VideoContentScale
import com.streamflixreborn.streamflix.fragments.player.engine.PlaybackAnalytics
import com.streamflixreborn.streamflix.fragments.player.engine.PlayerFactory
import com.streamflixreborn.streamflix.fragments.player.engine.ProgressSaver
import com.streamflixreborn.streamflix.fragments.player.engine.SkipSegmentController
import com.streamflixreborn.streamflix.fragments.player.engine.StreamDataSourceFactory
import com.streamflixreborn.streamflix.fragments.player.engine.AutoFitController
import com.streamflixreborn.streamflix.fragments.player.engine.AutoSubtitleFetch
import com.streamflixreborn.streamflix.fragments.player.engine.SideloadedSubtitles
import com.streamflixreborn.streamflix.fragments.player.engine.SubtitleFileParser
import com.streamflixreborn.streamflix.fragments.player.engine.readSubtitleFile
import com.streamflixreborn.streamflix.fragments.player.engine.SubtitleStyler
import com.streamflixreborn.streamflix.fragments.player.engine.PlaybackSnapshot
import com.streamflixreborn.streamflix.fragments.player.engine.PrepLimit
import com.streamflixreborn.streamflix.fragments.player.engine.SeamlessSwitch
import com.streamflixreborn.streamflix.fragments.player.engine.ServerTag
import com.streamflixreborn.streamflix.fragments.player.engine.Standby
import com.streamflixreborn.streamflix.torrent.TorrentSpec
import com.streamflixreborn.streamflix.fragments.player.engine.TrackPreferences
import com.streamflixreborn.streamflix.fragments.player.engine.UpNextController
import com.streamflixreborn.streamflix.utils.IntroDbClient
import com.streamflixreborn.streamflix.utils.LanguageMatcher
import com.streamflixreborn.streamflix.fragments.player.engine.FrameRateMatcher
import java.util.Locale

class PlayerTvFragment : Fragment() {
    companion object {
        private const val NEXT_EPISODE_PREFETCH_THRESHOLD_MS = 60_000L
        private const val NEXT_EPISODE_OVERLAY_MIN_THRESHOLD_MS = 30_000L
    }

    private var _binding: FragmentPlayerTvBinding? = null
    private val binding get() = _binding!!
    private var isSetupDone = false

    private val args by navArgs<PlayerTvFragmentArgs>()
    private val database by lazy { AppDatabase.getInstance(requireContext()) }
    private val viewModel by viewModelsFactory { PlayerViewModel(args.videoType, args.id) }

    private val sideloadedSubtitles by lazy {
        SideloadedSubtitles(
            player = { if (::player.isInitialized) player else null },
            subtitleView = { _binding?.pvPlayer?.subtitleView },
        )
    }
    private val autoSubtitleFetch = AutoSubtitleFetch()
    private val embeddedSubtitles = com.streamflixreborn.streamflix.fragments.player.engine.EmbeddedSubtitles()

    /** Once the video track is known, the subtitle results are ranked for this file (release, frame rate, hash). */
    private fun reportStreamForSubtitles(tracks: androidx.media3.common.Tracks) {
        val video = currentVideo ?: return
        val format = tracks.groups.firstOrNull { it.type == C.TRACK_TYPE_VIDEO && it.length > 0 }?.getTrackFormat(0) ?: return
        val fps = format.frameRate.takeIf { it > 0 }
        viewModel.onStreamForSubtitles(video.source, video.headers, currentServer?.src, fps)
    }

    /** Brings back the subtitle this movie / episode had last time, and remembers new choices. */
    private val subtitleRecall by lazy {
        com.streamflixreborn.streamflix.fragments.player.engine.SubtitleRecall(
            context = requireContext().applicationContext,
            key = com.streamflixreborn.streamflix.fragments.player.engine.TitleMemory.key(args.videoType),
            showFile = { uri, name -> showSideloadedSubtitle(uri, name) },
            fileShowing = { sideloadedSubtitles.isActive },
        )
    }

    private fun maybeFetchAutoSubtitle() {
        // A remembered choice (including "off") beats fetching one automatically.
        if (subtitleRecall.hadMemory) return
        autoSubtitleFetch.next(sideloadedSubtitles.isActive)?.let {
            viewModel.downloadSubtitle(it)
            return
        }
        autoSubtitleFetch.nextStremioFallback(sideloadedSubtitles.isActive)?.let {
            viewModel.downloadStremioSubtitle(it)
        }
    }

    /**
     * A subtitle picked from OpenSubtitles / Stremio / SubDL is drawn over the video; the stream itself is
     * left alone (no reload, no server change, no seek).
     */
    private fun showSideloadedSubtitle(uri: Uri, name: String?, catalogId: String? = null) {
        viewLifecycleOwner.lifecycleScope.launch {
            val appContext = requireContext().applicationContext
            val lines = withContext(Dispatchers.IO) { readSubtitleFile(appContext, uri) }
            if (_binding == null) return@launch
            if (lines.isEmpty()) {
                if (::nextUi.isInitialized) {
                    nextUi.downloadingSubtitleId = null
                    nextUi.refreshSubtitleSheetIfOpen()
                }
                Toast.makeText(requireContext(), R.string.player_subtitle_unsupported, Toast.LENGTH_LONG).show()
                return@launch
            }
            sideloadedSubtitles.show(lines, name, catalogId)
            subtitleRecall.onFileShown(uri, name)
            if (::nextUi.isInitialized) {
                nextUi.downloadingSubtitleId = null
                nextUi.refreshSubtitleSheetIfOpen()
            }
            showPlayerMessage(name ?: getString(R.string.player_subtitle_loaded))
        }
    }

    private lateinit var player: ExoPlayer
    private var autoFit: AutoFitController? = null

    private fun startAutoFit() {
        val controller = autoFit ?: AutoFitController(
            playerView = binding.pvPlayer,
            scope = viewLifecycleOwner.lifecycleScope,
            player = { if (::player.isInitialized) player else null },
        ).also { autoFit = it }
        controller.start()
        controller.setScale(UserPreferences.playerResize.contentScale)
    }
    private lateinit var dataSources: StreamDataSourceFactory
    private var mainBuilt: PlayerFactory.Result? = null
    private var playerTag = ServerTag()
    private var seamlessSwitch: SeamlessSwitch? = null
    /** True while the switch being prepared was asked for by the viewer (not a quality upgrade). */
    private var switchWasChosen = false
    private lateinit var mediaSession: MediaSession
    private var analytics: PlaybackAnalytics? = null
    private var autoSubtitles: TrackPreferences.AutoSubtitles? = null
    private val progressSaver by lazy { ProgressSaver(requireContext(), database) { args.videoType } }
    private val skipSegments by lazy { SkipSegmentController(viewLifecycleOwner.lifecycleScope, skipSegmentsUi) }
    private val upNext by lazy { UpNextController(upNextUi) }

    /** Position to restore after a server switch (failover or manual). */
    private var pendingResumeMs: Long? = null

    /** Subtitle/audio/speed/sideloaded subtitles of the stream being replaced (see PlaybackSnapshot). */
    private var pendingSnapshot: PlaybackSnapshot? = null
    private var stickyReportedServerId: String? = null

    /** Where the current stream was asked to start, and how often a stream without seeking was left. */
    private var requestedStartMs = 0L
    private var unseekableServerId: String? = null
    private var unseekableSwitches = 0
    private var hardSwitchNext = false

    /**
     * A stream without a seek index (some HdHub files) starts from 0:00 on every skip. Once it
     * turns out to be one, move on to another stream at the wanted position.
     */
    private fun switchedFromUnseekable(server: Video.Server): Boolean {
        val uri = player.currentMediaItem?.localConfiguration?.uri?.toString()
        if (uri.isNullOrEmpty() || TorrentSpec.isTorrentUri(uri)) return false
        if (player.isCurrentMediaItemSeekable || player.isCurrentMediaItemLive || player.duration < 300_000L) return false
        if (unseekableServerId == server.id) return false
        unseekableServerId = server.id
        Log.w("PlayerTvFragment", "${server.name} cannot seek")
        // With no other stream to go to, keep playing this one rather than starting it again.
        if (viewModel.isPinned(server) || unseekableSwitches >= 2 || servers.size <= 1) {
            showPlayerMessage(getString(R.string.player_cannot_seek, server.name))
            return false
        }
        unseekableSwitches++
        pendingResumeMs = requestedStartMs.takeIf { it > 0 }
        // A second player would copy this one's position, which is stuck at the start.
        hardSwitchNext = true
        viewModel.onPlaybackFailed(server)
        return true
    }
    private var noticeReportedServerId: String? = null
    private var frameRateMatcher: FrameRateMatcher? = null
    private lateinit var progressHandler: android.os.Handler
    private lateinit var progressRunnable: Runnable
    /** Checks the intro/recap window more often than the 1 s progress tick, so the pill is on time. */
    private val skipRunnable: Runnable = object : Runnable {
        override fun run() {
            if (_binding != null && ::player.isInitialized && player.playbackState == Player.STATE_READY) {
                skipSegments.onTick(player.currentPosition, player.duration)
            }
            if (::progressHandler.isInitialized) progressHandler.postDelayed(this, 250)
        }
    }
    private lateinit var nextUi: NextUiBinder

    private var servers = listOf<Video.Server>()

    private var currentVideo: Video? = null
    private var currentServer: Video.Server? = null
    private var nextEpisodePrefetchTargetId: String? = null
    private var nextEpisodePrefetchJob: Job? = null
    private val chooserReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP_MR1) {
                val clickedComponent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent?.getParcelableExtra(
                        Intent.EXTRA_CHOSEN_COMPONENT,
                        android.content.ComponentName::class.java
                    )
                } else {
                    @Suppress("DEPRECATION")
                    intent?.getParcelableExtra(Intent.EXTRA_CHOSEN_COMPONENT)
                }
                Log.i(
                    "ExternalPlayer",
                    "TV - App selezionata: ${clickedComponent?.packageName ?: "Sconosciuta"}"
                )
            }
        }
    }

    private val pickLocalSubtitle = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        requireContext().contentResolver.takePersistableUriPermission(
            uri,
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        )

        val fileName = uri.getFileName(requireContext()) ?: uri.toString()

        val currentPosition = player.currentPosition
        val currentSubtitleConfigurations =
            player.currentMediaItem?.localConfiguration?.subtitleConfigurations?.map {
                MediaItem.SubtitleConfiguration.Builder(it.uri)
                    .setMimeType(it.mimeType)
                    .setLabel(it.label)
                    .setLanguage(it.language)
                    .setSelectionFlags(0)
                    .build()
            } ?: listOf()
        player.setMediaItem(
            MediaItem.Builder()
                .setUri(player.currentMediaItem?.localConfiguration?.uri)
                .setMimeType(player.currentMediaItem?.localConfiguration?.mimeType)
                .setSubtitleConfigurations(
                    currentSubtitleConfigurations
                            + MediaItem.SubtitleConfiguration.Builder(uri)
                        .setMimeType(fileName.toSubtitleMimeType())
                        .setLabel(fileName)
                        .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                        .build()
                )
                .setMediaMetadata(player.mediaMetadata)
                .build()
        )
        TrackPreferences.preferSideloadedSubtitle(player)
        player.seekTo(currentPosition)
        player.play()
    }

    override fun onResume() {
        super.onResume()
        if (!isSetupDone) {
            requireActivity().requestedOrientation =
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            val window = requireActivity().window
            val insetsController = WindowInsetsControllerCompat(window, window.decorView)
            insetsController.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            insetsController.hide(WindowInsetsCompat.Type.systemBars())
            isSetupDone = true
        }

        try {
            val filter = IntentFilter("ACTION_PLAYER_CHOSEN_TV")
            ContextCompat.registerReceiver(
                requireContext(),
                chooserReceiver,
                filter,
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
        } catch (ignored: Exception) {}
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentPlayerTvBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        setupNextUi()
        initializePlayer(false)
        initializeVideo()
        com.streamflixreborn.streamflix.fragments.player.engine.LoadingStatus.run(
            owner = viewLifecycleOwner,
            context = requireContext(),
            model = { _binding?.nextUi?.model },
            player = { if (::player.isInitialized) player else null },
            video = { currentVideo },
            step = { viewModel.loadingStep },
        )
        collectRemoteControl()
        binding.nextUi.post { if (_binding != null) binding.nextUi.focusCompose() }

        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.lowQuality.flowWithLifecycle(lifecycle, Lifecycle.State.STARTED).collect { (wanted, playing) ->
                showPlayerMessage(getString(R.string.player_no_full_hd, wanted, playing))
            }
        }

        // Stato Video
        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.state.flowWithLifecycle(lifecycle, Lifecycle.State.CREATED).collect { state ->
                when (state) {
                    PlayerViewModel.State.LoadingServers -> binding.nextUi.model.isLoading = true
                    is PlayerViewModel.State.SuccessLoadingServers -> {
                        servers = state.servers
                        nextUi.setServers(servers, currentServer)
                        if (servers.isEmpty()) {
                            Toast.makeText(requireContext(), unavailableMessage("No servers found for this content."), Toast.LENGTH_LONG).show()
                            findNavController().navigateUp()
                            return@collect
                        }

                        player.playlistMetadata = MediaMetadata.Builder()
                            .setTitle(state.toString())
                            .setMediaServers(state.servers.map {
                                MediaServer(
                                    id = it.id,
                                    name = it.name,
                                )
                            })
                            .build()
                        binding.settings.setOnServerSelectedListener { server ->
                            val selected = state.servers.find { server.id == it.id } ?: return@setOnServerSelectedListener
                            pendingResumeMs = player.currentPosition.takeIf { it > 0 }
                            viewModel.getVideo(selected)
                        }
                        viewModel.startPlayback(state.servers, args.preferredServerName)
                    }

                        is PlayerViewModel.State.ServersAdded -> {
                            servers = state.servers
                            nextUi.setServers(servers, currentServer)
                            player.playlistMetadata = MediaMetadata.Builder()
                                .setTitle(player.playlistMetadata.title)
                                .setMediaServers(state.servers.map { MediaServer(id = it.id, name = it.name) })
                                .build()
                            binding.settings.setOnServerSelectedListener { server ->
                                val selected = state.servers.find { server.id == it.id } ?: return@setOnServerSelectedListener
                                pendingResumeMs = player.currentPosition.takeIf { it > 0 }
                                viewModel.getVideo(selected)
                            }
                        }

                        is PlayerViewModel.State.FailedLoadingServers -> {
                            Toast.makeText(
                                requireContext(),
                                state.error.message ?: "",
                                Toast.LENGTH_LONG
                            ).show()
                            findNavController().navigateUp()
                        }

                        is PlayerViewModel.State.LoadingVideo -> {
                        // The stream on screen keeps playing while the next one is looked up.
                        if (mainIsHealthy()) return@collect
                        binding.nextUi.model.isLoading = true
                            if (pendingSnapshot == null) pendingSnapshot = captureSnapshot()
                            player.setMediaItem(
                                MediaItem.Builder()
                                    .setUri("".toUri())
                                    .setMediaMetadata(
                                        MediaMetadata.Builder()
                                            .setMediaServerId(state.server.id)
                                            .build()
                                    )
                                    .build()
                            )
                        }

                        is PlayerViewModel.State.SuccessLoadingVideo -> {
                            PlayerSettingsView.Settings.ExtraBuffering.init(state.video.extraBuffering)
                            PlayerSettingsView.Settings.SoftwareDecoder.init(false)
                            if (canSeamless(state.video)) {
                                switchWasChosen = !state.failover
                                val snapshot = pendingSnapshot ?: captureSnapshot()
                                pendingSnapshot = null
                                if (switchWasChosen) showPlayerMessage(getString(R.string.player_preparing_server, state.server.name))
                                seamless().start(state.video, state.server, snapshot)
                            } else {
                                hardSwitchNext = false
                                seamlessSwitch?.cancel()
                                displayVideo(state.video, state.server, failover = state.failover)
                            }
                        }

                        is PlayerViewModel.State.ManualServerFailed -> {
                        showPlayerMessage(getString(R.string.player_stream_failed, state.server.name))
                        // With a remote there is no button to press: if nothing is playing, go on to the next stream.
                        if (!mainIsHealthy()) viewModel.tryNext(state.server)
                    }

                    is PlayerViewModel.State.ChoiceUnavailable -> {
                        if (mainIsHealthy()) showPlayerMessage(getString(R.string.player_server_unavailable, state.server.name))
                        else viewModel.continueAfterFailedChoice()
                    }

                    is PlayerViewModel.State.FailedLoadingVideo -> {
                            // The ViewModel already tried every server.
                            if (mainIsHealthy()) {
                                showPlayerMessage(getString(R.string.player_switch_failed))
                                return@collect
                            }
                            Toast.makeText(
                                requireContext(),
                                unavailableMessage(getString(R.string.player_all_servers_failed)),
                                Toast.LENGTH_LONG
                            ).show()
                            findNavController().navigateUp()
                        }
                    }
                }
            }

            // Stato Sottotitoli
            viewLifecycleOwner.lifecycleScope.launch {
                viewModel.subtitleState.flowWithLifecycle(lifecycle, Lifecycle.State.CREATED)
                    .collect { state ->
                        when (state) {
                            PlayerViewModel.SubtitleState.Loading -> {}
                            is PlayerViewModel.SubtitleState.SuccessOpenSubtitles -> {
                                binding.settings.openSubtitles = state.subtitles
                                autoSubtitleFetch.onResults(state.subtitles, state.ranked)
                                maybeFetchAutoSubtitle()
                            }

                            is PlayerViewModel.SubtitleState.FailedOpenSubtitles -> {}

                            PlayerViewModel.SubtitleState.DownloadingOpenSubtitle -> {}
                            is PlayerViewModel.SubtitleState.SuccessDownloadingOpenSubtitle -> {
                                val label = (state.subtitle.subFileName ?: state.subtitle.languageName)
                                    ?.removePrefix(com.streamflixreborn.streamflix.fragments.player.engine.SubtitleMatch.EXACT_PREFIX)
                                val id = state.subtitle.idSubtitleFile?.takeIf { it.isNotBlank() }?.let { "os:$it" }
                                    ?: "os:${state.subtitle.subDownloadLink.hashCode()}"
                                UserPreferences.subtitleName = (state.subtitle.languageName ?: label.orEmpty()).substringBefore(" ")
                                showSideloadedSubtitle(state.uri, label, id)
                            }

                            is PlayerViewModel.SubtitleState.FailedDownloadingOpenSubtitle -> {
                                if (::nextUi.isInitialized) {
                                    nextUi.downloadingSubtitleId = null
                                    nextUi.refreshSubtitleSheetIfOpen()
                                }
                                Toast.makeText(
                                    requireContext(),
                                    "${state.subtitle.subFileName}: ${state.error.message}",
                                    Toast.LENGTH_LONG
                                ).show()
                            }

                            is PlayerViewModel.SubtitleState.DownloadingStremioSubtitle -> {
                                if (::nextUi.isInitialized) {
                                    nextUi.downloadingSubtitleId = state.track.id
                                    nextUi.refreshSubtitleSheetIfOpen()
                                }
                            }

                            is PlayerViewModel.SubtitleState.SuccessDownloadingStremioSubtitle -> {
                                val label = state.track.releaseName ?: state.track.label
                                UserPreferences.subtitleName = label.substringBefore(" ")
                                showSideloadedSubtitle(state.uri, label, state.track.id)
                            }

                            is PlayerViewModel.SubtitleState.FailedDownloadingStremioSubtitle -> {
                                if (::nextUi.isInitialized) {
                                    nextUi.downloadingSubtitleId = null
                                    nextUi.refreshSubtitleSheetIfOpen()
                                }
                                Toast.makeText(
                                    requireContext(),
                                    "${state.track.label}: ${state.error.message}",
                                    Toast.LENGTH_LONG
                                ).show()
                            }

                            is PlayerViewModel.SubtitleState.SuccessSubDLSubtitles -> {
                                binding.settings.subDLSubtitles = state.subtitles
                            }

                            is PlayerViewModel.SubtitleState.FailedSubDLSubtitles -> {}

                            PlayerViewModel.SubtitleState.DownloadingSubDLSubtitle -> {}
                            is PlayerViewModel.SubtitleState.SuccessDownloadingSubDLSubtitle -> {
                                val label = state.subtitle.releaseName ?: state.subtitle.name
                                val id = state.subtitle.url?.let { "subdl:${it.hashCode()}" }
                                UserPreferences.subtitleName = (label ?: "").substringBefore(" ")
                                showSideloadedSubtitle(state.uri, label, id)
                            }

                            is PlayerViewModel.SubtitleState.FailedDownloadingSubDLSubtitle -> {
                                if (::nextUi.isInitialized) {
                                    nextUi.downloadingSubtitleId = null
                                    nextUi.refreshSubtitleSheetIfOpen()
                                }
                                Toast.makeText(
                                    requireContext(),
                                    "${state.subtitle.name}: ${state.error.message}",
                                    Toast.LENGTH_LONG
                                ).show()
                            }
                        }
                    }
            }

            viewLifecycleOwner.lifecycleScope.launch {
                viewModel.subtitleCatalog.flowWithLifecycle(lifecycle, Lifecycle.State.CREATED)
                    .collect { groups ->
                        val stremioTracks = groups.flatMap { it.entries }
                            .filterIsInstance<com.streamflixreborn.streamflix.fragments.player.engine.SubtitleCatalog.Entry.Stremio>()
                            .map { it.track }
                        autoSubtitleFetch.onStremioResults(stremioTracks)
                        if (::nextUi.isInitialized) {
                            nextUi.catalogGroups = groups
                            nextUi.refreshSubtitleSheetIfOpen()
                        }
                        maybeFetchAutoSubtitle()
                    }
            }

            viewLifecycleOwner.lifecycleScope.launch {
                viewModel.subtitlesLoading.flowWithLifecycle(lifecycle, Lifecycle.State.CREATED)
                    .collect { loading ->
                        if (::nextUi.isInitialized) {
                            nextUi.subtitlesLoading = loading
                            nextUi.refreshSubtitleSheetIfOpen()
                        }
                    }
            }

            viewLifecycleOwner.lifecycleScope.launch {
                viewLifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                    viewModel.playPreviousOrNextEpisode.collect { nextEpisode ->
                        releasePlayer()
                        isSetupDone = false

                        val args = Bundle().apply {
                            putString("id", nextEpisode.id)
                            putSerializable("videoType", nextEpisode)
                            putString("title", nextEpisode.tvShow.title)
                            putString(
                                "subtitle",
                                "S${nextEpisode.season.number} E${nextEpisode.number}  •  ${nextEpisode.title}"
                            )
                            putString("preferredServerName", currentServer?.name)
                        }

                        hideNextEpisodeOverlay()
                        findNavController().navigate(
                            R.id.player,
                            args,
                            NavOptions.Builder()
                                .setPopUpTo(
                                    findNavController().currentDestination?.id ?: return@collect,
                                    true
                                )
                                .setLaunchSingleTop(false)
                                .build()
                        )
                    }
                }
            }


        }

    override fun onPause() {
        super.onPause()

        if (::player.isInitialized) {
            try {
                player.pause()
            } catch (e: Exception) {
                Log.w("Player", "pause() ignored, player already released")
            }
        }

        stopProgressHandler()
        hideNextEpisodeOverlay()
    }

        override fun onDestroyView() {
            autoFit?.stop()
            sideloadedSubtitles.release()
            autoFit = null
            super.onDestroyView()
            (activity as? IdleDimHost)?.idleDimmer?.setPlaying(false)
            nextEpisodePrefetchJob?.cancel()
            progressSaver.release()
            frameRateMatcher?.restore()
            frameRateMatcher = null
            releasePlayer()
            try {
                requireContext().unregisterReceiver(chooserReceiver)
            } catch (ignored: Exception) {
            }
            _binding = null
            isSetupDone = false
        }

    fun onBackPressed(): Boolean = when {
        binding.settings.isVisible -> binding.settings.onBackPressed()
        binding.nextUi.handleBack() -> true
        else -> false
    }

    private fun unavailableMessage(fallback: String): String {
        val providerName = UserPreferences.currentProvider?.name ?: ""
        val isTmdb = providerName.contains("TMDb", ignoreCase = true)
        val isAD = providerName.contains("AfterDark", ignoreCase = true)
        if (!isTmdb && !isAD) return fallback
        if (!isTmdb) return getString(R.string.player_retry_later_message)
        val langCode = providerName.substringAfter("(").substringBefore(")")
        val langDisplayName = Locale.forLanguageTag(langCode).getDisplayLanguage(Locale.getDefault())
            .replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.getDefault()) else it.toString() }
        return getString(R.string.player_not_available_lang_message, langDisplayName)
    }

    private val skipSegmentsUi = object : SkipSegmentController.Ui {
        override fun showSkipButton(segment: IntroDbClient.Segment) {
            if (_binding == null) return
            nextUi.skipIsFallback = false
            nextUi.showSkip(getString(OverlayUi.skipLabel(segment)))
        }

        override fun hideSkipButton() {
            if (_binding == null) return
            nextUi.showSkip(null)
        }

        override fun showAutoSkipped(segment: IntroDbClient.Segment) {
            showPlayerMessage(getString(OverlayUi.skippedLabel(segment)))
        }

        override fun seekTo(positionMs: Long) {
            player.seekTo(positionMs)
        }
    }

    private val upNextUi = object : UpNextController.Ui {
        override fun nextEpisode(): Video.Type.Episode? = EpisodeManager.peekNextEpisode()

        override fun showUpNext(next: Video.Type.Episode, secondsLeft: Int?) {
            if (_binding == null) return
            nextUi.showUpNext(next, secondsLeft)
        }

        override fun hideUpNext() = hideNextEpisodeOverlay()

        override fun playNext() {
            // Pausing first saves the progress through the normal pause path.
            if (::player.isInitialized && player.isPlaying) player.pause()
            playNextEpisodeAcrossSeasons()
        }

        override fun prepareNext() {
            val current = currentVideoTypeForUi() as? Video.Type.Episode ?: return
            ensureNextEpisodePrepared(current)
        }
    }

    /** The NextPlayer controls (D-pad navigation), wired to this fragment. */
    private fun setupNextUi() {
        nextUi = NextUiBinder(binding.nextUi, binding.settings, isTv = true).also { ui ->
            ui.sideloadedLabel = {
                if (sideloadedSubtitles.isActive) sideloadedSubtitles.label ?: getString(R.string.player_subtitle_loaded) else null
            }
            ui.sideloadedId = {
                if (sideloadedSubtitles.isActive) sideloadedSubtitles.activeId else null
            }
            ui.catalogGroups = viewModel.subtitleCatalog.value
            ui.subtitlesLoading = viewModel.subtitlesLoading.value
            ui.onSubtitlesOff = {
                sideloadedSubtitles.clear()
                autoSubtitleFetch.stop()
            }
            ui.onSelectCatalogEntry = { entry ->
                ui.downloadingSubtitleId = entry.id
                ui.refreshSubtitleSheetIfOpen()
                when (entry) {
                    is com.streamflixreborn.streamflix.fragments.player.engine.SubtitleCatalog.Entry.Embedded -> {}
                    is com.streamflixreborn.streamflix.fragments.player.engine.SubtitleCatalog.Entry.OpenSubtitle ->
                        viewModel.downloadSubtitle(entry.subtitle)
                    is com.streamflixreborn.streamflix.fragments.player.engine.SubtitleCatalog.Entry.Stremio ->
                        viewModel.downloadStremioSubtitle(entry.track)
                    is com.streamflixreborn.streamflix.fragments.player.engine.SubtitleCatalog.Entry.SubDl ->
                        viewModel.downloadSubDLSubtitle(entry.subtitle)
                }
            }
            ui.onPickLocalSubtitle = {
                pickLocalSubtitle.launch(
                    arrayOf("text/plain", "text/vtt", "application/x-subrip", "application/octet-stream")
                )
            }
            ui.onApplySubtitleOffset = { _ ->
                if (sideloadedSubtitles.isActive) {
                    sideloadedSubtitles.refreshNow()
                } else if (::player.isInitialized) {
                    player.seekTo(player.currentPosition)
                }
            }
            ui.onSubtitleStyleChanged = {
                SubtitleStyler.apply(_binding?.pvPlayer?.subtitleView)
            }
            ui.currentPositionMs = {
                if (::player.isInitialized) player.currentPosition.coerceAtLeast(0L) else 0L
            }
            ui.onServerSelected = { selected ->
                pendingResumeMs = if (::player.isInitialized) player.currentPosition.takeIf { it > 0 } else null
                viewModel.getVideo(selected)
            }
        }
        binding.settings.onSubtitleOffsetChanged = { _ ->
            if (sideloadedSubtitles.isActive) {
                sideloadedSubtitles.refreshNow()
                true
            } else {
                false
            }
        }
        binding.nextUi.callbacks = object : NextUiCallbacks() {
            override fun onBack() {
                findNavController().navigateUp()
            }

            override fun onServers() = nextUi.showServers()
            override fun onQuality() = nextUi.showQuality()
            override fun onAudio() = nextUi.showAudio()
            override fun onSubtitles() = nextUi.showSubtitles()
            override fun onMore() = binding.settings.show()
            override fun onExternalPlayer() = openExternalPlayer()
            override fun onPreviousEpisode() = goToEpisode(EpisodeManager::hasPreviousEpisode, viewModel::playPreviousEpisode)
            override fun onNextEpisode() = goToEpisode(EpisodeManager::hasNextEpisode, ::playNextEpisodeAcrossSeasons)

            override fun onSkipSegment() {
                if (nextUi.skipIsFallback) {
                    player.seekTo(player.currentPosition + 85000)
                    nextUi.skipIsFallback = false
                    nextUi.showSkip(null)
                } else {
                    skipSegments.skip(player.duration)
                }
            }

            override fun onSkipDismiss() {
                if (nextUi.skipIsFallback) {
                    nextUi.skipIsFallback = false
                    nextUi.showSkip(null)
                } else {
                    skipSegments.dismiss()
                }
            }

            override fun onUpNextPlay() {
                if (!upNext.launchNext()) playNextEpisodeAcrossSeasons()
            }

            override fun onUpNextCancel() {
                upNext.dismiss()
            }

            override fun onVideoContentScaleChanged(scale: VideoContentScale) {
                binding.nextUi.model.initialContentScale = scale
                UserPreferences.playerResize = UserPreferences.PlayerResize.of(scale)
                updatePlayerScale()
            }
        }
        // While the settings panel is open the player controls must not take D-pad focus back.
        binding.settings.onShown = {
            if (_binding != null) binding.nextUi.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        }
        binding.settings.onHidden = {
            if (_binding != null) {
                binding.nextUi.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
                binding.nextUi.focusCompose()
            }
        }
    }

    private var silentReportedServerId: String? = null

    /**
     * A stream whose audio the device can't decode (E-AC3, DTS and the like) plays with no sound
     * and no error. Move on to another server, unless this one was picked by hand: then say so.
     */
    private fun reportSilentAudio(tracks: androidx.media3.common.Tracks) {
        val audio = tracks.groups.filter { it.type == androidx.media3.common.C.TRACK_TYPE_AUDIO }
        if (audio.isEmpty() || audio.any { it.isSupported }) return
        val server = currentServer ?: return
        if (silentReportedServerId == server.id) return
        silentReportedServerId = server.id
        if (viewModel.isPinned(server)) {
            showPlayerMessage(getString(R.string.player_no_audio_pinned, server.name))
            return
        }
        Log.w("PlayerTvFragment", "${server.name} has no audio this device can play, switching")
        if (player.currentPosition > 0) pendingResumeMs = player.currentPosition
        viewModel.onPlaybackFailed(server)
    }

    private fun showPlayerMessage(message: String) {
        if (_binding == null) return
        nextUi.showMessage(message)
    }

    private fun matchFrameRate() {
        if (!UserPreferences.matchFrameRate || !::player.isInitialized) return
        val fps = player.videoFormat?.frameRate ?: return
        val matcher = frameRateMatcher ?: FrameRateMatcher(requireActivity()).also { frameRateMatcher = it }
        matcher.onVideoFrameRate(fps)
    }

    private fun refreshEpisodeNavigation(type: Video.Type.Episode) {
        lifecycleScope.launch(Dispatchers.IO) {
            EpisodeManager.ensureNextEpisodeAvailable(type, database)
            withContext(Dispatchers.Main) {
                setupEpisodeNavigationButtons()
            }
        }
    }

    /** Applies play/pause, seek, next, subtitles and stop commands sent from a paired phone. */
    private fun collectRemoteControl() {
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                com.streamflixreborn.streamflix.sync.RemoteControl.actions.collect { control ->
                    if (!::player.isInitialized) return@collect
                    val step = control.amountMs ?: com.streamflixreborn.streamflix.sync.RemoteControl.DEFAULT_SEEK_MS
                    when (control.action) {
                        com.streamflixreborn.streamflix.sync.DeviceCommand.Control.Action.PLAY_PAUSE ->
                            player.playWhenReady = !player.playWhenReady
                        com.streamflixreborn.streamflix.sync.DeviceCommand.Control.Action.SEEK_FORWARD ->
                            player.seekTo(player.currentPosition + step)
                        com.streamflixreborn.streamflix.sync.DeviceCommand.Control.Action.SEEK_BACK ->
                            player.seekTo((player.currentPosition - step).coerceAtLeast(0))
                        com.streamflixreborn.streamflix.sync.DeviceCommand.Control.Action.NEXT_EPISODE ->
                            playNextEpisodeAcrossSeasons()
                        com.streamflixreborn.streamflix.sync.DeviceCommand.Control.Action.SUBTITLES_TOGGLE -> {
                            val params = player.trackSelectionParameters
                            val disabled = params.disabledTrackTypes.contains(androidx.media3.common.C.TRACK_TYPE_TEXT)
                            player.trackSelectionParameters = params.buildUpon()
                                .setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_TEXT, !disabled)
                                .build()
                        }
                        com.streamflixreborn.streamflix.sync.DeviceCommand.Control.Action.STOP ->
                            findNavController().navigateUp()
                    }
                }
            }
        }
    }

    private fun playNextEpisodeAcrossSeasons(autoplay: Boolean = false) {
        val type = args.videoType as? Video.Type.Episode ?: return

        lifecycleScope.launch {
            val hasNextEpisode = withContext(Dispatchers.IO) {
                EpisodeManager.ensureNextEpisodeAvailable(type, database)
            }

            setupEpisodeNavigationButtons()

            if (!hasNextEpisode) return@launch
            if (autoplay && !UserPreferences.autoplay) return@launch

            viewModel.playNextEpisode()
        }
    }


        private fun updatePlayerScale() {
            val videoSurfaceView = binding.pvPlayer.videoSurfaceView
            val playerResize = UserPreferences.playerResize

            // Let PlayerView handle aspect ratio changes via resizeMode. Manual scale transforms on the
            // underlying surface can leave stale geometry behind after a quality switch, which is what
            // causes smaller variants to render in the top-left corner.
            binding.pvPlayer.resizeMode = playerResize.resizeMode
            autoFit?.setScale(playerResize.contentScale)

            videoSurfaceView?.apply {
                pivotX = width / 2f
                pivotY = height / 2f

                (layoutParams as? FrameLayout.LayoutParams)?.let { params ->
                    if (
                        params.width != FrameLayout.LayoutParams.MATCH_PARENT ||
                        params.height != FrameLayout.LayoutParams.MATCH_PARENT ||
                        params.gravity != Gravity.CENTER
                    ) {
                        layoutParams = FrameLayout.LayoutParams(
                            FrameLayout.LayoutParams.MATCH_PARENT,
                            FrameLayout.LayoutParams.MATCH_PARENT,
                            Gravity.CENTER
                        )
                    }
                }

                requestLayout()
            }
            binding.pvPlayer.requestLayout()
        }

        private fun reloadCurrentVideoForQualityChange() {
            val video = currentVideo ?: return
            val server = currentServer ?: return
            val resumePosition = player.currentPosition
            val shouldPlay = player.isPlaying || player.playWhenReady

            initializePlayer(currentExtraBuffering, currentSoftwareDecoder)
            player.playlistMetadata = MediaMetadata.Builder()
                .setTitle(resolvePlayerTitle())
                .setMediaServers(servers.map {
                    MediaServer(
                        id = it.id,
                        name = it.name,
                    )
                })
                .build()

            displayVideo(
                video = video,
                server = server,
                startPositionMs = resumePosition,
                shouldPlay = shouldPlay,
            )
        }

        private fun initializeVideo() {
            when (val type = args.videoType) {
                is Video.Type.Episode -> {
                    nextEpisodePrefetchTargetId = null

                    if (EpisodeManager.listIsEmpty(type)) {
                        EpisodeManager.clearEpisodes()
                        lifecycleScope.launch(Dispatchers.IO) {
                            EpisodeManager.addEpisodesFromDb(type, database)
                            withContext(Dispatchers.Main) {
                                EpisodeManager.setCurrentEpisode(type)
                                updatePlayerHeader(type)
                                setupEpisodeNavigationButtons()
                                refreshEpisodeNavigation(type)
                            }
                        }
                    } else {
                        EpisodeManager.setCurrentEpisode(type)
                        setupEpisodeNavigationButtons()
                        refreshEpisodeNavigation(type)
                    }
                }

                is Video.Type.Movie -> {
                    nextEpisodePrefetchTargetId = null
                    EpisodeManager.clearEpisodes()
                    hideNextEpisodeOverlay()
                }
            }
            setupEpisodeNavigationButtons()
            binding.pvPlayer.resizeMode = UserPreferences.playerResize.resizeMode
            startAutoFit()
            SubtitleStyler.anchorToScreen(binding.pvPlayer)
            SubtitleStyler.apply(binding.pvPlayer.subtitleView)
            upNext.reset()
            skipSegments.load(UserPreferences.currentProvider, args.videoType)
            binding.settings.setOnExtraBufferingSelectedListener {
                displayVideo(
                    currentVideo ?: return@setOnExtraBufferingSelectedListener,
                    currentServer ?: return@setOnExtraBufferingSelectedListener
                )
            }
            binding.settings.setOnSoftwareDecoderSelectedListener { useSoftware ->
                currentSoftwareDecoder = useSoftware
                displayVideo(
                    currentVideo ?: return@setOnSoftwareDecoderSelectedListener,
                    currentServer ?: return@setOnSoftwareDecoderSelectedListener
                )
            }

            updatePlayerHeader()
            nextUi.setServers(servers, currentServer)

            binding.settings.setOnLocalSubtitlesClickedListener {
                pickLocalSubtitle.launch(
                    arrayOf(
                        "text/plain",
                        "text/str",
                        "application/octet-stream",
                        MimeTypes.TEXT_UNKNOWN,
                        MimeTypes.TEXT_VTT,
                        MimeTypes.TEXT_SSA,
                        MimeTypes.APPLICATION_TTML,
                        MimeTypes.APPLICATION_MP4VTT,
                        MimeTypes.APPLICATION_SUBRIP,
                    )
                )
            }

            binding.settings.setOnOpenSubtitleSelectedListener { subtitle ->
                viewModel.downloadSubtitle(subtitle.openSubtitle)
            }
            binding.settings.setOnSubDLSubtitleSelectedListener { subtitle ->
                viewModel.downloadSubDLSubtitle(subtitle.subDLSubtitle)
            }
            binding.settings.setOnQualitySelectedListener {
                reloadCurrentVideoForQualityChange()
            }
            binding.settings.setOnExtraBufferingSelectedListener {
                displayVideo(
                    currentVideo ?: return@setOnExtraBufferingSelectedListener,
                    currentServer ?: return@setOnExtraBufferingSelectedListener
                )
            }
        }

        fun setupEpisodeNavigationButtons() {
            if (!::nextUi.isInitialized || _binding == null) return
            val isEpisode = args.videoType is Video.Type.Episode
            nextUi.setEpisodeNavigation(
                hasPrevious = isEpisode && EpisodeManager.hasPreviousEpisode(),
                hasNext = isEpisode && EpisodeManager.hasNextEpisode(),
            )
        }

        /** Saves the watch state of the title being left, then plays the neighbouring episode. */
        private fun goToEpisode(hasEpisode: () -> Boolean, playEpisode: () -> Unit) {
            if (!hasEpisode()) return

        val videoType = args.videoType
        val watchItem: WatchItem? = when (videoType) {
            is Video.Type.Movie -> database.movieDao().getById(videoType.id)
            is Video.Type.Episode -> database.episodeDao().getById(videoType.id)
        }

        watchItem?.apply {
            isWatched = false
            watchedDate = null
            watchHistory = WatchItem.WatchHistory(
                lastEngagementTimeUtcMillis = System.currentTimeMillis(),
                lastPlaybackPositionMillis = player.currentPosition,
                durationMillis = player.duration
            )
        }

        when (videoType) {
            is Video.Type.Movie -> {
                val provider = UserPreferences.currentProvider ?: return
                (watchItem as? Movie)?.let { database.movieDao().update(it) }
                (watchItem as? Movie)?.let { UserDataCache.addMovieToContinueWatching(requireContext(), provider, it) }
            }

            is Video.Type.Episode -> {
                val provider = UserPreferences.currentProvider ?: return
                (watchItem as? Episode)?.let { episode ->
                    if (player.hasFinished()) {
                        episode.isWatched = true
                        episode.watchedDate = Calendar.getInstance()
                        episode.watchHistory = null
                        database.episodeDao().resetProgressionFromEpisode(videoType.id)
                        UserDataCache.removeEpisodeFromContinueWatching(requireContext(), provider, episode.id)
                    }

                    database.episodeDao().update(episode)
                    if (!player.hasFinished()) {
                        (watchItem as? Episode)?.let { UserDataCache.addEpisodeToContinueWatching(requireContext(), provider, it) }
                    }

                    episode.tvShow?.let { tvShow ->
                        database.tvShowDao().getById(tvShow.id)
                    }?.let { tvShow ->

                        val isWatchingValue = if (player.hasFinished()) {
                            database.episodeDao().hasAnyWatchHistoryForTvShow(tvShow.id)
                        } else {
                            true
                        }

                        val updatedTvShow = tvShow.copy().apply {
                            merge(tvShow)
                            isWatching = isWatchingValue
                        }
                        database.tvShowDao().update(updatedTvShow)
                        CloudSyncHooks.tvShow(
                            requireContext(),
                            provider,
                            updatedTvShow,
                        )
                    }
                }
            }
        }

        playEpisode()
        }

        private fun decodeBase64Uri(uri: String): String? {
            return try {
                val parts = uri.split(",")
                if (parts.size == 2 && parts[0].contains(";base64")) {
                    val base64Data = parts[1]
                    val decodedBytes = Base64.getDecoder().decode(base64Data)
                    String(decodedBytes, Charsets.UTF_8)
                } else {
                    null
                }
            } catch (ignored: Exception) {
                null
            }
        }

        private fun extractUrlFromPlaylist(playlist: String): String? {
            return try {
                val lines = playlist.lines().map { it.trim() }
                lines.firstOrNull { it.startsWith("http") }
                    ?: lines.firstNotNullOfOrNull { line ->
                        val regex = """URI=["'](http[^"']+)["']""".toRegex()
                        regex.find(line)?.groupValues?.get(1)
                    }
            } catch (ignored: Exception) {
                null
            }
        }

    /** Snapshot of the stream that is playing now, or null when none is loaded yet. */
    private fun captureSnapshot(): PlaybackSnapshot? {
        if (!::player.isInitialized || currentVideo == null) return null
        if (player.currentMediaItem?.localConfiguration?.uri?.toString().isNullOrEmpty()) return null
        val serverFiles = currentVideo?.subtitles.orEmpty().map { it.file.toUri().toString() }.toSet()
        return PlaybackSnapshot.capture(player, serverFiles)
    }

    private fun displayVideo(
        video: Video,
        server: Video.Server,
        startPositionMs: Long? = null,
        failover: Boolean = false,
        shouldPlay: Boolean = true,
    ) {
        val previousPositionMs = if (::player.isInitialized) player.currentPosition else 0L
        val snapshot = pendingSnapshot ?: captureSnapshot()
        pendingSnapshot = null
        currentVideo = video
        currentServer = server
        if (servers.none { it.id == server.id }) {
            servers = listOf(server) + servers
            if (::player.isInitialized) {
                player.playlistMetadata = MediaMetadata.Builder()
                    .setTitle(player.playlistMetadata.title)
                    .setMediaServers(servers.map { MediaServer(id = it.id, name = it.name) })
                    .build()
            }
        }
        updatePlayerHeader()
        nextUi.setServers(servers, server)
        SubtitleStyler.apply(_binding?.pvPlayer?.subtitleView)

        val extraBuffering = PlayerSettingsView.Settings.ExtraBuffering.isEnabled
        val softwareDecoder = PlayerSettingsView.Settings.SoftwareDecoder.isEnabled

        if (extraBuffering != currentExtraBuffering || softwareDecoder != currentSoftwareDecoder) {
            initializePlayer(extraBuffering, softwareDecoder)
            player.playlistMetadata = MediaMetadata.Builder()
                .setTitle(resolvePlayerTitle())
                .setMediaServers(servers.map {
                    MediaServer(
                        id = it.id,
                        name = it.name,
                    )
                })
                .build()
        }

        val resumeMs = startPositionMs ?: pendingResumeMs ?: snapshot?.positionMs?.takeIf { it > 0 } ?: previousPositionMs.takeIf { it > 0 }
        pendingResumeMs = null
        stickyReportedServerId = null

        playerTag.name = server.name

        dataSources.applyHeaders(video)

        player.setMediaItem(mediaItemFor(video, server, snapshot))

        snapshot?.restore(player)

        binding.nextUi.model.showExternalPlayerButton = true

        val remoteStartMs = if (failover) null else com.streamflixreborn.streamflix.sync.PlayerStartPosition.consume(args.id)
        requestedStartMs = remoteStartMs ?: resumeMs ?: savedResumePositionMs() ?: 0
        player.seekTo(requestedStartMs)

        if (failover) showPlayerMessage(getString(R.string.player_switched_server, server.name))

        analytics?.markPlayRequested(server.name)
        player.prepare()
        player.playWhenReady = shouldPlay
    }

    private fun openExternalPlayer() {
        val video = currentVideo
        if (video == null) {
            Toast.makeText(
                requireContext(),
                getString(R.string.player_external_player_error_video),
                Toast.LENGTH_SHORT
            ).show()
            return
        }
                val videoTitle = when (val type = args.videoType) {
                    is Video.Type.Movie -> type.title
                    is Video.Type.Episode -> "${type.tvShow.title} • S${type.season.number} E${type.number}"
                }

                var sourceUri: Uri
                val mimeType = "video/*"

                val initialSource = video.source

                if (initialSource.startsWith("data:application/vnd.apple.mpegurl;base64,")) {
                    val playlistContent = decodeBase64Uri(initialSource)
                    val extractedUrl =
                        if (playlistContent != null) extractUrlFromPlaylist(playlistContent) else null

                    if (extractedUrl != null) {
                        sourceUri = extractedUrl.toUri()
                        Log.i("ExternalPlayer", "Link reale estratto TV: $sourceUri")
                    } else {
                        try {
                            val file = File(requireContext().cacheDir, "stream.m3u8")
                            FileOutputStream(file).use {
                                it.write(
                                    playlistContent?.toByteArray() ?: ByteArray(0)
                                )
                            }
                            sourceUri = FileProvider.getUriForFile(
                                requireContext(),
                                "${requireContext().packageName}.provider",
                                file
                            )
                        } catch (ignored: Exception) {
                            sourceUri = initialSource.toUri()
                        }
                    }
                } else {
                    sourceUri = initialSource.toUri()
                }

                Log.i("ExternalPlayer", "Avvio intent TV con URI: $sourceUri e MIME: $mimeType")

                val intent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(sourceUri, mimeType)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)

                    putExtra("title", videoTitle)
                    putExtra("position", player.currentPosition.toInt())
                    putExtra("return_result", true)

                    video.headers?.forEach { (key, value) ->
                        putExtra(key, value)
                    }

                    putExtra(
                        "extra_headers",
                        video.headers?.map { "${it.key}: ${it.value}" }?.toTypedArray()
                    )

                    if (video.headers != null) {
                        val headersArray =
                            video.headers.flatMap { listOf(it.key, it.value) }.toTypedArray()
                        putExtra("headers", headersArray)
                    }
                }

                try {
                    val receiverIntent = Intent("ACTION_PLAYER_CHOSEN_TV").apply {
                        setPackage(requireContext().packageName)
                    }
                    val pendingIntent = PendingIntent.getBroadcast(
                        requireContext(), 0, receiverIntent,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
                    )

                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP_MR1) {
                        startActivity(
                            Intent.createChooser(
                                intent,
                                getString(R.string.player_external_player_title),
                                pendingIntent.intentSender
                            )
                        )
                    } else {
                        startActivity(
                            Intent.createChooser(
                                intent,
                                getString(R.string.player_external_player_title)
                            )
                        )
                    }
                } catch (e: Exception) {
                    Log.e("ExternalPlayer", "Errore selettore app TV", e)
                    startActivity(
                        Intent.createChooser(
                            intent,
                            getString(R.string.player_external_player_title)
                        )
                    )
                }
    }

    /** Saved watch position minus 10 s (cache first, then DB). */
    private fun savedResumePositionMs(): Long? {
        val videoType = args.videoType
        val provider = UserPreferences.currentProvider
        val watchItem: WatchItem? = when (videoType) {
            is Video.Type.Movie -> {
                val movie = if (provider != null) {
                    UserDataCache.read(requireContext(), provider)?.continueWatchingMovies
                        ?.find { it.id == videoType.id }?.toMovie()
                } else null
                movie ?: database.movieDao().getById(videoType.id)
            }
            is Video.Type.Episode -> {
                val episode = if (provider != null) {
                    UserDataCache.read(requireContext(), provider)?.continueWatchingEpisodes
                        ?.find { it.id == videoType.id }?.toEpisode()
                } else null
                episode ?: database.episodeDao().getById(videoType.id)
            }
        }
        return watchItem?.watchHistory
            ?.let { (it.lastPlaybackPositionMillis - 10.seconds.inWholeMilliseconds).coerceAtLeast(0) }
    }

    /** Tells the activity's IdleDimmer whether video is really playing (buffering that will resume counts). */
    private fun reportDimState() {
        val playing = ::player.isInitialized && player.playWhenReady &&
            (player.playbackState == Player.STATE_READY || player.playbackState == Player.STATE_BUFFERING)
        (activity as? IdleDimHost)?.idleDimmer?.setPlaying(playing)
    }

    /** One listener per player instance. */
    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            reportDimState()
            if (_binding == null) return
            binding.pvPlayer.keepScreenOn = isPlaying

            if (isPlaying) {
                progressSaver.recordStart(currentVideoTypeForUi())
                progressSaver.start(player)
                startProgressHandler()
            } else {
                progressSaver.stop()
                stopProgressHandler()
            }

            val hasUri = player.currentMediaItem?.localConfiguration?.uri
                ?.toString()?.isNotEmpty()
                ?: false

            if (!isPlaying && hasUri) {
                val snapshot = ProgressSaver.Snapshot.of(player)
                progressSaver.saveNow(snapshot)
                if (snapshot.hasReallyFinished && UserPreferences.autoplay) {
                    upNext.launchNext()
                }
            }
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            reportDimState()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            reportDimState()
            if (_binding == null) return
            if (playbackState == Player.STATE_READY) {
                binding.nextUi.model.isLoading = false
                updatePlayerScale()
                matchFrameRate()
                val server = currentServer ?: return
                if (switchedFromUnseekable(server)) return
                if (com.streamflixreborn.streamflix.fragments.player.engine.NoticeVideo.isNotice(player.duration)) {
                    // A short "no streams" notice instead of the video: move on to the next stream.
                    if (noticeReportedServerId != server.id) {
                        noticeReportedServerId = server.id
                        player.pause()
                        viewModel.onNoticeVideo(server, player.duration)
                    }
                    return
                }
                if (stickyReportedServerId != server.id) {
                    stickyReportedServerId = server.id
                    viewModel.onPlaybackStarted(server)
                }
            }
        }

        override fun onTracksChanged(tracks: androidx.media3.common.Tracks) {
            reportSilentAudio(tracks)
            autoSubtitles?.onTracksChanged(tracks)
            val embedded = ::player.isInitialized && embeddedSubtitles.onTracks(
                player,
                tracks,
                sideloaded = currentVideo?.subtitles.orEmpty().map { it.label }.toSet(),
                fileShowing = sideloadedSubtitles.isActive,
            )
            if (::player.isInitialized) subtitleRecall.onTracksChanged(player, tracks)
            reportStreamForSubtitles(tracks)
            autoSubtitleFetch.onTracks(
                tracks,
                textOff = ::player.isInitialized && !sideloadedSubtitles.isActive &&
                    C.TRACK_TYPE_TEXT in player.trackSelectionParameters.disabledTrackTypes,
                embedded = embedded,
            )
            maybeFetchAutoSubtitle()
            matchFrameRate()
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            if (_binding == null) return
            updatePlayerScale()
        }

        override fun onPlayerError(error: PlaybackException) {
            Log.e("PlayerTvFragment", "onPlayerError: ", error)
            // The empty placeholder shown while a server is being resolved is not a server failure.
            if (player.currentMediaItem?.localConfiguration?.uri?.toString().isNullOrEmpty()) return
            val position = player.currentPosition
            if (position > 0) pendingResumeMs = position
            Log.i("PlayerTvFragment", "Playback failed on ${currentServer?.name}, switching server at $position ms")
            viewModel.onPlaybackFailed(currentServer)
        }
    }

        private fun ExoPlayer.hasFinished(): Boolean {
            return this.duration > 0 && this.currentPosition > this.duration * 0.90
        }

        private fun ExoPlayer.hasReallyFinished(): Boolean {
            return this.duration > 0 &&
                    this.currentPosition >= (this.duration - UserPreferences.autoplayBuffer * 1000)
        }

        private fun currentVideoTypeForUi(): Video.Type = when (val type = args.videoType) {
            is Video.Type.Episode -> EpisodeManager.getCurrentEpisode()
                ?.takeIf { currentEpisode -> currentEpisode.id == type.id }
                ?: type
            is Video.Type.Movie -> type
        }

        private fun resolvePlayerTitle(videoType: Video.Type = currentVideoTypeForUi()): String {
            return when (videoType) {
                is Video.Type.Movie -> videoType.title
                is Video.Type.Episode -> videoType.tvShow.title.ifBlank { args.title }
            }
        }

        private fun resolvePlayerSubtitle(videoType: Video.Type = currentVideoTypeForUi()): String {
            return when (videoType) {
                is Video.Type.Movie -> args.subtitle
                is Video.Type.Episode -> {
                    val episodeTitle = videoType.title?.takeUnless { it.isBlank() } ?: args.subtitle
                    "S${videoType.season.number} E${videoType.number}  •  $episodeTitle"
                }
            }
        }

        private fun updatePlayerHeader(videoType: Video.Type = currentVideoTypeForUi()) {
            nextUi.setHeader(resolvePlayerTitle(videoType), resolvePlayerSubtitle(videoType))
        }

        private fun startProgressHandler() {
            progressHandler = android.os.Handler(android.os.Looper.getMainLooper())
            progressRunnable = Runnable {
                if (player.isPlaying) {
                    val position = player.currentPosition
                    val duration = player.duration
                    updateNextEpisodeOverlay(position, duration)
                }
                progressHandler.postDelayed(progressRunnable, 1000)
            }
            progressHandler.post(progressRunnable)
        progressHandler.post(skipRunnable)
        }

        private fun stopProgressHandler() {
            if (::progressHandler.isInitialized) {
                progressHandler.removeCallbacks(progressRunnable)
            progressHandler.removeCallbacks(skipRunnable)
            }
        }

    private fun updateNextEpisodeOverlay(positionMs: Long, durationMs: Long) {
        if (currentVideoTypeForUi() !is Video.Type.Episode) {
            hideNextEpisodeOverlay()
            return
        }
        upNext.onTick(positionMs, durationMs, skipSegments.segments?.creditsStartMs(durationMs))
    }

    private fun prefetchNextEpisodeServers() {
        val next = EpisodeManager.peekNextEpisode() ?: return
        viewModel.prefetchNextEpisode(next, currentServer?.name)
    }

        private fun ensureNextEpisodePrepared(currentEpisode: Video.Type.Episode) {
            if (EpisodeManager.peekNextEpisode() != null) {
                prefetchNextEpisodeServers()
                return
            }
            if (nextEpisodePrefetchTargetId == currentEpisode.id && nextEpisodePrefetchJob?.isActive == true) {
                return
            }

            nextEpisodePrefetchTargetId = currentEpisode.id
            nextEpisodePrefetchJob?.cancel()
            nextEpisodePrefetchJob = lifecycleScope.launch(Dispatchers.IO) {
                val loaded = EpisodeManager.ensureNextEpisodeAvailable(currentEpisode, database)
                withContext(Dispatchers.Main) {
                    if (!isAdded || _binding == null) return@withContext
                    setupEpisodeNavigationButtons()
                    if (loaded) prefetchNextEpisodeServers()
                }
            }
        }

        private fun hideNextEpisodeOverlay() {
            if (_binding == null) return
            nextUi.hideUpNext()
        }

        /** The fixed "+85 s" fallback, only offered while there is no skip-segment data for the title. */
        private fun showSkipIntroButton(show: Boolean) {
            if (show && !nextUi.skipIsFallback && !skipSegments.isShowing) {
                nextUi.skipIsFallback = true
                nextUi.showSkip(getString(R.string.player_skip_intro))
            } else if (!show && nextUi.skipIsFallback) {
                nextUi.skipIsFallback = false
                nextUi.showSkip(null)
            }
        }

        private var currentExtraBuffering = false
        private var currentSoftwareDecoder = false

    private fun initializePlayer(
        extraBuffering: Boolean,
        softwareDecoder: Boolean = currentSoftwareDecoder,
    ) {
        releasePlayer()
        currentExtraBuffering = extraBuffering
        currentSoftwareDecoder = softwareDecoder

        val streamSources = StreamDataSourceFactory(requireContext(), { currentVideo }, "TV")
        val built = PlayerFactory.build(
            context = requireContext(),
            dataSources = streamSources,
            softwareDecoder = softwareDecoder,
            extraBuffering = extraBuffering,
        )
        attachPlayer(built, streamSources)
    }

    private fun attachPlayer(built: PlayerFactory.Result, streamSources: StreamDataSourceFactory) {
        dataSources = streamSources
        mainBuilt = built
        playerTag = built.tag
        player = built.player
        analytics = built.analytics
        built.stalls.onStalled = {
            val server = currentServer
            if (server != null && viewModel.isPinned(server)) {
                // Picked by hand: keep buffering on it rather than moving elsewhere.
                Log.w("PlayerTvFragment", "${server.name} keeps stalling, staying on it (picked by hand)")
            } else if (server != null && player.currentPosition > 0 && !player.currentMediaItem?.localConfiguration?.uri?.toString().isNullOrEmpty()) {
                Log.w("PlayerTvFragment", "${server.name} keeps stalling, trying the next server at ${player.currentPosition} ms")
                com.streamflixreborn.streamflix.fragments.player.engine.StallMemory.record(server.name)
                pendingResumeMs = player.currentPosition
                viewModel.onPlaybackFailed(server)
            }
        }
        player.addListener(playerListener)
        autoSubtitles = TrackPreferences.AutoSubtitles(player)
        mediaSession = MediaSession.Builder(requireContext(), player).build()

        // The last picture stays up while another player takes over.
        binding.pvPlayer.setKeepContentOnPlayerReset(true)

        binding.pvPlayer.player = player
        binding.nextUi.player = player
        binding.settings.player = player
        binding.settings.subtitleView = binding.pvPlayer.subtitleView
        binding.settings.onSubtitlesClicked = {
            viewModel.getSubtitles(args.videoType)
        }
    }

        private fun mainPlayerOrNull(): ExoPlayer? = if (_binding != null && ::player.isInitialized) player else null

        private fun seamless(): SeamlessSwitch = seamlessSwitch ?: SeamlessSwitch(viewLifecycleOwner.lifecycleScope, object : SeamlessSwitch.Host {
            override val player: ExoPlayer? get() = mainPlayerOrNull()
            override fun createStandby(video: Video, server: Video.Server, startMs: Long, snapshot: PlaybackSnapshot?) =
                createStandbyPlayer(video, server, startMs, snapshot)
            override fun mainUsesSoftwareDecoder() = mainBuilt?.decoder?.isSoftware == true
            override fun commit(standby: Standby, play: Boolean) = commitStandby(standby, play)
            override fun fallBack(video: Video, server: Video.Server) {
                if (_binding != null) displayVideo(video, server, failover = true)
            }
            override fun failed(server: Video.Server) {
                if (_binding == null) return
                viewModel.onSwitchFailed(server, currentServer)
                if (switchWasChosen) showPlayerMessage(getString(R.string.player_switch_failed))
            }
        }).also { seamlessSwitch = it }

        /** True when the stream on screen is playing (or catching up) fine, so it can carry on while another one is prepared. */
        private fun mainIsHealthy(): Boolean {
            if (_binding == null || !::player.isInitialized) return false
            val uri = player.currentMediaItem?.localConfiguration?.uri?.toString()
            return !uri.isNullOrEmpty() && player.playerError == null && player.currentPosition > 0 &&
                (player.playbackState == Player.STATE_READY || player.playbackState == Player.STATE_BUFFERING)
        }

        private fun canSeamless(video: Video): Boolean =
            !hardSwitchNext &&
            mainIsHealthy() && !UserPreferences.tunneledPlayback &&
                PlayerSettingsView.Settings.ExtraBuffering.isEnabled == currentExtraBuffering &&
                PlayerSettingsView.Settings.SoftwareDecoder.isEnabled == currentSoftwareDecoder

        /** A second player that gets [video] ready (muted, paused, from [startMs]) while the first one plays on. */
        private fun createStandbyPlayer(video: Video, server: Video.Server, startMs: Long, snapshot: PlaybackSnapshot?): Standby {
            val streamSources = StreamDataSourceFactory(requireContext(), { video }, "TV")
            val limit = PrepLimit(if (TorrentSpec.isTorrentUri(video.source)) 30_000_000L else 20_000_000L)
            val built = PlayerFactory.build(
                context = requireContext(),
                dataSources = streamSources,
                softwareDecoder = currentSoftwareDecoder,
                extraBuffering = currentExtraBuffering,
                tag = ServerTag(server.name),
                limit = limit,
            )
            val standby = built.player
            standby.volume = 0f
            standby.playWhenReady = false
            standby.playlistMetadata = player.playlistMetadata
            streamSources.applyHeaders(video)
            standby.setMediaItem(mediaItemFor(video, server, snapshot))
            snapshot?.restore(standby)
            standby.seekTo(startMs)
            standby.prepare()
            return Standby(built, streamSources, video, server)
        }

        /** [standby] is ready and in the right place: it becomes the player on screen. Returns the one it replaces. */
        private fun commitStandby(standby: Standby, play: Boolean): ExoPlayer {
            val old = player
            old.removeListener(playerListener)
            stopProgressHandler()
            if (::mediaSession.isInitialized) mediaSession.release()
            standby.built.limit?.lift()
            currentVideo = standby.video
            currentServer = standby.server
            pendingResumeMs = null
            attachPlayer(standby.built, standby.dataSources)
            if (servers.none { it.id == standby.server.id }) {
                servers = listOf(standby.server) + servers
                player.playlistMetadata = MediaMetadata.Builder()
                    .setTitle(player.playlistMetadata.title)
                    .setMediaServers(servers.map { MediaServer(id = it.id, name = it.name) })
                    .build()
            }
            SubtitleStyler.apply(_binding?.pvPlayer?.subtitleView)
            updatePlayerHeader()
            nextUi.setServers(servers, standby.server)
            binding.nextUi.model.isLoading = false
            binding.nextUi.model.showExternalPlayerButton = true
            stickyReportedServerId = standby.server.id
            viewModel.onPlaybackStarted(standby.server)
            playerListener.onTracksChanged(player.currentTracks)
            sideloadedSubtitles.rebind()
            player.playWhenReady = play
            showPlayerMessage(getString(R.string.player_switched_server, standby.server.name))
            return old
        }

        private fun mediaItemFor(video: Video, server: Video.Server, snapshot: PlaybackSnapshot?): MediaItem =
            MediaItem.Builder()
                .setUri(video.source.toUri())
                .setMimeType(video.type)
                .setSubtitleConfigurations(video.subtitles.map { subtitle ->
                    MediaItem.SubtitleConfiguration.Builder(subtitle.file.toUri())
                        .setMimeType(subtitle.file.toSubtitleMimeType())
                        .setLabel(subtitle.label)
                        .setLanguage(LanguageMatcher.normalize(subtitle.label))
                        .setSelectionFlags(if (subtitle.default) C.SELECTION_FLAG_DEFAULT else 0)
                        .build()
                } + snapshot?.sideloaded.orEmpty())
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setMediaServerId(server.id)
                        .build()
                )
                .build()

        private fun releasePlayer() {
            seamlessSwitch?.cancel()
            stopProgressHandler()
            binding.pvPlayer.player = null
            binding.nextUi.player = null
            binding.settings.player = null
            binding.settings.subtitleView = null
            if (::player.isInitialized) {
                player.release()
            }
            if (::mediaSession.isInitialized) {
                mediaSession.release()
            }
        }

    }
