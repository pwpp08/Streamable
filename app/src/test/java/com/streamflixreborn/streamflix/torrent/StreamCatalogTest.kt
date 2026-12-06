package com.streamflixreborn.streamflix.torrent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamCatalogTest {

    private fun torrent(hash: String, release: String, height: Int, seeders: Int, info: String = "") = AddonStream(
        torrent = TorrentStream(hash, null, release, null, seeders, 5L shl 30, "", "", height, emptyList(), info),
    )

    private fun web(url: String, height: Int, label: String) =
        AddonStream(direct = AddonStream.Direct(url, height, label, emptyMap()))

    @Test
    fun filterRoundTripsThroughJson() {
        val f = StreamFilter(
            resolutions = setOf(2160, 1080), sources = setOf("WEB-DL"), codecs = setOf("x265"), languages = setOf("EN", "HU"),
            hdrOnly = true, showTorrents = false, minSeeders = 20, maxSizeGb = 10.0, sort = StreamSort.SIZE,
        )
        assertEquals(f, StreamFilter.fromJson(f.toJson()))
        assertEquals(StreamFilter(), StreamFilter.fromJson("not json"))
        assertEquals(StreamFilter(), StreamFilter.fromJson(null))
    }

    @Test
    fun readsLanguagesFromNamesAndFlags() {
        val flags = "\uD83C\uDDEC\uD83C\uDDE7 / \uD83C\uDDED\uD83C\uDDFA"
        assertEquals(listOf("EN", "HU"), StreamCatalog.languagesOf(flags))
        assertEquals(listOf("EN", "HI"), StreamCatalog.languagesOf("English, Hindi"))
    }

    @Test
    fun buildsOneListFromWebLinksAndTorrents() {
        val offers = listOf(
            StremioAddons.Offer("PenguPlay", listOf(web("https://a/x.m3u8", 2160, "PenguPlay 4K | Source: Cinejoy Sirius | Audio: English, Hindi | 9.5 GB"))),
            StremioAddons.Offer("Torrentio", listOf(
                torrent("a".repeat(40), "Movie.2020.2160p.WEB-DL.x265.HDR.Atmos", 2160, 80),
                torrent("b".repeat(40), "Movie.2020.1080p.BluRay.x264", 1080, 300),
            )),
            StremioAddons.Offer("MediaFusion", listOf(torrent("a".repeat(40), "Movie.2020.2160p.WEB-DL.x265.HDR.Atmos", 2160, 200))),
        )
        val all = StreamCatalog.build(offers, torrentsAllowed = true)
        // The same torrent from two addons shows once, with the better seeder count.
        assertEquals(3, all.size)
        assertEquals(200, all.first { it.id.startsWith("torrent:" + "a".repeat(40)) }.seeders)
        val penguin = all.first { !it.torrent }
        assertEquals(2160, penguin.resolution)
        assertEquals(listOf("EN", "HI"), penguin.languages)
        assertEquals("Cinejoy Sirius", penguin.host)
        assertTrue(penguin.sizeBytes > 9L shl 30)

        val noTorrents = StreamCatalog.build(offers, torrentsAllowed = false)
        assertEquals(1, noTorrents.size)
    }

    @Test
    fun filtersAndSorts() {
        val offers = listOf(
            StremioAddons.Offer("Torrentio", listOf(
                torrent("a".repeat(40), "Movie.2160p.WEB-DL.x265.HDR", 2160, 80),
                torrent("b".repeat(40), "Movie.1080p.BluRay.x264", 1080, 300),
                torrent("c".repeat(40), "Movie.720p.HDTV.x264", 720, 10),
            )),
        )
        val all = StreamCatalog.build(offers, true)
        assertEquals(listOf(2160, 1080, 720), StreamCatalog.sort(all, StreamSort.QUALITY).map { it.resolution })
        assertEquals(listOf(1080), StreamCatalog.filter(all, StreamFilter(resolutions = setOf(1080))).map { it.resolution })
        assertEquals(listOf(2160), StreamCatalog.filter(all, StreamFilter(hdrOnly = true)).map { it.resolution })
        assertEquals(2, StreamCatalog.filter(all, StreamFilter(minSeeders = 50)).size)
        assertTrue(StreamCatalog.filter(all, StreamFilter(showTorrents = false)).isEmpty())
    }

    @Test
    fun readsSubtitleAnswers() {
        val json = """{"subtitles":[{"id":"1","url":"https://s/1.srt","lang":"eng"},{"id":"2","url":"ftp://x","lang":"hun"},{"url":"https://s/3.srt"}]}"""
        assertEquals(listOf("eng" to "https://s/1.srt", "und" to "https://s/3.srt"), StremioSubtitles.parse(json))
        assertTrue(StremioSubtitles.parse("garbage").isEmpty())
    }

    @Test
    fun readsMagnetLinksAndBingeGroups() {
        val json = """{"streams":[
            {"name":"A","title":"Movie.2020.1080p.WEB-DL","url":"magnet:?xt=urn:btih:${"c".repeat(40)}&dn=x","behaviorHints":{"bingeGroup":"a-1080"}},
            {"name":"B 1080p","url":"https://h/x.mp4","behaviorHints":{"bingeGroup":"b-web"}}
        ]}"""
        val parsed = AddonStreamParser.parse(json)
        assertEquals("c".repeat(40), parsed[0].torrent?.infoHash)
        assertEquals("a-1080", parsed[0].torrent?.group)
        assertEquals("b-web", parsed[1].direct?.group)
    }

    @Test
    fun tidyKeepsTheBestFewPerAddonAndQuality() {
        val offers = listOf(
            StremioAddons.Offer("PenguPlay", listOf(
                web("https://a/1.m3u8", 1080, "PenguPlay 1080p | Source: Arctic | Audio: English"),
                web("https://a/2.m3u8", 1080, "PenguPlay 1080p | Source: Arctic | Audio: English"),
                web("https://a/3.m3u8", 1080, "PenguPlay 1080p | Source: Arctic | Audio: English"),
                web("https://b/1.m3u8", 1080, "PenguPlay 1080p | Source: Polar | Audio: English"),
                web("https://c/1.m3u8", 1080, "PenguPlay 1080p | Source: Cinejoy Sirius | Audio: English"),
            )),
            StremioAddons.Offer("PlavioHD", listOf(
                web("https://p/ru.mkv", 1080, "MovieBox 1080p | Audio: Russian"),
                web("https://p/en.mkv", 1080, "MovieBox 1080p | Audio: English, French"),
            )),
            StremioAddons.Offer("Torrentio", (1..5).map { n ->
                torrent(n.toString().repeat(40), "Show.S01E01.1080p.WEB-DL.x264", 1080, n * 10)
            }),
        )
        val tidy = StreamCatalog.tidy(StreamCatalog.build(offers, torrentsAllowed = true), listOf("en", "hu"))
        val pengu = tidy.filter { it.addon == "PenguPlay" }
        assertEquals("two hosts, Cinejoy Sirius first", 2, pengu.size)
        assertTrue(pengu.any { it.host == "Cinejoy Sirius" })
        assertEquals(listOf("https://p/en.mkv"), tidy.filter { it.addon == "PlavioHD" }.map { it.server.src })
        assertEquals("best two torrents by seeders", listOf(50, 40), tidy.filter { it.torrent }.mapNotNull { it.seeders }.sortedDescending())
        // A language the viewer picked in the filters is kept.
        val russian = StreamCatalog.tidy(StreamCatalog.build(offers, true), listOf("en"), keepAllLanguages = true)
        assertTrue(russian.any { it.server.src == "https://p/ru.mkv" })
    }
}
