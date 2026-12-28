package com.streamflixreborn.streamflix.fragments.home

import com.streamflixreborn.streamflix.models.Category

/**
 * Keeps the tapped Home [Category] in memory across navigation to [CategoryMobileFragment]
 * so large lists never hit Intent/Bundle size limits.
 */
object CategoryPageCache {
    private val categories = LinkedHashMap<String, Category>()

    fun put(category: Category) {
        categories[category.name] = category
    }

    fun get(name: String): Category? = categories[name]
}
