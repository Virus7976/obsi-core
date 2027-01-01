package app.obsi.core.data

import kotlinx.serialization.Serializable

/**
 * Where a quote really comes from: the person who said it, or the show, film, book or song it is from.
 * A motivational mix or a song can hold many people's words; this names the one who first said these.
 *
 * Found by [app.obsi.core.source.SourceFinder]. [sure] is 0 to 100. Under [SURE] it is only a guess: the
 * app shows it as "Maybe: …" and never writes it into your notes as fact.
 */
@Serializable
data class QuoteSource(
    /** "The Simpsons", "Steve Jobs", "Fight Club". */
    val name: String,
    /** One of [Kinds]: person, show, film, book, song, speech. Empty when not known. */
    val kind: String = "",
    val sure: Int = 0,
    /** How it was found: "wikiquote", "youtube", "words" (named in the text), "ai" or "you". */
    val from: String = "",
    /** The original video, when one was found where these words are said. */
    val videoId: String = "",
    /** The second in [videoId] where the words are said. -1 when not known. */
    val at: Double = -1.0,
    /** The original video's title. */
    val videoTitle: String = "",
    /** The Wikiquote page the quote is on. */
    val wikiquote: String = "",
    /** The film or show on TMDB, when the words were found in its subtitles. 0 when not. */
    val tmdbId: Int = 0,
    /** True when [tmdbId] is a TV show, not a film. */
    val tv: Boolean = false,
    val year: Int = 0,
    /** The episode of a show the words are in: season and number. 0 for a film or when not known. */
    val season: Int = 0,
    val episode: Int = 0,
    val episodeName: String = "",
    /** The second in the film or episode where the words are said. -1 when not known. */
    val sceneAt: Double = -1.0,
    /** The lines said just before and after, from the subtitles, for context. */
    val around: List<String> = emptyList(),
) {
    /** Sure enough to be shown and written as fact. */
    val certain: Boolean get() = sure >= SURE

    /** The original video's address, at the second, or "". */
    val videoUrl: String get() = if (videoId.isBlank()) "" else "https://www.youtube.com/watch?v=$videoId" + (if (at >= 1) "&t=${at.toLong()}s" else "")

    /** How it reads under a highlight: "— Rocky IV · 1:02", "— Invincible · S4 E7 · 31:12", "Maybe: Steve Jobs". */
    val label: String get() {
        val place = if (onScreen) screenPlace else if (videoId.isNotBlank() && at >= 0) app.obsi.core.link.Sources.time(at) else ""
        return (if (certain) "\u2014 " else "Maybe: ") + name + (if (place.isNotEmpty()) " · $place" else "")
    }

    /** A film or show, found in its subtitles or named by Wikiquote: it can open in Reel. */
    val screenWork: Boolean get() = onScreen || kind == "film" || kind == "show"

    /** True when the words were found in a film's or show's own subtitles. */
    val onScreen: Boolean get() = tmdbId > 0

    /** Where in the film or show: "S4 E7 · 31:12", "1:02:14" for a film, or "". */
    val screenPlace: String get() {
        if (!onScreen) return ""
        val ep = if (season > 0 && episode > 0) "S$season E$episode" else ""
        val t = if (sceneAt >= 0) app.obsi.core.link.Sources.time(sceneAt) else ""
        return listOf(ep, t).filter { it.isNotEmpty() }.joinToString(" · ")
    }

    companion object {
        const val SURE = 70
        val Kinds = listOf("person", "show", "film", "book", "song", "speech")
    }
}

/** One YouTube video found by a search, for checking whether a quote is said in it. */
data class VideoHit(
    val id: String,
    val title: String,
    val channel: String,
    /** How many times it was watched, or -1 when not known. */
    val views: Long = -1,
    /** When it went up, in milliseconds, or 0 when not known. */
    val publishedMs: Long = 0L,
    val durationSec: Int = 0,
)
