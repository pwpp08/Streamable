package com.streamflixreborn.streamflix.sync

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContinueWatchingRemovalTest {
    private fun state(updated: Long, engaged: Long? = null, favoritedAt: Long? = null) = RemoteMediaState(
        userId = "u", provider = "p", mediaType = "movie", mediaId = "m",
        isFavorite = favoritedAt != null, favoritedAtMillis = favoritedAt,
        lastEngagementAtMillis = engaged, playbackPositionMillis = engaged?.let { 1000L },
        clientUpdatedAtMillis = updated,
    )

    @Test
    fun `removal of an old favourite beats older cloud progress`() {
        val removal = state(updated = 3_000, favoritedAt = 100)
        val cloud = state(updated = 2_000, engaged = 2_000, favoritedAt = 100)
        assertTrue(CloudSyncManager.pendingStateWins(removal, cloud))
    }

    @Test
    fun `progress made after the removal still wins`() {
        val removal = state(updated = 3_000, favoritedAt = 100)
        val cloud = state(updated = 4_000, engaged = 4_000, favoritedAt = 100)
        assertFalse(CloudSyncManager.pendingStateWins(removal, cloud))
    }
}
