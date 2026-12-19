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
) {
    /** Sure enough to be shown and written as fact. */
    val certain: Boolean get() = sure >= SURE

    /** The original video's address, at the second, or "". */
    val videoUrl: String get() = if (videoId.isBlank()) "" else "https://www.youtube.com/watch?v=$videoId" + (if (at >= 1) "&t=${at.toLong()}s" else "")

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
