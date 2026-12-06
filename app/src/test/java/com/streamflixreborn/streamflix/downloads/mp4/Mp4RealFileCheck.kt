package com.streamflixreborn.streamflix.downloads.mp4

import com.streamflixreborn.streamflix.downloads.mkv.SubtitleEvent
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** Manual check on real files: MP4_IN=a.mp4,b.mp4 (env) writes a.muxed.mp4 next to each. Skipped otherwise. */
class Mp4RealFileCheck {
    @Test
    fun muxRealFiles() {
        val inputs = System.getenv("MP4_IN")?.split(',')?.filter { it.isNotBlank() }.orEmpty()
        assumeTrue(inputs.isNotEmpty())
        val events = (0 until 30).map { SubtitleEvent(it * 1_000L, it * 1_000L + 800, "Line $it") }
        inputs.forEach { path ->
            val input = File(path)
            val out = File(input.parentFile, input.nameWithoutExtension + ".muxed.mp4")
            runCatching { Mp4SubtitleMuxer.mux(input, out, events, language = "eng", name = "English") }
                .onSuccess { println("muxed ${input.name} -> ${out.length()} bytes") }
                .onFailure { println("refused ${input.name}: $it") }
        }
    }
}
