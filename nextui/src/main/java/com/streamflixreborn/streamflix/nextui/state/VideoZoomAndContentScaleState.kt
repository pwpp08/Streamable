package com.streamflixreborn.streamflix.nextui.state

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.Constraints
import androidx.media3.common.C
import androidx.media3.common.Player
import com.streamflixreborn.streamflix.nextui.model.VideoContentScale
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.Spring
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun rememberVideoZoomAndContentScaleState(
    player: Player,
    initialContentScale: VideoContentScale,
    enableZoomGesture: Boolean,
    enablePanGesture: Boolean,
    onContentScaleChanged: (VideoContentScale) -> Unit = {},
    fillZoomOverride: () -> Float? = { null },
): VideoZoomAndContentScaleState {
    val coroutineScope = rememberCoroutineScope()
    return remember(player, enableZoomGesture, enablePanGesture) {
        VideoZoomAndContentScaleState(
            player = player,
            initialContentScale = initialContentScale,
            enableZoomGesture = enableZoomGesture,
            enablePanGesture = enablePanGesture,
            onContentScaleChanged = onContentScaleChanged,
            coroutineScope = coroutineScope,
            fillZoomOverride = fillZoomOverride,
        )
    }
}

/**
 * Content scale (fit / stretch / crop) plus pinch zoom and pan. The host applies the values to its
 * video view; nothing is written back to the media item.
 */
@Stable
class VideoZoomAndContentScaleState(
    private val player: Player,
    initialContentScale: VideoContentScale,
    private val enableZoomGesture: Boolean = true,
    private val enablePanGesture: Boolean = true,
    private val onContentScaleChanged: (VideoContentScale) -> Unit,
    private val coroutineScope: CoroutineScope,
    private val fillZoomOverride: () -> Float? = { null },
) {
    companion object {
        /** Never smaller than the picture fitted to the screen. */
        private const val MIN_ZOOM = 1f
        /** How far a pinch may pull past "fill" before it springs back. */
        private const val OVERSHOOT = 1.15f
        /** A pinch past this share of the way to "fill" snaps to fill; less snaps back to the original. */
        private const val SNAP_SHARE = 0.25f
        private const val CONTENT_SCALE_INDICATOR_DURATION_MS = 1000L
        private val CYCLE = listOf(
            VideoContentScale.AUTO,
            VideoContentScale.BEST_FIT,
            VideoContentScale.CROP,
            VideoContentScale.STRETCH,
        )
    }

    var videoContentScale: VideoContentScale by mutableStateOf(initialContentScale)
        private set

    var zoom: Float by mutableFloatStateOf(1f)
        private set

    var offset: Offset by mutableStateOf(Offset.Zero)
        private set

    var isZooming: Boolean by mutableStateOf(false)
        private set

    var showContentScaleIndicator: Boolean by mutableStateOf(false)
        private set

    /** After a pinch: true when the picture snapped to fill the screen, false back to the original; null shows nothing. */
    var zoomedToFill: Boolean? by mutableStateOf(null)
        private set

    private var snapJob: Job? = null
    private var zoomIndicatorJob: Job? = null

    /**
     * The zoom at which the fitted picture fills the screen (YouTube's "Zoomed to fill"): 1 when the
     * picture already fills it, or is cropped or stretched.
     */
    private fun fillZoom(constraints: Constraints): Float {
        if (videoContentScale != VideoContentScale.AUTO && videoContentScale != VideoContentScale.BEST_FIT) return 1f
        fillZoomOverride()?.let { return it.coerceAtLeast(1f) }
        val size = player.videoSize
        val videoW = size.width * (if (size.pixelWidthHeightRatio > 0f) size.pixelWidthHeightRatio else 1f)
        val videoH = size.height.toFloat()
        val viewW = constraints.maxWidth.toFloat()
        val viewH = constraints.maxHeight.toFloat()
        if (videoW <= 0f || videoH <= 0f || viewW <= 0f || viewH <= 0f) return 1f
        val fit = min(viewW / videoW, viewH / videoH)
        val fill = max(viewW / videoW, viewH / videoH)
        return (fill / fit).coerceAtLeast(1f)
    }

    private var lastConstraints: Constraints? = null

    private var showContentScaleJob: Job? = null

    fun onVideoContentScaleChanged(newContentScale: VideoContentScale) {
        snapJob?.cancel()
        videoContentScale = newContentScale
        zoom = 1f
        offset = Offset.Zero
        onContentScaleChanged(newContentScale)
        showContentScaleJob?.cancel()
        showContentScaleIndicator = true
        showContentScaleJob = coroutineScope.launch {
            delay(CONTENT_SCALE_INDICATOR_DURATION_MS)
            showContentScaleIndicator = false
        }
    }

    fun switchToNextVideoContentScale() {
        val index = CYCLE.indexOf(videoContentScale)
        onVideoContentScaleChanged(CYCLE[(index + 1) % CYCLE.size])
    }

    /**
     * Pinch, YouTube-style: the picture follows the fingers between its original size and a little past
     * "fill", and on release snaps to one of the two. Never smaller than the original; no panning.
     */
    fun onZoomPanGesture(constraints: Constraints, panChange: Offset, zoomChange: Float) {
        if (player.duration == C.TIME_UNSET) return
        if (!enableZoomGesture) return
        lastConstraints = constraints
        snapJob?.cancel()
        isZooming = true
        val fill = fillZoom(constraints)
        zoom = (zoom * zoomChange).coerceIn(MIN_ZOOM, max(MIN_ZOOM, fill * OVERSHOOT))
        offset = Offset.Zero
    }

    fun onZoomPanGestureEnd() {
        if (!isZooming) return
        isZooming = false
        val constraints = lastConstraints ?: return
        val fill = fillZoom(constraints)
        val toFill = fill > 1.01f && zoom >= 1f + (fill - 1f) * SNAP_SHARE
        val target = if (toFill) fill else 1f
        val from = zoom
        snapJob = coroutineScope.launch {
            animate(from, target, animationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow)) { value, _ ->
                zoom = value
            }
        }
        if (fill > 1.01f) {
            zoomedToFill = toFill
            zoomIndicatorJob?.cancel()
            zoomIndicatorJob = coroutineScope.launch {
                delay(CONTENT_SCALE_INDICATOR_DURATION_MS)
                zoomedToFill = null
            }
        }
    }
}
