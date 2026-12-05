package com.streamflixreborn.streamflix.downloads.mkv

import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** Manual check on real files: MUX_IN=a.mkv,b.mkv (env) writes a.muxed.mkv next to each. Skipped otherwise. */
class MkvRealFileCheck {
    @Test
    fun muxRealFiles() {
        val inputs = System.getenv("MUX_IN")?.split(',')?.filter { it.isNotBlank() }.orEmpty()
        assumeTrue(inputs.isNotEmpty())
        val events = (0 until 30).map { SubtitleEvent(it * 1_000L, it * 1_000L + 800, "Line $it") }
        inputs.forEach { path ->
            val input = File(path)
            val out = File(input.parentFile, input.nameWithoutExtension + ".muxed.mkv")
            MkvSubtitleMuxer.mux(input, out, events, language = "eng", name = "English")
            println("muxed ${input.name} -> ${out.length()} bytes")
        }
    }
}
