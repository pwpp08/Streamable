package com.streamflixreborn.streamflix.fragments.streams

import android.content.Context
import android.util.AttributeSet
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.streamflixreborn.streamflix.R
import com.streamflixreborn.streamflix.models.Video
import com.streamflixreborn.streamflix.torrent.StreamCatalog
import com.streamflixreborn.streamflix.torrent.StreamFilter
import com.streamflixreborn.streamflix.torrent.StreamOption
import com.streamflixreborn.streamflix.torrent.StremioAddons
import com.streamflixreborn.streamflix.utils.ThemeManager
import com.streamflixreborn.streamflix.utils.UserPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * The list of every stream the addons know for a title, to pick from by hand: tabs per addon, filters that are
 * kept between launches, a few rows at first and the rest on request. Streams appear as each addon answers.
 */
class StreamListView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : LinearLayout(context, attrs) {

    var onPlay: (StreamOption) -> Unit = {}

    private var all: List<StreamOption> = emptyList()
    private val offers = ArrayList<StremioAddons.Offer>()
    private var filter = StreamFilter.fromJson(UserPreferences.streamFilter)
    private var tab: String? = null
    private var expanded = false
    private var loading = false
    private var job: Job? = null

    private val density = resources.displayMetrics.density
    private fun dp(v: Int) = (v * density).toInt()

