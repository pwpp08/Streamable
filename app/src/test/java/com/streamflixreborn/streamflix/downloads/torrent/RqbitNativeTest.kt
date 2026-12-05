package com.streamflixreborn.streamflix.downloads.torrent

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RqbitNativeTest {
    @Test
    fun `file list keeps torrent indices`() {
        val files = RqbitNative.parseFiles("""{"ok":true,"files":[{"path":"Movie/sample.mkv","len":10},{"path":"Movie/Movie.mkv","len":5000}]}""")
        assertEquals(2, files.size)
        assertEquals(1, files[1].index)
        assertEquals("Movie/Movie.mkv", files[1].path)
        assertEquals(5000L, files[1].length)
    }

    @Test
    fun `stats read librqbit's json`() {
        val s = RqbitNative.parseStats(JSONObject("""
            {"state":"live","file_progress":[0,100],"error":null,"progress_bytes":100,"uploaded_bytes":0,
             "total_bytes":5000,"finished":false,
             "live":{"snapshot":{"peer_stats":{"live":7}},"download_speed":{"mbps":2.5,"human_readable":"2.5 MiB/s"}}}
        """.trimIndent()))
        assertEquals("live", s.state)
        assertEquals(100L, s.doneBytes)
        assertEquals(5000L, s.totalBytes)
        assertEquals(7, s.peers)
        assertEquals(2.5, s.mbps, 0.001)
        assertNull(s.error)
        assertTrue(!s.finished)
    }
}
