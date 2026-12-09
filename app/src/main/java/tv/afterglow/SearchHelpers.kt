package tv.afterglow

internal val SearchKinds = listOf(Kind.MOVIE, Kind.SERIES, Kind.LIVE)

internal val AppleTvAlphaGridRows: List<List<String>> = listOf(
    listOf("a", "b", "c", "d", "e", "f"),
    listOf("g", "h", "i", "j", "k", "l"),
    listOf("m", "n", "o", "p", "q", "r"),
    listOf("s", "t", "u", "v", "w", "x"),
    listOf("y", "z", "1", "2", "3", "4"),
    listOf("5", "6", "7", "8", "9", "0")
)

internal val AppleTvSymbolGridRows: List<List<String>> = listOf(
    listOf("-", "'", ":", "&", ".", ","),
    listOf("!", "?", "(", ")", "/", "+"),
    listOf("\"", "@", "#", "$", "%", "*"),
    listOf("é", "è", "ê", "à", "ç", "ñ")
)

internal fun shouldShowSearchFilterTabs(query: String, hasResults: Boolean): Boolean =
    query.isNotBlank() && hasResults

internal fun appendSearchKey(current: String, key: String): String {
    if (key == " " && (current.isEmpty() || current.endsWith(' '))) return current
    return current + key
}

internal fun backspaceSearchQuery(current: String): String =
    if (current.isEmpty()) "" else current.dropLast(1)
