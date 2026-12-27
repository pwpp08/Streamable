package com.streamflixreborn.streamflix.fragments.player.engine

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.drawable.Drawable
import android.os.Build
import com.bumptech.glide.Glide
import com.bumptech.glide.request.target.CustomTarget
import com.bumptech.glide.request.transition.Transition
import com.streamflixreborn.streamflix.R
import com.streamflixreborn.streamflix.fragments.player.settings.PlayerSettingsView
import com.streamflixreborn.streamflix.fragments.player.settings.PlayerSettingsView.Settings
import com.streamflixreborn.streamflix.models.Video
import com.streamflixreborn.streamflix.nextui.NextPlayerOverlayView
import com.streamflixreborn.streamflix.nextui.Picker
import com.streamflixreborn.streamflix.nextui.PickerAction
import com.streamflixreborn.streamflix.nextui.PickerItem
import com.streamflixreborn.streamflix.nextui.UpNext
import com.streamflixreborn.streamflix.utils.UserPreferences

/**
 * Glue between the NextPlayer Compose controls ([NextPlayerOverlayView]) and what the player
 * fragments already own. The audio, subtitle, quality and server lists are the lists the legacy
 * settings panel keeps (already filtered to the user's spoken languages), so both UIs agree.
 */
class NextUiBinder(
    private val ui: NextPlayerOverlayView,
    private val settings: PlayerSettingsView,
    isTv: Boolean,
) {
    private val context: Context get() = ui.context
    private val model get() = ui.model

    /** The name of the subtitle file drawn over the video (OpenSubtitles / Stremio / SubDL / automatic), or null. */
    var sideloadedLabel: () -> String? = { null }

    /** The catalog id of the active sideloaded subtitle, or null. */
    var sideloadedId: () -> String? = { null }

    /** Catalog id currently downloading, or null. */
    var downloadingSubtitleId: String? = null

    /** Latest catalog groups from PlayerViewModel. */
    var catalogGroups: List<SubtitleCatalog.Group> = emptyList()

    /** True while subtitle sources are still loading in the background. */
    var subtitlesLoading: Boolean = false

    /** The viewer chose "Off": the file drawn over the video goes too, and nothing is loaded automatically. */
    var onSubtitlesOff: () -> Unit = {}

    /** Called when the user selects an external catalog entry. */
    var onSelectCatalogEntry: (SubtitleCatalog.Entry) -> Unit = {}

    /** Called when the user chooses to pick a local subtitle file. */
    var onPickLocalSubtitle: () -> Unit = { settings.showSubtitles() }

    /** Called when the user applies a live subtitle offset (should refresh sideloaded cues immediately without seeking). */
    var onApplySubtitleOffset: (Long) -> Unit = {}

    /** Called when the user changes a quick appearance setting (size, margin, preset, background). */
    var onSubtitleStyleChanged: () -> Unit = {}

    /** Returns the player's current playback position in ms for 2-tap sync. */
    var currentPositionMs: () -> Long = { ui.player?.currentPosition?.coerceAtLeast(0L) ?: 0L }

    /** Two-tap sync helper reset per title. */
    val syncHelper = SubtitleSyncHelper()
    private var syncPendingPrompt: String? = null

    /** Set while a skip pill is only the fixed "+85 s" fallback (no segment data for this title). */
    var skipIsFallback: Boolean = false

    init {
        model.isTv = isTv
        model.seekIncrementMs = 10_000L
        model.gesturesEnabled = UserPreferences.playerGestures
        // Every video opens in Auto fit; a change from the player's button lasts for this video only.
        UserPreferences.playerResize = UserPreferences.PlayerResize.Auto
        model.initialContentScale = UserPreferences.playerResize.contentScale
        model.isPictureInPictureSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !isTv &&
            context.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
    }

    fun refreshGestureSetting() {
        model.gesturesEnabled = UserPreferences.playerGestures
    }

    fun setHeader(title: String, subtitle: String) {
        model.title = title
        model.subtitle = subtitle
    }

    fun setEpisodeNavigation(hasPrevious: Boolean, hasNext: Boolean) {
        model.hasPrevious = hasPrevious
        model.hasNext = hasNext
    }

    /** Called when the viewer picks a server in the Compose Servers sheet. */
    var onServerSelected: ((Video.Server) -> Unit)? = null

    private var currentServers: List<Video.Server> = emptyList()
    private var currentServerId: String? = null

    fun setServers(servers: List<Video.Server>, current: Video.Server?) {
        val merged = if (current != null && servers.none { it.id == current.id }) {
            listOf(current) + servers
        } else {
            servers
        }
        currentServers = merged
        currentServerId = current?.id ?: currentServerId
        model.showServerButton = merged.size > 1
        model.serverName = current?.name
    }

    fun showMessage(text: String) = model.showMessage(text)

    fun showSkip(label: String?) {
        model.skipLabel = label
    }

    fun showUpNext(next: Video.Type.Episode, secondsLeft: Int?) {
        val wasShowing = model.upNext != null
        model.upNext = UpNext(
            label = context.getString(R.string.player_next_episode_up_next),
            meta = context.getString(
                R.string.tv_show_item_season_number_episode_number,
                next.season.number,
                next.number,
            ),
            title = next.title ?: context.getString(R.string.episode_number, next.number),
            countdownText = if (secondsLeft != null) {
                context.getString(R.string.player_next_episode_autoplay_in, secondsLeft)
            } else {
                context.getString(R.string.player_next_episode_ready)
            },
            secondsLeft = secondsLeft,
            totalSeconds = UserPreferences.upNextSeconds,
            playLabel = context.getString(R.string.player_next_episode_action),
            cancelLabel = context.getString(R.string.player_up_next_cancel),
        )
        if (!wasShowing) loadPoster(next.poster ?: next.tvShow.poster)
    }

    fun hideUpNext() {
        model.upNext = null
        model.upNextPoster = null
    }

    val isUpNextShowing: Boolean get() = model.upNext != null

    private fun loadPoster(url: String?) {
        model.upNextPoster = null
        if (url.isNullOrBlank()) return
        Glide.with(context.applicationContext)
            .asBitmap()
            .load(url)
            .override(240, 135)
            .into(object : CustomTarget<Bitmap>() {
                override fun onResourceReady(resource: Bitmap, transition: Transition<in Bitmap>?) {
                    if (model.upNext != null) model.upNextPoster = resource
                }

                override fun onLoadCleared(placeholder: Drawable?) {}
            })
    }

    // Pickers ------------------------------------------------------------------------------

    fun showServers() {
        val items = if (currentServers.isNotEmpty()) {
            val counts = HashMap<String, Int>()
            val totals = currentServers.groupingBy { it.name }.eachCount()
            currentServers.map { server ->
                val seen = counts.merge(server.name, 1, Int::plus) ?: 1
                val displayName = if ((totals[server.name] ?: 1) > 1) "${server.name} #$seen" else server.name
                val selected = server.id == currentServerId
                PickerItem(label = displayName, selected = selected) {
                    val custom = onServerSelected
                    if (custom != null) {
                        custom(server)
                    } else {
                        Settings.Server.list.firstOrNull { it.id == server.id }?.let(settings::selectServer)
                    }
                }
            }
        } else {
            Settings.Server.list.map { server ->
                PickerItem(label = server.name, selected = server.isSelected) {
                    settings.selectServer(server)
                }
            }
        }
        model.picker = Picker(
            title = context.getString(R.string.player_settings_servers_title),
            items = items,
        )
    }

    fun showQuality() {
        val auto = Settings.Quality.Auto
        val items = Settings.Quality.list.map { quality ->
            when (quality) {
                is Settings.Quality.Auto -> {
                    val playing = auto.currentTrack
                    PickerItem(
                        label = if (playing != null && auto.isSelected) {
                            context.getString(R.string.player_settings_quality_auto_selected, playing.displayHeight)
                        } else {
                            context.getString(R.string.player_settings_quality_auto)
                        },
                        selected = auto.isSelected,
                    ) { settings.selectQuality(quality) }
                }

                is Settings.Quality.VideoTrackInformation -> PickerItem(
                    label = context.getString(R.string.player_settings_quality, quality.displayHeight),
                    selected = quality.isSelected,
                ) { settings.selectQuality(quality) }
            }
        }
        model.picker = Picker(
            title = context.getString(R.string.player_settings_quality_title),
            items = items,
        )
    }

    fun showAudio() {
        val tracks = Settings.Audio.list.filterIsInstance<Settings.Audio.AudioTrackInformation>()
        val hasToggle = Settings.Audio.list.contains(Settings.Audio.ShowAllLanguages)
        model.picker = Picker(
            title = context.getString(R.string.player_settings_audio_title),
            items = tracks.map { track ->
                PickerItem(label = track.name, selected = track.isSelected) {
                    settings.selectAudio(track)
                }
            },
            actions = buildList {
                if (hasToggle) add(languageFilterAction { showAudio() })
                add(
                    PickerAction(
                        label = context.getString(
                            R.string.player_leveling_action,
                            context.resources.getStringArray(R.array.settings_audio_leveling_entries)[UserPreferences.audioLeveling],
                        ),
                        dismiss = false,
                    ) { showLeveling() },
                )
            },
        )
    }

    private fun showLeveling() {
        val names = context.resources.getStringArray(R.array.settings_audio_leveling_entries)
        model.picker = Picker(
            title = context.getString(R.string.settings_audio_leveling_title),
            items = names.indices.map { level ->
                PickerItem(
                    label = names[level],
                    selected = UserPreferences.audioLeveling == level,
                ) { UserPreferences.audioLeveling = level }
            },
        )
    }

    fun showSubtitles() {
        syncHelper.setOffset(com.streamflixreborn.streamflix.utils.SubtitleOffset.offsetMs)
        model.subtitleSheet = buildSubtitleSheet()
    }

    fun refreshSubtitleSheetIfOpen() {
        if (model.subtitleSheet != null) {
            model.subtitleSheet = buildSubtitleSheet()
        }
    }

    private fun buildSubtitleSheet(): com.streamflixreborn.streamflix.nextui.SubtitleSheetModel {
        val embeddedTracks = Settings.Subtitle.list
            .filterIsInstance<Settings.Subtitle.TextTrackInformation>()
        val activeFileId = sideloadedId()
        val activeFileLabel = sideloadedLabel()
        val isEmbeddedSelected = embeddedTracks.any { it.isSelected } && activeFileLabel == null
        val isOff = !isEmbeddedSelected && activeFileLabel == null

        // Merge embedded tracks into the catalog groups so built-in tracks always appear first inside their language.
        val embeddedByIso = embeddedTracks.groupBy { track ->
            val code = track.languageCode ?: com.streamflixreborn.streamflix.utils.LanguageMatcher.detect(track.language, track.label)
            code?.lowercase() ?: "und"
        }

        val allIsos = LinkedHashSet<String>()
        UserPreferences.spokenLanguages.forEach { raw ->
            val iso = raw.lowercase()
            if (embeddedByIso.containsKey(iso) || catalogGroups.any { it.iso1 == iso }) allIsos += iso
        }
        embeddedByIso.keys.forEach { allIsos += it }
        catalogGroups.forEach { allIsos += it.iso1 }

        val catalogByIso = catalogGroups.associateBy { it.iso1 }
        val languages = allIsos.mapNotNull { iso ->
            val embeddedForLang = embeddedByIso[iso].orEmpty()
            val catalogForLang = catalogByIso[iso]
            val items = buildList {
                embeddedForLang.forEachIndexed { idx, track ->
                    val title = listOfNotNull(track.language, track.label.takeIf { it.isNotBlank() })
                        .distinct()
                        .joinToString(" • ")
                        .ifBlank { track.name }
                    val selected = track.isSelected && activeFileLabel == null
                    add(
                        com.streamflixreborn.streamflix.nextui.SubtitleTrackUi(
                            id = "emb:$iso:$idx:${track.trackIndex}",
                            title = title,
                            meta = "Built-in",
                            badge = "In sync",
                            selected = selected,
                            onSelect = {
                                onSubtitlesOff()
                                settings.selectSubtitle(track)
                            },
                        ),
                    )
                }
                catalogForLang?.entries?.forEach { entry ->
                    val selected = (activeFileId != null && entry.id == activeFileId) ||
                        (activeFileId == null && activeFileLabel != null && entry.title == activeFileLabel)
                    add(
                        com.streamflixreborn.streamflix.nextui.SubtitleTrackUi(
                            id = entry.id,
                            title = entry.title,
                            meta = entry.meta,
                            badge = entry.badge,
                            selected = selected,
                            loading = downloadingSubtitleId == entry.id,
                            onSelect = { onSelectCatalogEntry(entry) },
                        ),
                    )
                }
            }
            if (items.isEmpty()) return@mapNotNull null
            val name = catalogForLang?.languageName ?: LanguageFlags.displayName(iso, embeddedForLang.firstOrNull()?.language)
            val flag = catalogForLang?.flag ?: LanguageFlags.flagFor(iso)
            com.streamflixreborn.streamflix.nextui.SubtitleLanguageUi(
                code = iso,
                name = name,
                flag = flag,
                count = items.size,
                hasSelected = items.any { it.selected },
                tracks = items,
            )
        }

        val presets = UserPreferences.SubtitlePreset.entries
        val currentStyle = SubtitleStyler.effectiveStyle()
        val backgroundEnabled = android.graphics.Color.alpha(currentStyle.backgroundColor) > 0

        val syncState = com.streamflixreborn.streamflix.nextui.SubtitleSyncState(
            offsetMs = com.streamflixreborn.streamflix.utils.SubtitleOffset.offsetMs,
            pendingPrompt = syncPendingPrompt,
            onHeardAudio = {
                when (val res = syncHelper.onHeardAudio(currentPositionMs())) {
                    is SubtitleSyncHelper.Result.Waiting -> syncPendingPrompt = res.prompt
                    is SubtitleSyncHelper.Result.Applied -> {
                        syncPendingPrompt = null
                        applyOffset(res.newOffsetMs)
                    }
                }
                refreshSubtitleSheetIfOpen()
            },
            onSawCaption = {
                when (val res = syncHelper.onSawCaption(currentPositionMs())) {
                    is SubtitleSyncHelper.Result.Waiting -> syncPendingPrompt = res.prompt
                    is SubtitleSyncHelper.Result.Applied -> {
                        syncPendingPrompt = null
                        applyOffset(res.newOffsetMs)
                    }
                }
                refreshSubtitleSheetIfOpen()
            },
            onNudgeMs = { delta ->
                syncPendingPrompt = null
                applyOffset(syncHelper.nudge(delta))
                refreshSubtitleSheetIfOpen()
            },
            onResetOffset = {
                syncPendingPrompt = null
                applyOffset(syncHelper.reset())
                refreshSubtitleSheetIfOpen()
            },
        )

        val sizeSteps = Settings.Subtitle.Style.TextSize.list.map { it.value }
        val currentSizeIdx = sizeSteps.indexOfFirst { it == UserPreferences.captionTextSize }.takeIf { it >= 0 } ?: sizeSteps.indexOf(1f).coerceAtLeast(0)
        val marginSteps = (0..100 step 4).toList()
        val currentMarginIdx = marginSteps.indexOfFirst { it >= UserPreferences.captionMargin }.takeIf { it >= 0 } ?: 6

        val styleState = com.streamflixreborn.streamflix.nextui.SubtitleStyleState(
            textSizePercent = (UserPreferences.captionTextSize * 100f).toInt(),
            marginDp = UserPreferences.captionMargin,
            presetIndex = presets.indexOf(UserPreferences.subtitlePreset).coerceAtLeast(0),
            presetNames = listOf("Classic", "Yellow", "Outline", "Large"),
            backgroundEnabled = backgroundEnabled,
            onTextSizeStep = { step ->
                val next = (currentSizeIdx + step).coerceIn(0, sizeSteps.lastIndex)
                UserPreferences.captionTextSize = sizeSteps[next]
                onSubtitleStyleChanged()
                refreshSubtitleSheetIfOpen()
            },
            onMarginStep = { step ->
                val next = (currentMarginIdx + step).coerceIn(0, marginSteps.lastIndex)
                UserPreferences.captionMargin = marginSteps[next]
                onSubtitleStyleChanged()
                refreshSubtitleSheetIfOpen()
            },
            onSelectPreset = { index ->
                UserPreferences.subtitlePreset = presets.getOrElse(index) { UserPreferences.SubtitlePreset.CLASSIC }
                UserPreferences.captionStyle = Settings.Subtitle.Style.DEFAULT
                onSubtitleStyleChanged()
                refreshSubtitleSheetIfOpen()
            },
            onToggleBackground = {
                val base = SubtitleStyler.effectiveStyle()
                val newBg = if (android.graphics.Color.alpha(base.backgroundColor) > 0) {
                    android.graphics.Color.TRANSPARENT
                } else {
                    android.graphics.Color.argb(140, 0, 0, 0)
                }
                UserPreferences.captionStyle = androidx.media3.ui.CaptionStyleCompat(
                    base.foregroundColor,
                    newBg,
                    base.windowColor,
                    base.edgeType,
                    base.edgeColor,
                    base.typeface,
                )
                onSubtitleStyleChanged()
                refreshSubtitleSheetIfOpen()
            },
            onOpenAdvancedStyle = { settings.showSubtitles() },
        )

        return com.streamflixreborn.streamflix.nextui.SubtitleSheetModel(
            isOff = isOff,
            isLoading = subtitlesLoading,
            languages = languages,
            sync = syncState,
            style = styleState,
            onTurnOff = {
                onSubtitlesOff()
                settings.selectSubtitle(Settings.Subtitle.None)
            },
            onLocalFile = onPickLocalSubtitle,
        )
    }

    private fun applyOffset(offsetMs: Long) {
        com.streamflixreborn.streamflix.utils.SubtitleOffset.offsetMs = offsetMs
        onApplySubtitleOffset(offsetMs)
    }

    private fun languageFilterAction(reopen: () -> Unit) = PickerAction(
        label = context.getString(R.string.player_settings_show_all_languages),
        dismiss = false,
    ) {
        settings.toggleLanguageFilter()
        reopen()
    }
}