    private val count = TextView(context).apply {
        setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodySmall)
        setTextColor(ThemeManager.color(context, com.google.android.material.R.attr.colorOnSurfaceVariant))
    }
    private val filterButton = MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
        isAllCaps = false
        setOnClickListener {
            StreamFilterSheet.show(context, filter, StreamCatalog.languagesIn(all)) { next ->
                filter = next
                UserPreferences.streamFilter = next.toJson()
                render()
            }
        }
    }
    private val tabs = ChipGroup(context).apply {
        isSingleLine = true
        isSingleSelection = true
        isSelectionRequired = true
    }
    private val tabScroll = HorizontalScrollView(context).apply {
        isHorizontalScrollBarEnabled = false
        addView(tabs)
    }
    private val progress = LinearProgressIndicator(context).apply { isIndeterminate = true }
    private val status = TextView(context).apply {
        setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyMedium)
        setTextColor(ThemeManager.color(context, com.google.android.material.R.attr.colorOnSurfaceVariant))
        setPadding(0, dp(12), 0, dp(4))
    }
    private val rows = LinearLayout(context).apply { orientation = VERTICAL }
    private val more = MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
        isAllCaps = false
        setOnClickListener {
            expanded = !expanded
            render()
        }
    }

    init {
        orientation = VERTICAL
        val header = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
        }
        val titleBox = LinearLayout(context).apply { orientation = VERTICAL }
        titleBox.addView(TextView(context).apply {
            text = context.getString(R.string.streams_title)
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_TitleMedium)
            setTextColor(ThemeManager.color(context, com.google.android.material.R.attr.colorOnSurface))
        })
        titleBox.addView(count)
        header.addView(titleBox, LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(filterButton)
        addView(header)
        addView(tabScroll, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        addView(progress, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        addView(status)
        addView(rows)
        addView(more, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        render()
    }

    private var pending: Video.Type? = null

    /** Starts looking once the view is on screen (a recycled row is bound before it is attached); a new call replaces the one before. */
    fun load(type: Video.Type) {
        pending = type
        offers.clear()
        all = emptyList()
        loading = true
        render()
        if (isAttachedToWindow) startPending()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (pending != null) startPending()
    }

    private fun startPending() {
        val type = pending ?: return
        val scope = findViewTreeLifecycleOwner()?.lifecycleScope ?: return
        pending = null
        start(scope, type)
    }

    private fun start(scope: CoroutineScope, type: Video.Type) {
        job?.cancel()
        offers.clear()
        all = emptyList()
        tab = null
        expanded = false
        loading = true
        render()
        job = scope.launch {
            val torrents = UserPreferences.torrentEnabled
            runCatching {
                StremioAddons.offers(type, includeTorrentio = torrents) { offer ->
                    withContext(Dispatchers.Main) {
                        offers.add(offer)
                        all = StreamCatalog.build(offers.toList(), torrents)
                        render()
                    }
                }
            }
            loading = false
            render()
        }
    }

    fun cancel() {
        job?.cancel()
    }

    private fun resolutionLabel(r: Int) = when (r) {
        2160 -> "4K"
        0 -> "?"
        480 -> "SD"
        else -> "${r}p"
    }

    private fun render() {
        val addons = all.map { it.addon }.distinct()
        if (tab != null && tab !in addons) tab = null
        val inTab = if (tab == null) all else all.filter { it.addon == tab }
        val tidy = StreamCatalog.tidy(
            StreamCatalog.filter(inTab, filter),
            com.streamflixreborn.streamflix.utils.UserPreferences.spokenLanguages,
            keepAllLanguages = filter.languages.isNotEmpty(),
        )
        val shown = StreamCatalog.sort(tidy, filter.sort)

        val activeFilters = listOf(
            filter.resolutions.isNotEmpty(), filter.sources.isNotEmpty(), filter.codecs.isNotEmpty(), filter.languages.isNotEmpty(),
            filter.hdrOnly, !filter.showWeb || !filter.showTorrents, filter.minSeeders > 0, filter.maxSizeGb != null,
        ).count { it }
        filterButton.text = if (activeFilters > 0) context.getString(R.string.streams_filters_active, activeFilters) else context.getString(R.string.streams_filters)
        count.text = if (all.isEmpty()) "" else context.getString(R.string.streams_count, shown.size, inTab.size)

        // Tabs: All plus one per addon that answered.
        tabs.setOnCheckedStateChangeListener(null)
        tabs.removeAllViews()
        tabScroll.visibility = if (addons.size > 1) View.VISIBLE else View.GONE
        (listOf<String?>(null) + addons).forEach { name ->
            tabs.addView(
                Chip(ContextThemeWrapper(context, R.style.Widget_StreamFlix_Queue_FilterChip), null, 0).apply {
                    id = View.generateViewId()
                    text = name ?: context.getString(R.string.streams_all)
                    isCheckable = true
                    isChecked = name == tab
                    setOnClickListener {
                        tab = name
                        expanded = false
                        render()
                    }
                },
            )
        }

        progress.visibility = if (loading) View.VISIBLE else View.GONE
        status.visibility = if (shown.isEmpty()) View.VISIBLE else View.GONE
        status.text = when {
            shown.isNotEmpty() -> ""
            loading -> context.getString(R.string.streams_loading)
            all.isEmpty() -> context.getString(R.string.streams_none)
            else -> context.getString(R.string.streams_none_filtered)
        }

        rows.removeAllViews()
        val limit = if (expanded) MAX_ROWS else FIRST_ROWS
        val inflater = LayoutInflater.from(context)
        shown.take(limit).forEach { option ->
            val row = inflater.inflate(R.layout.item_stream_option, rows, false)
            bind(row, option)
            rows.addView(row)
        }
        more.visibility = if (shown.size > FIRST_ROWS) View.VISIBLE else View.GONE
        more.text = if (expanded) context.getString(R.string.streams_show_less) else context.getString(R.string.streams_show_all, minOf(shown.size, MAX_ROWS))
    }

    private fun bind(row: View, o: StreamOption) {
        val badge = row.findViewById<TextView>(R.id.tv_stream_badge)
        badge.text = resolutionLabel(o.resolution)
        if (o.resolution == 2160) {
            badge.backgroundTintList = android.content.res.ColorStateList.valueOf(
                ThemeManager.color(context, com.google.android.material.R.attr.colorPrimaryContainer),
            )
            badge.setTextColor(ThemeManager.color(context, com.google.android.material.R.attr.colorOnPrimaryContainer))
        }
        row.findViewById<TextView>(R.id.tv_stream_title).text = o.title
        val tags = listOfNotNull(o.source, o.codec, if (o.hdr) "HDR" else null, o.audio).joinToString(" · ")
        row.findViewById<TextView>(R.id.tv_stream_tags).apply {
            text = tags
            visibility = if (tags.isEmpty()) View.GONE else View.VISIBLE
        }
        val extra = buildList {
            add(listOfNotNull(o.addon, o.host).joinToString(" · "))
            if (o.languages.isNotEmpty()) add(o.languages.take(5).joinToString(" "))
            if (o.sizeBytes > 0) add(String.format(Locale.US, "%.1f GB", o.sizeGb))
            o.seeders?.let { add("▲ $it") }
            if (!o.torrent) add("web")
        }.joinToString("  ·  ")
        row.findViewById<TextView>(R.id.tv_stream_extra).text = extra
        row.setOnClickListener { onPlay(o) }
    }

    private companion object {
        const val FIRST_ROWS = 8
        const val MAX_ROWS = 80
    }
}
