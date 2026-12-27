package com.streamflixreborn.streamflix.torrent

import org.junit.Assert.assertEquals
import org.junit.Test

class StremioSubtitlesTest {

    @Test
    fun `buildUrl omits extra segment when no params present`() {
        assertEquals(
            "https://opensubtitles-v3.strem.io/subtitles/movie/tt1234567.json",
            StremioSubtitles.buildUrl("https://opensubtitles-v3.strem.io", "movie/tt1234567"),
        )
    }

    @Test
    fun `buildUrl appends encoded videoHash, videoSize, and filename`() {
        assertEquals(
            "https://opensubtitles-v3.strem.io/subtitles/movie/tt1234567/videoHash=abc123&videoSize=9999&filename=My%20Movie.mkv.json",
            StremioSubtitles.buildUrl(
                base = "https://opensubtitles-v3.strem.io",
                path = "movie/tt1234567",
                videoHash = "abc123",
                videoSize = 9999L,
                filename = "My Movie.mkv",
            ),
        )
    }

    @Test
    fun `parseItems extracts id, lang, url, optional filename, and matchedBy`() {
        val json = """
            {
              "subtitles": [
                {"id": "42", "lang": "eng", "url": "https://subs/42.srt", "filename": "Film.2025.BluRay.srt", "matchedBy": "moviehash"},
                {"id": "99", "lang": "hun", "url": "https://subs/99.vtt"}
              ]
            }
        """.trimIndent()
        val items = StremioSubtitles.parseItems(json)
        assertEquals(2, items.size)
        assertEquals("42", items[0].id)
        assertEquals("eng", items[0].lang)
        assertEquals("Film.2025.BluRay.srt", items[0].releaseName)
        assertEquals(true, items[0].hashMatched)
        assertEquals("99", items[1].id)
        assertEquals(null, items[1].releaseName)
        assertEquals(false, items[1].hashMatched)
    }
}
