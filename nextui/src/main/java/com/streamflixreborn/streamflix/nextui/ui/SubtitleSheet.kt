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
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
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

private val SheetBg = Color(0xEB131814)
private val SheetBorder = Color.White.copy(alpha = 0.12f)
private val CardBg = Color.White.copy(alpha = 0.06f)
private val FocusBg = Color.White.copy(alpha = 0.16f)
private val AccentGreen = Color(0xFF95FF50)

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
                .background(Color.Black.copy(alpha = 0.45f))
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
                    shape = RoundedCornerShape(20.dp),
                    color = SheetBg,
                    border = BorderStroke(1.dp, SheetBorder),
                    tonalElevation = 0.dp,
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
                            color = Color.White.copy(alpha = 0.10f),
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
                                                color = Color.White.copy(alpha = 0.7f),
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

                // Bottom full-width rounded CLOSE button matching Cinejoy
                SheetButton(
                    modifier = Modifier.fillMaxWidth(),
                    height = 46.dp,
                    onClick = onDismiss,
                ) {
                    Text(
                        text = stringResource(R.string.subtitles_close),
                        color = Color.White,
                        style = MaterialTheme.typography.labelLarge.copy(
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = 1.sp,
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
                tint = Color.White,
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
            color = Color.White,
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (page != SubtitlePage.Customize) {
            FocusableRowSurface(
                shape = RoundedCornerShape(10.dp),
                onClick = onCustomize,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
            ) {
                Text(
                    text = stringResource(R.string.subtitles_customize),
                    color = Color.White.copy(alpha = 0.85f),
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
                textStyle = MaterialTheme.typography.bodyMedium.copy(color = Color.White),
                cursorBrush = SolidColor(AccentGreen),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 4.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(CardBg)
                    .border(1.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(12.dp))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                decorationBox = { inner ->
                    if (query.isEmpty()) {
                        Text(
                            text = stringResource(R.string.subtitles_search_hint),
                            color = Color.White.copy(alpha = 0.45f),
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
                        color = if (model.isOff) AccentGreen else Color.White,
                        style = MaterialTheme.typography.bodyLarge.copy(
                            fontWeight = if (model.isOff) FontWeight.SemiBold else FontWeight.Normal,
                        ),
                        modifier = Modifier.weight(1f),
                    )
                    if (model.isOff) {
                        Text("✓", color = AccentGreen, fontWeight = FontWeight.Bold, fontSize = 16.sp)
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
                            color = AccentGreen,
                        )
                        Text(
                            text = stringResource(R.string.subtitles_loading),
                            color = Color.White.copy(alpha = 0.72f),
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
                        color = if (lang.hasSelected) AccentGreen else Color.White,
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
                                .background(AccentGreen),
                        )
                    }
                    Text(
                        text = lang.count.toString(),
                        color = Color.White.copy(alpha = 0.72f),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "›",
                        color = Color.White.copy(alpha = 0.65f),
                        fontSize = 20.sp,
                    )
                }
            }

            item(key = "__local__") {
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    color = Color.White.copy(alpha = 0.08f),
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
                        color = Color.White.copy(alpha = 0.85f),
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
                            color = if (track.selected) AccentGreen else Color.White,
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
                                color = if (isSyncBadge) Color(0xFF0E1A08) else Color.White,
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(if (isSyncBadge) AccentGreen else Color.White.copy(alpha = 0.14f))
                                    .padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                    }
                    track.meta?.takeIf { it.isNotBlank() }?.let { meta ->
                        Text(
                            text = meta,
                            color = Color.White.copy(alpha = 0.6f),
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
                        color = AccentGreen,
                    )
                    track.selected -> Text("✓", color = AccentGreen, fontWeight = FontWeight.Bold, fontSize = 18.sp)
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
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(CardBg)
                .border(1.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(14.dp))
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = stringResource(R.string.subtitles_sync_title),
                    color = Color.White,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = formatOffset(sync.offsetMs),
                    color = if (sync.offsetMs == 0L) Color.White.copy(alpha = 0.8f) else AccentGreen,
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color.Black.copy(alpha = 0.35f))
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                )
            }

            Text(
                text = sync.pendingPrompt ?: stringResource(R.string.subtitles_sync_hint),
                color = if (sync.pendingPrompt != null) AccentGreen else Color.White.copy(alpha = 0.65f),
                style = MaterialTheme.typography.bodySmall,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SheetButton(
                    modifier = Modifier.weight(1f),
                    height = 40.dp,
                    onClick = sync.onHeardAudio,
                ) {
                    Text(
                        text = stringResource(R.string.subtitles_heard_audio),
                        color = Color.White,
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                    )
                }
                SheetButton(
                    modifier = Modifier.weight(1f),
                    height = 40.dp,
                    onClick = sync.onSawCaption,
                ) {
                    Text(
                        text = stringResource(R.string.subtitles_saw_caption),
                        color = Color.White,
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                val nudges = listOf(-500L to "-0.5s", -100L to "-0.1s")
                nudges.forEach { (delta, label) ->
                    SheetButton(modifier = Modifier.weight(1f), height = 36.dp, onClick = { sync.onNudgeMs(delta) }) {
                        Text(label, color = Color.White, style = MaterialTheme.typography.labelSmall)
                    }
                }
                SheetButton(modifier = Modifier.weight(1f), height = 36.dp, onClick = sync.onResetOffset) {
                    Text(stringResource(R.string.subtitles_reset), color = Color.White.copy(alpha = 0.85f), style = MaterialTheme.typography.labelSmall)
                }
                listOf(100L to "+0.1s", 500L to "+0.5s").forEach { (delta, label) ->
                    SheetButton(modifier = Modifier.weight(1f), height = 36.dp, onClick = { sync.onNudgeMs(delta) }) {
                        Text(label, color = Color.White, style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }

        // Appearance Card
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(CardBg)
                .border(1.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(14.dp))
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = stringResource(R.string.subtitles_appearance_title),
                color = Color.White,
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
                    val selected = index == style.presetIndex
                    SheetButton(
                        height = 36.dp,
                        containerColor = if (selected) AccentGreen.copy(alpha = 0.24f) else Color.White.copy(alpha = 0.08f),
                        borderColor = if (selected) AccentGreen else SheetBorder,
                        onClick = { style.onSelectPreset(index) },
                        contentPadding = PaddingValues(horizontal = 14.dp),
                    ) {
                        Text(
                            text = name,
                            color = if (selected) AccentGreen else Color.White,
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.subtitles_background),
                    color = Color.White.copy(alpha = 0.9f),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f),
                )
                Switch(
                    checked = style.backgroundEnabled,
                    onCheckedChange = { style.onToggleBackground() },
                )
            }

            SheetButton(
                modifier = Modifier.fillMaxWidth(),
                height = 38.dp,
                onClick = onOpenAdvanced,
            ) {
                Text(
                    text = stringResource(R.string.subtitles_more_style),
                    color = Color.White.copy(alpha = 0.9f),
                    style = MaterialTheme.typography.labelMedium,
                )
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
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = label,
            color = Color.White.copy(alpha = 0.9f),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
        SheetButton(modifier = Modifier.width(44.dp), height = 34.dp, onClick = onMinus) {
            Text("−", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
        }
        Text(
            text = value,
            color = Color.White,
            style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.widthIn(min = 54.dp),
            maxLines = 1,
        )
        SheetButton(modifier = Modifier.width(44.dp), height = 34.dp, onClick = onPlus) {
            Text("+", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun FocusableRowSurface(
    modifier: Modifier = Modifier,
    shape: androidx.compose.ui.graphics.Shape = RoundedCornerShape(12.dp),
    onClick: () -> Unit,
    contentPadding: PaddingValues,
    content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    Row(
        modifier = modifier
            .clip(shape)
            .background(if (focused) FocusBg else Color.Transparent)
            .onFocusChanged { focused = it.isFocused }
            .clickable(onClick = onClick)
            .padding(contentPadding),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

@Composable
private fun SheetButton(
    modifier: Modifier = Modifier,
    height: androidx.compose.ui.unit.Dp = 42.dp,
    containerColor: Color = SheetBg,
    borderColor: Color = SheetBorder,
    contentPadding: PaddingValues = PaddingValues(horizontal = 12.dp),
    onClick: () -> Unit,
    content: @Composable () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    Box(
        modifier = modifier
            .height(height)
            .clip(RoundedCornerShape(14.dp))
            .background(if (focused) Color.White.copy(alpha = 0.22f) else containerColor)
            .border(
                width = if (focused) 1.5.dp else 1.dp,
                color = if (focused) AccentGreen else borderColor,
                shape = RoundedCornerShape(14.dp),
            )
            .onFocusChanged { focused = it.isFocused }
            .clickable(onClick = onClick)
            .padding(contentPadding),
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}

private fun formatOffset(ms: Long): String {
    if (ms == 0L) return "0.0s"
    val sec = ms / 1000.0
    val sign = if (ms > 0) "+" else ""
    return String.format(Locale.ROOT, "%s%.2fs", sign, sec)
}
