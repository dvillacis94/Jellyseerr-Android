package com.nesoi.seerr.android.push

/** What a tapped push notification opens, from the relay's data keys. */
sealed interface PushDestination {
    data class Movie(val id: Int) : PushDestination
    data class Series(val id: Int) : PushDestination
    data class Issue(val id: Int) : PushDestination

    companion object {
        /** [value] reads one of the notification's data keys, as a string. */
        fun from(value: (String) -> String?): PushDestination? {
            value("issueId")?.toIntOrNull()?.let { return Issue(it) }
            val tmdbId = value("tmdbId")?.toIntOrNull() ?: return null
            return when (value("mediaType")) {
                "movie" -> Movie(tmdbId)
                "tv" -> Series(tmdbId)
                else -> null
            }
        }
    }
}
