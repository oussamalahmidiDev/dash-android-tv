package tv.afterglow

internal val SearchKinds = listOf(Kind.MOVIE, Kind.SERIES, Kind.LIVE)

internal fun shouldShowSearchFilterTabs(query: String, hasResults: Boolean): Boolean =
    query.isNotBlank() && hasResults
