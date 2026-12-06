package com.streamflixreborn.streamflix.fragments.player.engine

/**
 * Some addon links play a short "no proper streams" notice instead of the film or episode (PenguPlay
 * does this). Nothing a viewer opens from a title page is that short, so a stream this short is treated
 * as missing: it is not saved as progress, does not trigger "Up next", and the next stream plays.
 */
object NoticeVideo {
    const val MAX_MS = 120_000L

    fun isNotice(durationMs: Long): Boolean = durationMs in 1 until MAX_MS
}
