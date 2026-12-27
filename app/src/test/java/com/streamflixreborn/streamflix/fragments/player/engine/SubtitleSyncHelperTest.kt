package com.streamflixreborn.streamflix.fragments.player.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SubtitleSyncHelperTest {

    @Test
    fun `heard audio then saw caption computes negative delay when captions are late`() {
        val sync = SubtitleSyncHelper()
        val first = sync.onHeardAudio(10_000L)
        assertTrue(first is SubtitleSyncHelper.Result.Waiting)
        val second = sync.onSawCaption(11_500L) as SubtitleSyncHelper.Result.Applied
        assertEquals(-1_500L, second.newOffsetMs)
        assertEquals(-1_500L, second.deltaMs)
        assertEquals(-1_500L, sync.currentOffsetMs)
    }

    @Test
    fun `saw caption then heard audio computes positive delay when captions are early`() {
        val sync = SubtitleSyncHelper()
        val first = sync.onSawCaption(20_000L)
        assertTrue(first is SubtitleSyncHelper.Result.Waiting)
        val second = sync.onHeardAudio(22_000L) as SubtitleSyncHelper.Result.Applied
        assertEquals(2_000L, second.newOffsetMs)
        assertEquals(2_000L, second.deltaMs)
    }

    @Test
    fun `nudge, reset, and clamp work within 60 second bounds`() {
        val sync = SubtitleSyncHelper()
        assertEquals(500L, sync.nudge(500L))
        assertEquals(400L, sync.nudge(-100L))
        assertEquals(SubtitleSyncHelper.MAX_OFFSET_MS, sync.nudge(90_000L))
        assertEquals(SubtitleSyncHelper.MIN_OFFSET_MS, sync.nudge(-200_000L))
        assertEquals(0L, sync.reset())
    }
}
