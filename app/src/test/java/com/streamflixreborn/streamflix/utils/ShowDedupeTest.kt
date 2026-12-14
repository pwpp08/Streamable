package com.streamflixreborn.streamflix.utils

import com.streamflixreborn.streamflix.models.Movie
import org.junit.Assert.assertEquals
import org.junit.Test

class ShowDedupeTest {
    @Test
    fun aFilmListedTwiceShowsOnce() {
        val list = listOf(
            Movie(id = "1", title = "Hope", released = "2026-03-01"),
            Movie(id = "2", title = "Resident Evil", released = "2026-09-18"),
            Movie(id = "1", title = "Hope", released = "2026-03-01"),
            Movie(id = "9", title = "HOPE", released = "2026-05-02"),
            Movie(id = "3", title = "Hope", released = "1997-01-01"),
        )
        assertEquals(listOf("1", "2", "3"), ShowDedupe.distinct(list).map { it.id })
    }
}
