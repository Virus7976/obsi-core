package app.obsi.core.movie

/** Your year in films, from the shelf: counted here so the screen only shows it. */
object MovieStats {
    data class Year(
        val films: Int,
        val viewings: Int,
        val minutes: Int,
        val rated: Int,
        val average: Double,
        val loved: Int,
        val quotes: Int,
        /** Viewings in each month, January first. */
        val months: List<Int>,
        val genres: List<Pair<String, Int>>,
        val rewatched: List<Pair<String, Int>>,
    )

    /** One viewing in the diary: the film and the day. */
    data class Entry(val item: MovieShelf.Item, val viewing: Viewing)

    /** Every viewing, newest first. Series are left out: an episode is not a viewing. */
    fun diary(shelf: List<MovieShelf.Item>): List<Entry> =
        shelf.filter { !it.isTv }.flatMap { i -> i.viewings.map { Entry(i, it) } }.sortedByDescending { it.viewing.date }

    /** The years you watched something in, newest first. */
    fun years(shelf: List<MovieShelf.Item>): List<Int> =
        diary(shelf).mapNotNull { it.viewing.date.take(4).toIntOrNull() }.distinct().sortedDescending()

    /** The numbers for [year]. A year of 0 means every year. */
    fun of(shelf: List<MovieShelf.Item>, year: Int): Year {
        val days = diary(shelf).filter { year == 0 || it.viewing.date.startsWith("$year-") }
        val films = days.map { it.item.key }.distinct()
        val byFilm = days.groupBy { it.item.key }
        val items = byFilm.values.map { it.first().item }
        val ratings = items.map { it.rating }.filter { it > 0 }
        val months = MutableList(12) { 0 }
        days.forEach { e -> e.viewing.date.substring(5, 7.coerceAtMost(e.viewing.date.length)).toIntOrNull()?.let { m -> if (m in 1..12) months[m - 1]++ } }
        val genres = items.flatMap { genresOf(it) }.groupingBy { it }.eachCount().entries
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key }).take(5).map { it.key to it.value }
        val rewatched = byFilm.filter { it.value.size > 1 }.map { it.value.first().item.title to it.value.size }
            .sortedWith(compareByDescending<Pair<String, Int>> { it.second }.thenBy { it.first }).take(5)
        val quotes = shelf.flatMap { it.movies }.filter { m -> year == 0 || day(m.startedAt).startsWith("$year-") }.sumOf { it.quotes.size }
        return Year(
            films = films.size, viewings = days.size, minutes = days.sumOf { it.item.runtime },
            rated = ratings.size, average = if (ratings.isEmpty()) 0.0 else ratings.average(),
            loved = items.count { it.liked }, quotes = quotes, months = months, genres = genres, rewatched = rewatched,
        )
    }

    private fun genresOf(i: MovieShelf.Item): List<String> =
        i.reel?.genres?.ifEmpty { null } ?: i.movies.firstNotNullOfOrNull { it.film }?.genres ?: i.found?.genres.orEmpty()

    private fun day(ms: Long): String = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date(ms))

    /** "41 h", "1 h 30 min", "45 min". */
    fun hours(minutes: Int): String = when {
        minutes <= 0 -> "0 min"
        minutes >= 600 -> "${minutes / 60} h"
        minutes >= 60 -> "${minutes / 60} h" + (minutes % 60).let { if (it > 0) " $it min" else "" }
        else -> "$minutes min"
    }

    /** The next episode after season [s] episode [e], given how many episodes each season has. Null at the end. */
    fun nextEpisode(s: Int, e: Int, counts: Map<Int, Int>): Pair<Int, Int>? {
        val inSeason = counts[s] ?: 0
        if (e < inSeason) return s to e + 1
        val later = counts.keys.filter { it > s && (counts[it] ?: 0) > 0 }.minOrNull() ?: return null
        return later to 1
    }

    /** "S02E05", "S2 E5", "2x05" and the like: season and episode. Null when it is not one of those. */
    fun parseEpisode(s: String): Pair<Int, Int>? {
        val m = Regex("""[Ss](\d{1,3})\s*[Ee](\d{1,4})""").find(s) ?: Regex("""\b(\d{1,2})x(\d{1,3})\b""").find(s) ?: return null
        return m.groupValues[1].toInt() to m.groupValues[2].toInt()
    }
}
