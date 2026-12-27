package com.streamflixreborn.streamflix.fragments.player.engine

import java.util.Locale

/** Maps ISO-639-1 language codes to flag emojis and readable English display names. */
object LanguageFlags {

    private val FLAGS = mapOf(
        "af" to "\uD83C\uDDFF\uD83C\uDDE6", // ZA
        "am" to "\uD83C\uDDEA\uD83C\uDDF9", // ET
        "ar" to "\uD83C\uDDF8\uD83C\uDDE6", // SA
        "az" to "\uD83C\uDDE6\uD83C\uDDFF", // AZ
        "be" to "\uD83C\uDDE7\uD83C\uDDFE", // BY
        "bg" to "\uD83C\uDDE7\uD83C\uDDEC", // BG
        "bn" to "\uD83C\uDDE7\uD83C\uDDE9", // BD
        "bs" to "\uD83C\uDDE7\uD83C\uDDE6", // BA
        "ca" to "\uD83C\uDDEA\uD83C\uDDF8", // ES
        "cs" to "\uD83C\uDDE8\uD83C\uDDFF", // CZ
        "cy" to "\uD83C\uDDEC\uD83C\uDDE7", // GB
        "da" to "\uD83C\uDDE9\uD83C\uDDF0", // DK
        "de" to "\uD83C\uDDE9\uD83C\uDDEA", // DE
        "el" to "\uD83C\uDDEC\uD83C\uDDF7", // GR
        "en" to "\uD83C\uDDFA\uD83C\uDDF8", // US
        "eo" to "\uD83C\uDF10",             // globe
        "es" to "\uD83C\uDDEA\uD83C\uDDF8", // ES
        "et" to "\uD83C\uDDEA\uD83C\uDDEA", // EE
        "eu" to "\uD83C\uDDEA\uD83C\uDDF8", // ES
        "fa" to "\uD83C\uDDEE\uD83C\uDDF7", // IR
        "fi" to "\uD83C\uDDEB\uD83C\uDDEE", // FI
        "fr" to "\uD83C\uDDEB\uD83C\uDDF7", // FR
        "ga" to "\uD83C\uDDEE\uD83C\uDDEA", // IE
        "gl" to "\uD83C\uDDEA\uD83C\uDDF8", // ES
        "gu" to "\uD83C\uDDEE\uD83C\uDDF3", // IN
        "he" to "\uD83C\uDDEE\uD83C\uDDF1", // IL
        "hi" to "\uD83C\uDDEE\uD83C\uDDF3", // IN
        "hr" to "\uD83C\uDDED\uD83C\uDDF7", // HR
        "hu" to "\uD83C\uDDED\uD83C\uDDFA", // HU
        "hy" to "\uD83C\uDDE6\uD83C\uDDF2", // AM
        "id" to "\uD83C\uDDEE\uD83C\uDDE9", // ID
        "is" to "\uD83C\uDDEE\uD83C\uDDF8", // IS
        "it" to "\uD83C\uDDEE\uD83C\uDDF9", // IT
        "ja" to "\uD83C\uDDEF\uD83C\uDDF5", // JP
        "ka" to "\uD83C\uDDEC\uD83C\uDDEA", // GE
        "kk" to "\uD83C\uDDF0\uD83C\uDDFF", // KZ
        "km" to "\uD83C\uDDF0\uD83C\uDDED", // KH
        "kn" to "\uD83C\uDDEE\uD83C\uDDF3", // IN
        "ko" to "\uD83C\uDDF0\uD83C\uDDF7", // KR
        "ku" to "\uD83C\uDDEE\uD83C\uDDF6", // IQ
        "lt" to "\uD83C\uDDF1\uD83C\uDDF9", // LT
        "lv" to "\uD83C\uDDF1\uD83C\uDDFB", // LV
        "mk" to "\uD83C\uDDF2\uD83C\uDDF0", // MK
        "ml" to "\uD83C\uDDEE\uD83C\uDDF3", // IN
        "mn" to "\uD83C\uDDF2\uD83C\uDDF3", // MN
        "mr" to "\uD83C\uDDEE\uD83C\uDDF3", // IN
        "ms" to "\uD83C\uDDF2\uD83C\uDDFE", // MY
        "mt" to "\uD83C\uDDF2\uD83C\uDDF9", // MT
        "my" to "\uD83C\uDDF2\uD83C\uDDF2", // MM
        "nb" to "\uD83C\uDDF3\uD83C\uDDF4", // NO
        "ne" to "\uD83C\uDDF3\uD83C\uDDF5", // NP
        "nl" to "\uD83C\uDDF3\uD83C\uDDF1", // NL
        "nn" to "\uD83C\uDDF3\uD83C\uDDF4", // NO
        "no" to "\uD83C\uDDF3\uD83C\uDDF4", // NO
        "pa" to "\uD83C\uDDEE\uD83C\uDDF3", // IN
        "pl" to "\uD83C\uDDF5\uD83C\uDDF1", // PL
        "pt" to "\uD83C\uDDF5\uD83C\uDDF9", // PT
        "ro" to "\uD83C\uDDF7\uD83C\uDDF4", // RO
        "ru" to "\uD83C\uDDF7\uD83C\uDDFA", // RU
        "si" to "\uD83C\uDDF1\uD83C\uDDF0", // LK
        "sk" to "\uD83C\uDDF8\uD83C\uDDF0", // SK
        "sl" to "\uD83C\uDDF8\uD83C\uDDEE", // SI
        "sq" to "\uD83C\uDDE6\uD83C\uDDF1", // AL
        "sr" to "\uD83C\uDDF7\uD83C\uDDF8", // RS
        "sv" to "\uD83C\uDDF8\uD83C\uDDEA", // SE
        "sw" to "\uD83C\uDDF0\uD83C\uDDEA", // KE
        "ta" to "\uD83C\uDDEE\uD83C\uDDF3", // IN
        "te" to "\uD83C\uDDEE\uD83C\uDDF3", // IN
        "th" to "\uD83C\uDDF9\uD83C\uDDED", // TH
        "tl" to "\uD83C\uDDF5\uD83C\uDDED", // PH
        "tr" to "\uD83C\uDDF9\uD83C\uDDF7", // TR
        "uk" to "\uD83C\uDDFA\uD83C\uDDE6", // UA
        "ur" to "\uD83C\uDDF5\uD83C\uDDF0", // PK
        "uz" to "\uD83C\uDDFA\uD83C\uDDFF", // UZ
        "vi" to "\uD83C\uDDFB\uD83C\uDDF3", // VN
        "zh" to "\uD83C\uDDE8\uD83C\uDDF3", // CN
    )

    private const val GLOBE = "\uD83C\uDF10"

    fun flagFor(iso1: String?): String {
        val code = iso1?.trim()?.lowercase(Locale.ROOT)?.substringBefore('-')?.substringBefore('_') ?: return GLOBE
        return FLAGS[code] ?: GLOBE
    }

    fun displayName(iso1: String?, fallback: String? = null): String {
        val code = iso1?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.length == 2 && it != "un" }
        if (code != null) {
            val name = runCatching { Locale(code).getDisplayLanguage(Locale.ENGLISH) }.getOrNull()
            if (!name.isNullOrBlank() && !name.equals(code, ignoreCase = true)) {
                return name.replaceFirstChar { it.titlecase(Locale.ENGLISH) }
            }
        }
        return fallback?.trim()?.takeIf { it.isNotEmpty() }?.replaceFirstChar { it.titlecase(Locale.ENGLISH) } ?: "Unknown"
    }
}
