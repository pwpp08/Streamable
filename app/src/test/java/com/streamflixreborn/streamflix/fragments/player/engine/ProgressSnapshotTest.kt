package com.streamflixreborn.streamflix.fragments.player.engine

import androidx.media3.common.C
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProgressSnapshotTest {

    @Test
    fun aStreamStillLoadingIsNeitherStartedNorFinished() {
        val switching = ProgressSaver.Snapshot(positionMs = 1_800_000, durationMs = C.TIME_UNSET)
        assertFalse(switching.hasFinished)
        assertFalse(switching.hasStarted)
    }

    @Test
    fun theStartOfANewStreamIsNotFinished() {
        assertFalse(ProgressSaver.Snapshot(positionMs = 0, durationMs = C.TIME_UNSET).hasFinished)
    }

    @Test
    fun ninetyPercentStillCountsAsFinished() {
        assertTrue(ProgressSaver.Snapshot(positionMs = 2_457_000, durationMs = 2_700_000).hasFinished)
        assertFalse(ProgressSaver.Snapshot(positionMs = 2_403_000, durationMs = 2_700_000).hasFinished)
    }

    @Test
    fun aShortNoticeVideoIsNeverProgress() {
        // PenguPlay's "no proper streams" clip stands in for a missing episode.
        val notice = ProgressSaver.Snapshot(positionMs = 19_000, durationMs = 20_000)
        assertTrue(notice.isNotice)
        assertFalse(notice.hasStarted)
        assertFalse(notice.hasFinished)
        assertFalse(notice.hasReallyFinished)
        assertFalse(ProgressSaver.Snapshot(positionMs = 0, durationMs = 2_700_000).isNotice)
    }
}
