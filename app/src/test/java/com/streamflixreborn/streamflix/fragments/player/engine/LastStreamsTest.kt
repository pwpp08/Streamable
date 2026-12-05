package com.streamflixreborn.streamflix.fragments.player.engine

import com.streamflixreborn.streamflix.models.Video
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LastStreamsTest {
    @Test
    fun `addon stream keeps its link and headers`() {
        val server = Video.Server(id = "addon:abc", name = "PenguPlay 1080p", src = "https://x/y.m3u8")
        val video = Video(source = "https://x/y.m3u8", headers = mapOf("Referer" to "https://r/"), type = "application/x-mpegURL")
        val back = LastStreams.fromJson(LastStreams.toJson(server, video))!!
        assertEquals(server.id, back.id)
        assertEquals(server.name, back.name)
        assertEquals(video.source, back.video?.source)
        assertEquals(video.headers, back.video?.headers)
        assertEquals(video.type, back.video?.type)
    }

    @Test
    fun `torrent stream is saved by its spec only`() {
        val server = Video.Server(id = "torrent:hash:2", name = "Torrentio 4K", src = "magnet:?xt=urn:btih:hash")
        val back = LastStreams.fromJson(LastStreams.toJson(server, Video(source = "http://127.0.0.1/stream")))!!
        assertEquals(server.src, back.src)
        assertNull(back.video)
    }
}
