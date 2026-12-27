package com.streamflixreborn.streamflix.fragments.player.engine

import com.streamflixreborn.streamflix.torrent.StremioSubtitles
import com.streamflixreborn.streamflix.utils.OpenSubtitles
import com.streamflixreborn.streamflix.utils.SubDL
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SubtitleCatalogTest {

    @Test
    fun `groups by language, adds flags, and puts spoken languages first`() {
        val groups = SubtitleCatalog.build(
            stremioTracks = listOf(
                StremioSubtitles.Track("s1", "arb", "ar", "https://s/ar.srt", "OpenSubtitles", "Arabic #1"),
                StremioSubtitles.Track("s2", "eng", "en", "https://s/en.srt", "OpenSubtitles", "English #1"),
                StremioSubtitles.Track("s3", "hun", "hu", "https://s/hu.srt", "OpenSubtitles", "Hungarian #1"),
            ),
            spokenLanguages = listOf("hu", "en"),
        )
        assertEquals(listOf("hu", "en", "ar"), groups.map { it.iso1 })
        assertEquals("\uD83C\uDDED\uD83C\uDDFA", groups[0].flag)
        assertEquals("\uD83C\uDDFA\uD83C\uDDF8", groups[1].flag)
        assertEquals("\uD83C\uDDF8\uD83C\uDDE6", groups[2].flag)
    }

    @Test
    fun `ranks embedded over exact match over hash match over release match over downloads`() {
        val stream = SubtitleMatch.Stream("Movie.2025.1080p.BluRay.x264-SPARKS.mkv", 23.976f)
        val embedded = SubtitleCatalog.EmbeddedTrack("emb:1", "en", "English", "English [Full]", 0, 0, false)
        val osLow = OpenSubtitles.Subtitle(
            idSubtitleFile = "1",
            iso639 = "en",
            languageName = "English",
            subFileName = "Movie.2025.WEB-DL.srt",
            subDownloadLink = "https://os/1",
            subDownloadsCnt = "100",
        )
        val osHigh = OpenSubtitles.Subtitle(
            idSubtitleFile = "2",
            iso639 = "en",
            languageName = "English",
            subFileName = "Movie.2025.WEB-DL.srt",
            subDownloadLink = "https://os/2",
            subDownloadsCnt = "5000",
        )
        val osExact = OpenSubtitles.Subtitle(
            idSubtitleFile = "3",
            iso639 = "en",
            languageName = "English",
            subFileName = "Movie.2025.BluRay-SPARKS.srt",
            subDownloadLink = "https://os/3",
            matchedBy = "moviehash",
            subDownloadsCnt = "10",
        )
        val stremioHash = StremioSubtitles.Track(
            id = "st:1",
            lang = "eng",
            iso1 = "en",
            url = "https://st/1.srt",
            addon = "OpenSubtitles",
            label = "English (OpenSubtitles)",
            hashMatched = true,
        )
        val subdlMatch = SubDL.Subtitle(
            releaseName = "Movie.2025.1080p.BluRay-SPARKS",
            lang = "EN",
            language = "English",
            url = "/dl/1.zip",
        )

        val groups = SubtitleCatalog.build(
            embedded = listOf(embedded),
            openSubtitles = listOf(osLow, osHigh, osExact),
            stremioTracks = listOf(stremioHash),
            subDlSubtitles = listOf(subdlMatch),
            stream = stream,
            spokenLanguages = listOf("en"),
        )
        assertEquals(1, groups.size)
        val entries = groups[0].entries
        assertTrue(entries[0] is SubtitleCatalog.Entry.Embedded)
        assertEquals("os:3", entries[1].id)
        assertEquals("st:1", entries[2].id)
        assertEquals("subdl:${"/dl/1.zip".hashCode()}", entries[3].id)
        assertEquals("os:2", entries[4].id)
        assertEquals("os:1", entries[5].id)
    }

    @Test
    fun `deduplicates identical subtitle urls`() {
        val groups = SubtitleCatalog.build(
            openSubtitles = listOf(
                OpenSubtitles.Subtitle(idSubtitleFile = "1", iso639 = "en", subFileName = "A.srt", subDownloadLink = "https://same/1.srt"),
            ),
            stremioTracks = listOf(
                StremioSubtitles.Track("s1", "eng", "en", "https://same/1.srt", "OpenSubtitles", "Dup"),
                StremioSubtitles.Track("s2", "eng", "en", "https://unique/2.srt", "OpenSubtitles", "Unique"),
            ),
        )
        assertEquals(2, groups.single().entries.size)
    }

    @Test
    fun `bestAutoPick skips embedded and picks top external track in spoken order`() {
        val groups = SubtitleCatalog.build(
            embedded = listOf(SubtitleCatalog.EmbeddedTrack("emb:1", "en", "English", "English", 0, 0, false)),
            stremioTracks = listOf(
                StremioSubtitles.Track("s1", "eng", "en", "https://s/en.srt", "OpenSubtitles", "English #1", hashMatched = true),
            ),
            spokenLanguages = listOf("hu", "en"),
        )
        assertEquals("s1", SubtitleCatalog.bestAutoPick(groups, listOf("hu", "en"))?.id)
    }

    @Test
    fun `unhashed stremio tracks omit hash badge and rank below opensubtitles release matches`() {
        val stream = SubtitleMatch.Stream("Movie.2025.1080p.BluRay.x264-SPARKS.mkv", 23.976f)
        val osExact = OpenSubtitles.Subtitle(
            idSubtitleFile = "os-exact",
            iso639 = "en",
            languageName = "English",
            subFileName = "Movie.2025.BluRay-SPARKS.srt",
            subDownloadLink = "https://os/exact",
            matchedBy = "moviehash",
        )
        val stremioHash = StremioSubtitles.Track(
            id = "st-hash",
            lang = "eng",
            iso1 = "en",
            url = "https://st/hash.srt",
            addon = "OpenSubtitles",
            label = "English (hash)",
            hashMatched = true,
            orderIndex = 5,
        )
        val osRelease = OpenSubtitles.Subtitle(
            idSubtitleFile = "os-rel",
            iso639 = "en",
            languageName = "English",
            subFileName = "Movie.2025.1080p.BluRay.srt",
            subDownloadLink = "https://os/rel",
            subDownloadsCnt = "50",
        )
        val stremioSecond = StremioSubtitles.Track(
            id = "st-unhashed-2",
            lang = "eng",
            iso1 = "en",
            url = "https://st/u2.srt",
            addon = "OpenSubtitles",
            label = "English #2",
            hashMatched = false,
            orderIndex = 2,
        )
        val stremioFirst = StremioSubtitles.Track(
            id = "st-unhashed-1",
            lang = "eng",
            iso1 = "en",
            url = "https://st/u1.srt",
            addon = "OpenSubtitles",
            label = "English #1",
            hashMatched = false,
            orderIndex = 1,
        )

        val entries = SubtitleCatalog.build(
            openSubtitles = listOf(osRelease, osExact),
            stremioTracks = listOf(stremioSecond, stremioHash, stremioFirst),
            stream = stream,
            spokenLanguages = listOf("en"),
        ).single().entries

        assertEquals(
            listOf("os:os-exact", "st-hash", "os:os-rel", "st-unhashed-1", "st-unhashed-2"),
            entries.map { it.id },
        )
        assertEquals("Exact match", entries[0].badge)
        assertEquals("Hash match", entries[1].badge)
        assertEquals(null, entries[3].badge)
        assertEquals(null, entries[4].badge)
    }
}

