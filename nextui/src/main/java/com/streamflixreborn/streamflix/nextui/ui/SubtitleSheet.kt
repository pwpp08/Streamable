package com.streamflixreborn.streamflix.nextui.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.streamflixreborn.streamflix.nextui.LocalIsTv
import com.streamflixreborn.streamflix.nextui.R
import com.streamflixreborn.streamflix.nextui.SubtitleLanguageUi
import com.streamflixreborn.streamflix.nextui.SubtitleSheetModel
import com.streamflixreborn.streamflix.nextui.SubtitleTrackUi
import com.streamflixreborn.streamflix.nextui.components.requestFocusUntilLanded
import com.streamflixreborn.streamflix.nextui.extensions.noRippleClickable
import java.util.Locale

private sealed interface SubtitlePage {
    data object Languages : SubtitlePage
    data class Tracks(val code: String) : SubtitlePage
    data object Customize : SubtitlePage
}

@Composable
fun BoxScope.SubtitleSheet(
    show: Boolean,
    model: SubtitleSheetModel?,
    onDismiss: () -> Unit,
) {
    var lastModel by remember { mutableStateOf<SubtitleSheetModel?>(null) }
    if (model != null) lastModel = model
    val content = lastModel ?: return

    val isTv = LocalIsTv.current
    val colors = MaterialTheme.colorScheme
    var page by remember { mutableStateOf<SubtitlePage>(SubtitlePage.Languages) }
    var previousPage by remember { mutableStateOf<SubtitlePage>(SubtitlePage.Languages) }
    var query by remember { mutableStateOf("") }
    val focusRequester = remember { FocusRequester() }

    LaunchedEffect(show) {
        if (show) {
            page = SubtitlePage.Languages
            query = ""
            if (isTv) focusRequester.requestFocusUntilLanded(attempts = 6)
        }
    }

    val navigateBack: () -> Unit = {
        when (page) {
            SubtitlePage.Languages -> onDismiss()
            is SubtitlePage.Tracks -> page = SubtitlePage.Languages
            SubtitlePage.Customize -> page = if (previousPage is SubtitlePage.Tracks) previousPage else SubtitlePage.Languages
        }
    }

    AnimatedVisibility(
        modifier = Modifier
            .align(Alignment.Center)
            .fillMaxSize(),
        visible = show,
        enter = fadeIn(tween(160)) + scaleIn(initialScale = 0.96f, animationSpec = tween(180)),
        exit = fadeOut(tween(130)) + scaleOut(targetScale = 0.97f, animationSpec = tween(140)),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(colors.scrim.copy(alpha = 0.48f))
                .noRippleClickable(onClick = onDismiss)
                .safeDrawingPadding()
                .padding(horizontal = 24.dp, vertical = 18.dp)
                .onPreviewKeyEvent { event ->
                    if (event.type == KeyEventType.KeyDown && event.key == Key.Back) {
                        navigateBack()
                        true
                    } else {
                        false
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 720.dp)
                    .fillMaxWidth(if (isTv) 0.78f else 0.96f)
                    .noRippleClickable { /* absorb clicks inside sheet */ },
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Surface(
                    shape = RoundedCornerShape(24.dp),
                    color = colors.surfaceContainerHigh,
                    contentColor = colors.onSurface,
                    tonalElevation = 3.dp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .heightIn(min = 180.dp, max = if (isTv) 520.dp else 460.dp)
                        .focusGroup(),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 14.dp, bottom = 10.dp),
                    ) {
                        val activeLanguage = (page as? SubtitlePage.Tracks)?.let { target ->
                            content.languages.firstOrNull { it.code == target.code }
                        }
                        SubtitleSheetHeader(
                            page = page,
                            activeLanguage = activeLanguage,
                            onBack = navigateBack,
                            onCustomize = {
                                if (page != SubtitlePage.Customize) {
                                    previousPage = page
                                    page = SubtitlePage.Customize
                                }
                            },
                        )
                        HorizontalDivider(
                            modifier = Modifier.padding(horizontal = 18.dp, vertical = 8.dp),
                            color = colors.outlineVariant,
                        )

                        AnimatedContent(
                            targetState = page,
                            transitionSpec = {
                                val forward = targetState !is SubtitlePage.Languages
                                val enter = slideInHorizontally(tween(180)) { if (forward) it / 4 else -it / 4 } + fadeIn(tween(160))
                                val exit = slideOutHorizontally(tween(140)) { if (forward) -it / 5 else it / 5 } + fadeOut(tween(120))
                                enter togetherWith exit
                            },
                            label = "subtitleSheetPage",
                        ) { targetPage ->
                            when (targetPage) {
                                SubtitlePage.Languages -> LanguagesPage(
                                    model = content,
                                    isTv = isTv,
                                    query = query,
                                    onQueryChange = { query = it },
                                    firstFocusRequester = focusRequester,
                                    onOpenLanguage = { lang -> page = SubtitlePage.Tracks(lang.code) },
                                    onTurnOff = {
                                        content.onTurnOff()
                                        onDismiss()
                                    },
                                    onLocalFile = {
                                        onDismiss()
                                        content.onLocalFile()
                                    },
                                )

                                is SubtitlePage.Tracks -> {
                                    val lang = content.languages.firstOrNull { it.code == targetPage.code }
                                    if (lang == null) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(24.dp),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Text(
                                                text = stringResource(R.string.subtitles_empty),
                                                color = colors.onSurfaceVariant,
                                                style = MaterialTheme.typography.bodyMedium,
                                            )
                                        }
                                    } else {
                                        TracksPage(
                                            language = lang,
                                            onSelectTrack = { track ->
                                                track.onSelect()
                                                onDismiss()
                                            },
                                        )
                                    }
                                }

                                SubtitlePage.Customize -> CustomizePage(
                                    model = content,
                                    onOpenAdvanced = {
                                        onDismiss()
                                        content.style.onOpenAdvancedStyle()
                                    },
                                )
                            }
                        }
                    }
                }

                FilledTonalButton(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(46.dp),
                    onClick = onDismiss,
                ) {
                    Text(
                        text = stringResource(R.string.subtitles_close),
                        style = MaterialTheme.typography.labelLarge.copy(
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = 0.8.sp,
                        ),
                    )
                }
            }
        }
    }
}

