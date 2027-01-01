package app.obsi.core.data

import kotlinx.serialization.Serializable

/**
 * The full video a clip was cut from. A compilation of many people, or a short clip of one, is made of pieces
 * of longer videos; this is the longer video, and the second in it where the highlighted words are said.
 *
 * Found by [app.obsi.core.source.SourceMapper], which checks the words against the full video's own captions.
 * [status] is [CONFIRMED] (the words line up) or [LIKELY] (they nearly do: shown as "close match").
 * A highlight with no full video found has no origin (null), never one with an empty id.
 */
@Serializable
data class ClipOrigin(
    /** The full video's YouTube id. */
    val videoId: String,
    /** The second in the full video where the highlight starts. */
    val t: Double = 0.0,
    /** Share of the words that lined up, 0 to 1. */
    val confidence: Double = 0.0,
    /** [CONFIRMED] or [LIKELY]. */
    val status: String = CONFIRMED,
    /** The full video's title, for the note. "" when not known. */
    val title: String = "",
    /** Its channel. "" when not known. */
    val channel: String = "",
    /** The video the highlight was made in (the compilation), and its title, for the note's Via line. */
    val viaId: String = "",
    val viaTitle: String = "",
) {
    val confirmed: Boolean get() = status == CONFIRMED

    /** The full video at the second: https://youtu.be/ID?t=3734. */
    val url: String get() = "https://youtu.be/$videoId" + (if (t >= 1) "?t=${t.toLong()}" else "")

    companion object {
        const val CONFIRMED = "confirmed"
        const val LIKELY = "likely"
        const val NONE = "none"

        /** The video a highlight came from, at a second: https://youtu.be/ID?t=261. */
        fun link(videoId: String, t: Double): String = "https://youtu.be/$videoId" + (if (t >= 1) "?t=${t.toLong()}" else "")
    }
}

/**
 * What "Find full video" needs to know about one video: its title, channel, length, description and chapters, and
 * the videos YouTube itself links from it (a Short's related video, the description's cards). Given by the app
 * through [app.obsi.core.ObsiHost.videoFacts].
 */
data class VideoFacts(
    val id: String,
    val title: String = "",
    val channel: String = "",
    val description: String = "",
    val durationSec: Int = 0,
    val chapters: List<Chapter> = emptyList(),
    /** Videos YouTube links from this one, not its recommendations. */
    val linked: List<String> = emptyList(),
)
