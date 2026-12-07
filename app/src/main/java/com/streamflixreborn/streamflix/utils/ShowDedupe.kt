package com.streamflixreborn.streamflix.utils

import com.streamflixreborn.streamflix.models.Movie
import com.streamflixreborn.streamflix.models.TvShow

/**
 * One card per title in the paged grids. Pages from TMDb overlap now and then, and TMDb itself sometimes
 * lists a film twice under two ids: a card is dropped when its id, or its title and year, was already shown.
 */
object ShowDedupe {
    fun <T> distinct(items: List<T>): List<T> {
        val seen = HashSet<String>()
        return items.filter { item ->
            val keys = keysOf(item) ?: return@filter true
            if (keys.any { it in seen }) false else { seen += keys; true }
        }
    }

    private fun keysOf(item: Any?): List<String>? = when (item) {
        is Movie -> listOfNotNull("m:${item.id}", item.released?.format("yyyy")?.let { "m:${norm(item.title)}:$it" })
        is TvShow -> listOfNotNull("t:${item.id}", item.released?.format("yyyy")?.let { "t:${norm(item.title)}:$it" })
        else -> null
    }

    private fun norm(title: String) = title.lowercase().filter { it.isLetterOrDigit() }
}
