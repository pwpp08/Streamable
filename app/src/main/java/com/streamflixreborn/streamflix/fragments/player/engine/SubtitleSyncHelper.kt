package com.streamflixreborn.streamflix.fragments.player.engine

/**
 * Cinejoy-style two-tap subtitle sync state machine.
 *
 * Positive offset delays captions (shows them later); negative offset advances captions (shows them earlier).
 * - Tap "Heard audio" when a line is spoken, then "Saw caption" when its text appears ->
 *   delta = heardAtMs - sawAtMs (negative when captions arrived too late, positive when too early).
 * - Works in either tap order.
 */
class SubtitleSyncHelper(
    private var offsetMs: Long = 0L,
) {
    private var heardAtMs: Long? = null
    private var sawAtMs: Long? = null

    val currentOffsetMs: Long get() = offsetMs

    sealed interface Result {
        data class Waiting(val prompt: String) : Result
        data class Applied(val newOffsetMs: Long, val deltaMs: Long) : Result
    }

    fun onHeardAudio(positionMs: Long): Result {
        val saw = sawAtMs
        return if (saw != null) {
            applyDelta(positionMs - saw)
        } else {
            heardAtMs = positionMs
            Result.Waiting("Now tap “Saw caption” when the subtitle appears")
        }
    }

    fun onSawCaption(positionMs: Long): Result {
        val heard = heardAtMs
        return if (heard != null) {
            applyDelta(heard - positionMs)
        } else {
            sawAtMs = positionMs
            Result.Waiting("Now tap “Heard audio” when that line is spoken")
        }
    }

    fun nudge(deltaMs: Long): Long {
        heardAtMs = null
        sawAtMs = null
        offsetMs = (offsetMs + deltaMs).coerceIn(MIN_OFFSET_MS, MAX_OFFSET_MS)
        return offsetMs
    }

    fun reset(): Long {
        heardAtMs = null
        sawAtMs = null
        offsetMs = 0L
        return offsetMs
    }

    fun setOffset(newOffsetMs: Long) {
        offsetMs = newOffsetMs.coerceIn(MIN_OFFSET_MS, MAX_OFFSET_MS)
    }

    fun clearPending() {
        heardAtMs = null
        sawAtMs = null
    }

    private fun applyDelta(deltaMs: Long): Result {
        heardAtMs = null
        sawAtMs = null
        val clamped = (offsetMs + deltaMs).coerceIn(MIN_OFFSET_MS, MAX_OFFSET_MS)
        val appliedDelta = clamped - offsetMs
        offsetMs = clamped
        return Result.Applied(newOffsetMs = clamped, deltaMs = appliedDelta)
    }

    companion object {
        const val MIN_OFFSET_MS = -60_000L
        const val MAX_OFFSET_MS = 60_000L
    }
}
