package tv.afterglow

internal const val STARTER_IPTV = "https://iptv-org.github.io/iptv/index.m3u"
internal const val STARTER_TORRENTIO = "https://torrentio.strem.fun/providers=yts,1337x,rarbg,thepiratebay|sort=seeders/manifest.json"
internal const val FAVORITES_GROUP = "\u0000favorites"
internal val VideoKinds = listOf(Kind.SERIES, Kind.MOVIE)

internal fun continueCatalog(kind: Kind?) = "continue/${kind?.name ?: "all"}"

internal fun browseShelves(addons: List<Shelf>, local: List<Title>, disabledAddonKeys: Set<String> = emptySet()): List<Shelf> {
    val activeAddons = if (disabledAddonKeys.isEmpty()) addons else addons.filterNot { shelf ->
        disabledAddonKeys.any { shelf.id.startsWith("$it/") }
    }
    val groups = local.filter { it.kind in VideoKinds }.groupBy { it.kind to it.group }.map { (key, titles) ->
        val (kind, group) = key
        Shelf("iptv/$kind/${digest(group)}", group, kind, titles)
    }
    val catalogs = (activeAddons + groups).filter { it.titles.isNotEmpty() }
    val ranked = VideoKinds.mapNotNull { kind ->
        val titles = catalogs.asSequence().filter { it.kind == kind }.flatMap { it.titles.asSequence() }
            .distinctBy(Title::key).take(10).toList()
        if (titles.isEmpty()) null else {
            val singular = if (kind == Kind.SERIES) "TV Show" else "Movie"
            val name = if (titles.size == 1) "Top $singular" else "Top ${titles.size} ${singular}s"
            Shelf("ranked/$kind", name, kind, titles)
        }
    }
    return ranked + catalogs
}

internal fun extractBrowseCategories(shelves: List<Shelf>, limit: Int = 18): List<String> {
    val counts = linkedMapOf<String, Int>()
    val seen = hashSetOf<String>()
    for (shelf in shelves) {
        for (title in shelf.titles) {
            if (!seen.add(title.key)) continue
            for (genre in title.allGenres) {
                counts[genre] = (counts[genre] ?: 0) + 1
            }
        }
    }
    return counts.entries
        .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
        .take(limit)
        .map { it.key }
}

internal fun filterTitlesByCategory(shelves: List<Shelf>, category: String): List<Title> =
    shelves.asSequence()
        .flatMap { it.titles.asSequence() }
        .distinctBy(Title::key)
        .filter { title -> title.allGenres.any { it.equals(category, ignoreCase = true) } }
        .toList()

internal fun featuredTitles(shelves: List<Shelf>, kind: Kind?): List<Title> {
    val cinemetaPrefix = "${cinemetaDefault.key}/"
    val ordered = shelves.sortedByDescending { it.id.startsWith(cinemetaPrefix) }
    fun titles(type: Kind) = ordered.asSequence().filter { it.kind == type }.flatMap { it.titles.asSequence() }
        .filter { it.backdrop.isNotBlank() || it.poster.isNotBlank() }.distinctBy(Title::key).take(8).toList()
    if (kind != null) return titles(kind)
    val movies = titles(Kind.MOVIE)
    val shows = titles(Kind.SERIES)
    return (0 until maxOf(movies.size, shows.size)).flatMap { index ->
        listOfNotNull(movies.getOrNull(index), shows.getOrNull(index))
    }.take(8)
}

internal data class FavoriteAction(val isFavorite: Boolean, val toggle: () -> Unit) {
    val label get() = if (isFavorite) "Remove from favorites" else "Add to favorites"
}

internal fun resumeCaption(resume: Resume): String {
    if (resume.title.kind == Kind.LIVE) return "Live TV"
    val episode = resume.episode
    val episodeLabel = if (episode?.season != null && episode.number != null) "S${episode.season}, E${episode.number}"
    else episode?.name
    val total = resume.duration?.takeIf { it > 0 }
    val minutes = ((total?.let { (it - resume.position).coerceAtLeast(0) } ?: resume.position) / 60_000)
    val time = when {
        minutes < 1 -> "Just started"
        minutes < 60 -> "${minutes}m"
        else -> "${minutes / 60}h ${minutes % 60}m"
    }
    return listOfNotNull(episodeLabel, time).joinToString("  ·  ")
}

internal fun seasonLabel(season: Int?) = when (season) {
    null -> "Other episodes"
    0 -> "Specials"
    else -> "Season $season"
}
