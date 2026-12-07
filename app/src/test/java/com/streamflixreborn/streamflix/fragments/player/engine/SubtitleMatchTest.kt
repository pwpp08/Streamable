package com.streamflixreborn.streamflix.fragments.player.engine

import com.streamflixreborn.streamflix.utils.OpenSubtitles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SubtitleMatchTest {

    @Test
    fun `hash adds the size and little endian words`() {
        val head = ByteArray(65_536)
        val tail = ByteArray(65_536)
        head[0] = 1
        tail[8] = 2
        assertEquals("%016x".format(1_000_000L + 3), SubtitleMatch.compute(head, tail, 1_000_000L))
    }

    @Test
    fun `release source, edition and group are read`() {
        assertEquals("bluray", SubtitleMatch.sourceOf("Inception.2010.1080p.BluRay.x264-SPARKS"))
        assertEquals("web", SubtitleMatch.sourceOf("Movie 2021 1080p WEB-DL DDP5.1"))
        assertEquals("extended", SubtitleMatch.editionOf("Movie.Extended.Cut.BluRay"))
        assertEquals("sparks", SubtitleMatch.groupOf("Inception.2010.1080p.BluRay.x264-SPARKS.mkv"))
        assertNull(SubtitleMatch.groupOf("Inception.2010.HIN-ENG.x265.AAC.mkv"))
    }

    @Test
    fun `subtitles for the same release and frame rate come first`() {
        val stream = SubtitleMatch.Stream("Inception.2010.1080p.BluRay.x264-SPARKS.mkv", 23.976f)
        val web = OpenSubtitles.Subtitle(subFileName = "Inception.2010.WEB-DL.srt", movieFPS = "23.976", subDownloadsCnt = "9000")
        val pal = OpenSubtitles.Subtitle(subFileName = "Inception.2010.DVDRip.srt", movieFPS = "30.000", subDownloadsCnt = "5000")
        val same = OpenSubtitles.Subtitle(subFileName = "Inception.2010.1080p.BluRay.x264-SPARKS.srt", movieFPS = "23.976", subDownloadsCnt = "10")
        val exact = OpenSubtitles.Subtitle(subFileName = "Inception.srt", matchedBy = "moviehash", subDownloadsCnt = "1")
        val ranked = SubtitleMatch.rank(listOf(web, pal, same, exact), stream)
        assertTrue(ranked[0].subFileName!!.startsWith(SubtitleMatch.EXACT_PREFIX))
        assertEquals(same.subFileName, ranked[1].subFileName)
        assertEquals(pal.subFileName, ranked.last().subFileName)
    }

    @Test
    fun `pal subtitles are stretched to the film speed`() {
        val ratio = SubtitleMatch.fpsRatio("25.000", 23.976f)!!
        assertEquals("00:41:42,502 --> 00:41:44,002", SubtitleMatch.rescaleSrt("00:40:00,000 --> 00:40:01,439", ratio))
        assertNull(SubtitleMatch.fpsRatio("23.976", 23.976f))
        assertNull(SubtitleMatch.fpsRatio("24.000", 23.976f))
        assertEquals("01:02:30,000", SubtitleMatch.rescaleSrt("01:00:00,000", 25.0 / 24.0))
    }
}
