package com.streamflixreborn.streamflix.fragments.streams

import android.content.Context
import android.view.ContextThemeWrapper
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.materialswitch.MaterialSwitch
import com.streamflixreborn.streamflix.R
import com.streamflixreborn.streamflix.torrent.StreamFilter
import com.streamflixreborn.streamflix.torrent.StreamSort
import com.streamflixreborn.streamflix.torrent.TorrentBrowser
import com.streamflixreborn.streamflix.utils.ThemeManager

/**
 * The stream list's filters in a bottom sheet. Every change is applied and handed back at once; the caller
 * keeps it, so the filters stay the same for the next title and the next launch.
 */
object StreamFilterSheet {

    fun show(context: Context, start: StreamFilter, languages: List<String>, onChange: (StreamFilter) -> Unit) {
        var filter = start
        val dialog = BottomSheetDialog(context)
        val density = context.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()

        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(24))
        }
        val reset = MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle)
        fun change(next: StreamFilter) {
            filter = next
            onChange(next)
        }

        fun label(text: String) = TextView(context).apply {
            this.text = text
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_LabelLarge)
            setTextColor(ThemeManager.color(context, com.google.android.material.R.attr.colorOnSurfaceVariant))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(16) }
        }

        fun <T> chips(
            title: String,
            entries: List<Pair<String, T>>,
            single: Boolean,
            checked: (T) -> Boolean,
            onPick: (T, Boolean) -> Unit,
        ) {
            content.addView(label(title))
            val group = ChipGroup(context).apply {
                isSingleSelection = single
                isSelectionRequired = single
            }
            entries.forEach { (text, value) ->
                group.addView(
                    Chip(ContextThemeWrapper(context, R.style.Widget_StreamFlix_Queue_FilterChip), null, 0).apply {
                        id = View.generateViewId()
                        this.text = text
                        isCheckable = true
                        isChecked = checked(value)
                        setOnClickListener { onPick(value, isChecked) }
                    },
                )
            }
            content.addView(group)
        }

        chips(
            context.getString(R.string.streams_kind),
            listOf(context.getString(R.string.streams_kind_web) to true, context.getString(R.string.streams_kind_torrent) to false),
            single = false,
            checked = { web -> if (web) filter.showWeb else filter.showTorrents },
            onPick = { web, on -> change(if (web) filter.copy(showWeb = on) else filter.copy(showTorrents = on)) },
        )
        chips(
            context.getString(R.string.torrents_resolution),
            TorrentBrowser.RESOLUTIONS.map { (if (it == 2160) "4K" else if (it == 480) "SD" else "${it}p") to it },
            single = false,
            checked = { it in filter.resolutions },
            onPick = { value, on -> change(filter.copy(resolutions = if (on) filter.resolutions + value else filter.resolutions - value)) },
        )
        chips(
            context.getString(R.string.torrents_source),
            TorrentBrowser.SOURCES.map { it to it },
            single = false,
            checked = { it in filter.sources },
            onPick = { value, on -> change(filter.copy(sources = if (on) filter.sources + value else filter.sources - value)) },
        )
        chips(
            context.getString(R.string.torrents_codec),
            TorrentBrowser.CODECS.map { it to it },
            single = false,
            checked = { it in filter.codecs },
            onPick = { value, on -> change(filter.copy(codecs = if (on) filter.codecs + value else filter.codecs - value)) },
        )
        if (languages.isNotEmpty()) {
            chips(
                context.getString(R.string.streams_language),
                languages.map { it to it },
                single = false,
                checked = { it in filter.languages },
                onPick = { value, on -> change(filter.copy(languages = if (on) filter.languages + value else filter.languages - value)) },
            )
        }
        content.addView(MaterialSwitch(context).apply {
            text = context.getString(R.string.streams_hdr_only)
            isChecked = filter.hdrOnly
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(12) }
            setOnCheckedChangeListener { _, on -> change(filter.copy(hdrOnly = on)) }
        })
        chips(
            context.getString(R.string.torrents_seeders),
            listOf(0, 5, 20, 100).map { (if (it == 0) context.getString(R.string.streams_seeders_any) else "$it+") to it },
            single = true,
            checked = { it == filter.minSeeders },
            onPick = { value, _ -> change(filter.copy(minSeeders = value)) },
        )
        chips(
            context.getString(R.string.torrents_size),
            listOf<Double?>(null, 2.0, 5.0, 10.0, 20.0, 40.0).map { (if (it == null) context.getString(R.string.streams_seeders_any) else "≤ ${it.toInt()} GB") to it },
            single = true,
            checked = { it == filter.maxSizeGb },
            onPick = { value, _ -> change(filter.copy(maxSizeGb = value)) },
        )
        chips(
            context.getString(R.string.torrents_sort),
            listOf(
                context.getString(R.string.torrents_sort_quality) to StreamSort.QUALITY,
                context.getString(R.string.torrents_sort_size) to StreamSort.SIZE,
                context.getString(R.string.torrents_sort_seeders) to StreamSort.SEEDERS,
            ),
            single = true,
            checked = { it == filter.sort },
            onPick = { value, _ -> change(filter.copy(sort = value)) },
        )

        content.addView(TextView(context).apply {
            text = context.getString(R.string.streams_filters_saved)
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodySmall)
            setTextColor(ThemeManager.color(context, com.google.android.material.R.attr.colorOnSurfaceVariant))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(16) }
        })
        reset.apply {
            text = context.getString(R.string.streams_filters_reset)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(12) }
            setOnClickListener {
                change(StreamFilter())
                dialog.dismiss()
                show(context, StreamFilter(), languages, onChange)
            }
        }
        content.addView(reset)

        dialog.setContentView(ScrollView(context).apply { addView(content) })
        dialog.show()
    }
}