@Composable
private fun SubtitleSheetHeader(
    page: SubtitlePage,
    activeLanguage: SubtitleLanguageUi?,
    onBack: () -> Unit,
    onCustomize: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FocusableRowSurface(
            shape = CircleShape,
            onClick = onBack,
            contentPadding = PaddingValues(8.dp),
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_arrow_left),
                contentDescription = stringResource(R.string.back),
                tint = colors.onSurface,
                modifier = Modifier.size(20.dp),
            )
        }
        Spacer(Modifier.width(8.dp))
        Text(
            text = when (page) {
                SubtitlePage.Languages -> stringResource(R.string.subtitles_title)
                is SubtitlePage.Tracks -> activeLanguage?.let { "${it.flag}  ${it.name}" }
                    ?: stringResource(R.string.subtitles_title)
                SubtitlePage.Customize -> stringResource(R.string.subtitles_customize)
            },
            color = colors.onSurface,
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (page != SubtitlePage.Customize) {
            TextButton(onClick = onCustomize) {
                Text(
                    text = stringResource(R.string.subtitles_customize),
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }
    }
}

@Composable
private fun LanguagesPage(
    model: SubtitleSheetModel,
    isTv: Boolean,
    query: String,
    onQueryChange: (String) -> Unit,
    firstFocusRequester: FocusRequester,
    onOpenLanguage: (SubtitleLanguageUi) -> Unit,
    onTurnOff: () -> Unit,
    onLocalFile: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val filtered = remember(model.languages, query) {
        val q = query.trim()
        if (q.isEmpty()) model.languages
        else model.languages.filter {
            it.name.contains(q, ignoreCase = true) || it.code.contains(q, ignoreCase = true)
        }
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        if (!isTv && model.languages.size > 10) {
            BasicTextField(
                value = query,
                onValueChange = onQueryChange,
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium.copy(color = colors.onSurface),
                cursorBrush = SolidColor(colors.primary),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 4.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(colors.surfaceContainer)
                    .border(1.dp, colors.outlineVariant, RoundedCornerShape(14.dp))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                decorationBox = { inner ->
                    if (query.isEmpty()) {
                        Text(
                            text = stringResource(R.string.subtitles_search_hint),
                            color = colors.onSurfaceVariant,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                    inner()
                },
            )
            Spacer(Modifier.height(4.dp))
        }

        LazyColumn(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 2.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            item(key = "__off__") {
                FocusableRowSurface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(firstFocusRequester),
                    onClick = onTurnOff,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
                ) {
                    Text(
                        text = "\uD83D\uDEAB",
                        fontSize = 18.sp,
                        modifier = Modifier.width(30.dp),
                    )
                    Text(
                        text = stringResource(R.string.subtitles_off),
                        color = if (model.isOff) colors.primary else colors.onSurface,
                        style = MaterialTheme.typography.bodyLarge.copy(
                            fontWeight = if (model.isOff) FontWeight.SemiBold else FontWeight.Normal,
                        ),
                        modifier = Modifier.weight(1f),
                    )
                    if (model.isOff) {
                        Text("✓", color = colors.primary, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                    }
                }
            }

            if (model.isLoading && filtered.isEmpty()) {
                item(key = "__loading__") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 18.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = colors.primary,
                        )
                        Text(
                            text = stringResource(R.string.subtitles_loading),
                            color = colors.onSurfaceVariant,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            }

            items(filtered, key = { it.code }) { lang ->
                FocusableRowSurface(
                    modifier = Modifier.fillMaxWidth(),
                    onClick = { onOpenLanguage(lang) },
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
                ) {
                    Text(
                        text = lang.flag,
                        fontSize = 20.sp,
                        modifier = Modifier.width(32.dp),
                    )
                    Text(
                        text = lang.name,
                        color = if (lang.hasSelected) colors.primary else colors.onSurface,
                        style = MaterialTheme.typography.bodyLarge.copy(
                            fontWeight = if (lang.hasSelected) FontWeight.SemiBold else FontWeight.Normal,
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (lang.hasSelected) {
                        Box(
                            modifier = Modifier
                                .padding(end = 10.dp)
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(colors.primary),
                        )
                    }
                    Text(
                        text = lang.count.toString(),
                        color = colors.onSurfaceVariant,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "›",
                        color = colors.onSurfaceVariant,
                        fontSize = 20.sp,
                    )
                }
            }

            item(key = "__local__") {
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    color = colors.outlineVariant,
                )
                FocusableRowSurface(
                    modifier = Modifier.fillMaxWidth(),
                    onClick = onLocalFile,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
                ) {
                    Text(
                        text = "\uD83D\uDCC2",
                        fontSize = 18.sp,
                        modifier = Modifier.width(32.dp),
                    )
                    Text(
                        text = stringResource(R.string.subtitles_local_file),
                        color = colors.onSurface,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

@Composable
private fun TracksPage(
    language: SubtitleLanguageUi,
    onSelectTrack: (SubtitleTrackUi) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    LazyColumn(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 2.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        items(language.tracks, key = { it.id }) { track ->
            FocusableRowSurface(
                modifier = Modifier.fillMaxWidth(),
                onClick = { onSelectTrack(track) },
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = track.title,
                            color = if (track.selected) colors.primary else colors.onSurface,
                            style = MaterialTheme.typography.bodyMedium.copy(
                                fontWeight = if (track.selected) FontWeight.SemiBold else FontWeight.Medium,
                            ),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        track.badge?.let { badge ->
                            val isSyncBadge = badge.contains("match", ignoreCase = true) || badge.contains("sync", ignoreCase = true)
                            Text(
                                text = badge,
                                color = if (isSyncBadge) colors.onPrimaryContainer else colors.onSecondaryContainer,
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(if (isSyncBadge) colors.primaryContainer else colors.secondaryContainer)
                                    .padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                    }
                    track.meta?.takeIf { it.isNotBlank() }?.let { meta ->
                        Text(
                            text = meta,
                            color = colors.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Spacer(Modifier.width(10.dp))
                when {
                    track.loading -> CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = colors.primary,
                    )
                    track.selected -> Text("✓", color = colors.primary, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                }
            }
        }
    }
}

@Composable
private fun CustomizePage(
    model: SubtitleSheetModel,
    onOpenAdvanced: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val sync = model.sync
    val style = model.style

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Sync Card (2-tap Heard audio / Saw caption + quick nudges)
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = colors.surfaceContainer,
            border = BorderStroke(1.dp, colors.outlineVariant),
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = stringResource(R.string.subtitles_sync_title),
                        color = colors.onSurface,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = formatOffset(sync.offsetMs),
                        color = if (sync.offsetMs == 0L) colors.onSurfaceVariant else colors.onPrimaryContainer,
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (sync.offsetMs == 0L) colors.surfaceContainerHighest else colors.primaryContainer)
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }

                Text(
                    text = sync.pendingPrompt ?: stringResource(R.string.subtitles_sync_hint),
                    color = if (sync.pendingPrompt != null) colors.primary else colors.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilledTonalButton(
                        modifier = Modifier.weight(1f),
                        onClick = sync.onHeardAudio,
                    ) {
                        Text(
                            text = stringResource(R.string.subtitles_heard_audio),
                            maxLines = 1,
                        )
                    }
                    FilledTonalButton(
                        modifier = Modifier.weight(1f),
                        onClick = sync.onSawCaption,
                    ) {
                        Text(
                            text = stringResource(R.string.subtitles_saw_caption),
                            maxLines = 1,
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    listOf(-500L to "-0.5s", -100L to "-0.1s").forEach { (delta, label) ->
                        OutlinedButton(
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 6.dp),
                            onClick = { sync.onNudgeMs(delta) },
                        ) {
                            Text(label, style = MaterialTheme.typography.labelSmall, maxLines = 1)
                        }
                    }
                    OutlinedButton(
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 6.dp),
                        onClick = sync.onResetOffset,
                    ) {
                        Text(stringResource(R.string.subtitles_reset), style = MaterialTheme.typography.labelSmall, maxLines = 1)
                    }
                    listOf(100L to "+0.1s", 500L to "+0.5s").forEach { (delta, label) ->
                        OutlinedButton(
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 6.dp),
                            onClick = { sync.onNudgeMs(delta) },
                        ) {
                            Text(label, style = MaterialTheme.typography.labelSmall, maxLines = 1)
                        }
                    }
                }
            }
        }

        // Appearance Card
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = colors.surfaceContainer,
            border = BorderStroke(1.dp, colors.outlineVariant),
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = stringResource(R.string.subtitles_appearance_title),
                    color = colors.onSurface,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                )

                StepperRow(
                    label = stringResource(R.string.subtitles_text_size),
                    value = "${style.textSizePercent}%",
                    onMinus = { style.onTextSizeStep(-1) },
                    onPlus = { style.onTextSizeStep(1) },
                )

                StepperRow(
                    label = stringResource(R.string.subtitles_position),
                    value = "${style.marginDp} dp",
                    onMinus = { style.onMarginStep(-1) },
                    onPlus = { style.onMarginStep(1) },
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    style.presetNames.forEachIndexed { index, name ->
                        FilterChip(
                            selected = index == style.presetIndex,
                            onClick = { style.onSelectPreset(index) },
                            label = { Text(name) },
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.subtitles_background),
                        color = colors.onSurface,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f),
                    )
                    Switch(
                        checked = style.backgroundEnabled,
                        onCheckedChange = { style.onToggleBackground() },
                    )
                }

                FilledTonalButton(
                    modifier = Modifier.fillMaxWidth(),
                    onClick = onOpenAdvanced,
                ) {
                    Text(text = stringResource(R.string.subtitles_more_style))
                }
            }
        }
    }
}

@Composable
private fun StepperRow(
    label: String,
    value: String,
    onMinus: () -> Unit,
    onPlus: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = label,
            color = colors.onSurface,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
        OutlinedButton(
            modifier = Modifier.width(48.dp).height(36.dp),
            contentPadding = PaddingValues(0.dp),
            onClick = onMinus,
        ) {
            Text("−", fontSize = 18.sp, fontWeight = FontWeight.Bold)
        }
        Text(
            text = value,
            color = colors.onSurface,
            style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.widthIn(min = 52.dp),
            maxLines = 1,
        )
        OutlinedButton(
            modifier = Modifier.width(48.dp).height(36.dp),
            contentPadding = PaddingValues(0.dp),
            onClick = onPlus,
        ) {
            Text("+", fontSize = 18.sp, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun FocusableRowSurface(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(12.dp),
    onClick: () -> Unit,
    contentPadding: PaddingValues,
    content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    var focused by remember { mutableStateOf(false) }
    Row(
        modifier = modifier
            .clip(shape)
            .background(if (focused) colors.secondaryContainer else Color.Transparent)
            .onFocusChanged { focused = it.isFocused }
            .clickable(onClick = onClick)
            .padding(contentPadding),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

private fun formatOffset(ms: Long): String {
    if (ms == 0L) return "0.0s"
    val sec = ms / 1000.0
    val sign = if (ms > 0) "+" else ""
    return String.format(Locale.ROOT, "%s%.2fs", sign, sec)
}
