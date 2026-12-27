package com.streamflixreborn.streamflix.nextui.state

import androidx.annotation.OptIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import com.streamflixreborn.streamflix.nextui.extensions.formatted
import com.streamflixreborn.streamflix.nextui.extensions.setIsScrubbingModeEnabled
import kotlin.math.abs
import kotlin.time.Duration.Companion.milliseconds

@UnstableApi
@Composable
fun rememberSeekGestureState(
    player: Player,
    sensitivity: Float = 0.5f,
    enableSeekGesture: Boolean,
): SeekGestureState {
    val seekGestureState = remember(
        player,
        sensitivity,
        enableSeekGesture,
    ) {
        SeekGestureState(
            player = player,
            sensitivity = sensitivity,
            enableSeekGesture = enableSeekGesture,
        )
    }
    DisposableEffect(key1 = seekGestureState) { onDispose { seekGestureState.onSeekEnd() } }
    return seekGestureState
}

@Stable
class SeekGestureState(
    private val player: Player,
    private val enableSeekGesture: Boolean = true,
    private val sensitivity: Float = 0.5f,
) {
    var isSeeking: Boolean by mutableStateOf(value = false)
        private set

    var seekStartPosition: Long? by mutableStateOf(value = null)
        private set

    var seekAmount: Long? by mutableStateOf(value = null)
        private set

    /** Live preview position shown on the seekbar and timestamp while scrubbing before release. */
    var scrubPositionMs: Long? by mutableStateOf(value = null)
        private set

    private var seekStartX = 0f

    fun onSeek(value: Long) {
        val duration = player.duration
        if (duration <= 0 || player.currentPosition < 0 || !player.isCurrentMediaItemSeekable) {
            reset()
            return
        }
        if (!isSeeking) {
            isSeeking = true
            seekStartPosition = player.currentPosition
        }

        val position = value.coerceIn(
            minimumValue = 0L,
            maximumValue = duration,
        )
        scrubPositionMs = position
        seekAmount = position - (seekStartPosition ?: position)
    }

    fun onSeekEnd() {
        commitAndReset()
    }

    fun onDragStart(offset: Offset) {
        if (!enableSeekGesture) return
        if (player.currentPosition < 0) return
        if (player.duration <= 0) return
        if (!player.isCurrentMediaItemSeekable) return

        isSeeking = true
        seekStartX = offset.x
        seekStartPosition = player.currentPosition
        scrubPositionMs = player.currentPosition
    }

    @OptIn(UnstableApi::class)
    fun onDrag(change: PointerInputChange, dragAmount: Float) {
        val startPos = seekStartPosition ?: return
        val duration = player.duration
        if (duration <= 0 || player.currentPosition < 0) {
            reset()
            return
        }
        if (!player.isCurrentMediaItemSeekable) return
        if (change.isConsumed) return

        val newPosition = startPos + ((change.position.x - seekStartX) * (sensitivity * 100)).toLong()
        val position = newPosition.coerceIn(
            minimumValue = 0L,
            maximumValue = duration,
        )
        scrubPositionMs = position
        seekAmount = position - startPos
    }

    fun onDragEnd() {
        commitAndReset()
    }

    private fun commitAndReset() {
        val target = scrubPositionMs
        if (isSeeking && target != null && player.isCurrentMediaItemSeekable) {
            player.seekTo(target)
        }
        reset()
    }

    private fun reset() {
        isSeeking = false
        seekStartPosition = null
        seekAmount = null
        scrubPositionMs = null
        seekStartX = 0f
    }
}

val SeekGestureState.seekAmountFormatted: String
    get() {
        val seekAmount = seekAmount ?: return ""
        val sign = if (seekAmount < 0) "-" else "+"
        return sign + abs(n = seekAmount).milliseconds.formatted()
    }

val SeekGestureState.seekToPositionFormated: String
    get() {
        val position = seekStartPosition ?: return ""
        val seekAmount = seekAmount ?: return ""
        return (position + seekAmount).milliseconds.formatted()
    }
