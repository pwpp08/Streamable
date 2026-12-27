package com.streamflixreborn.streamflix.nextui.ui.controls

import androidx.annotation.OptIn
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.media3.common.util.UnstableApi

@OptIn(
    ExperimentalMaterial3Api::class,
    UnstableApi::class,
)
@Composable
internal fun PlayerSeekbar(
    modifier: Modifier = Modifier,
    position: Float,
    bufferedPosition: Float = 0f,
    duration: Float,
    onSeek: (Float) -> Unit,
    onSeekFinished: () -> Unit,
) {
    val currentOnSeekFinished by rememberUpdatedState(newValue = onSeekFinished)
    var isScrubbing by remember { mutableStateOf(value = false) }
    val onValueChange: (Float) -> Unit = { value ->
        isScrubbing = true
        onSeek(value)
    }
    val onValueChangeFinished = {
        if (isScrubbing) {
            isScrubbing = false
            currentOnSeekFinished()
        }
    }
    DisposableEffect(key1 = Unit) {
        // Controls can disappear before a pointer/key release reaches the slider.
        onDispose { onValueChangeFinished() }
    }
    var isFocused by remember { mutableStateOf(value = false) }
    val focusManager = LocalFocusManager.current
    // The slider would also step its value on Up/Down; here those keys only move focus.
    val focusModifier = modifier
        .fillMaxWidth()
        .onPreviewKeyEvent { event ->
            val direction = when (event.key) {
                Key.DirectionUp -> FocusDirection.Up
                Key.DirectionDown -> FocusDirection.Down
                else -> return@onPreviewKeyEvent false
            }
            if (event.type == KeyEventType.KeyDown) focusManager.moveFocus(direction)
            true
        }
        .onFocusChanged {
            if (isFocused && !it.isFocused) onValueChangeFinished()
            isFocused = it.isFocused
        }
    CompositionLocalProvider(value = LocalLayoutDirection provides LayoutDirection.Ltr) {
        SimpleSlider(
            modifier = focusModifier,
            isFocused = isFocused || isScrubbing,
            value = position,
            bufferedValue = bufferedPosition,
            valueRange = 0f..(duration.takeIf { it > 0 } ?: 0f),
            onValueChange = onValueChange,
            onValueChangeFinished = onValueChangeFinished,
        )
    }
}

@kotlin.OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SimpleSlider(
    modifier: Modifier = Modifier,
    value: Float,
    bufferedValue: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit,
    isFocused: Boolean = false,
) {
    val trackHeight by animateDpAsState(
        targetValue = if (isFocused) 10.dp else 6.dp,
        label = "trackHeight",
    )
    val thumbSize by animateDpAsState(
        targetValue = if (isFocused) 20.dp else 14.dp,
        label = "thumbSize",
    )
    val activeColor = MaterialTheme.colorScheme.primary
    Slider(
        value = value.coerceIn(valueRange.start, valueRange.endInclusive.coerceAtLeast(valueRange.start)),
        valueRange = valueRange,
        onValueChange = onValueChange,
        onValueChangeFinished = onValueChangeFinished,
        modifier = modifier.height(36.dp),
        thumb = {
            Box(
                modifier = Modifier
                    .size(thumbSize)
                    .shadow(elevation = if (isFocused) 4.dp else 1.dp, shape = CircleShape)
                    .clip(CircleShape)
                    .background(activeColor),
            )
        },
        track = {
            val total = valueRange.endInclusive
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(trackHeight)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.22f)),
            ) {
                if (total > 0f && bufferedValue > 0f) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(fraction = (bufferedValue / total).coerceIn(0f, 1f))
                            .height(trackHeight)
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.38f)),
                    )
                }
                if (total > 0f) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(fraction = (value / total).coerceIn(0f, 1f))
                            .height(trackHeight)
                            .clip(CircleShape)
                            .background(activeColor),
                    )
                }
            }
        },
    )
}
