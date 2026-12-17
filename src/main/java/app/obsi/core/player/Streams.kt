package app.obsi.core.player

import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultHttpDataSource
import kotlinx.coroutines.flow.Flow

/**
 * One playable copy of a video or lesson. [via] says where it came from ("saved" for a copy on the phone),
 * for the error text and the logs.
 */
data class Streams(
    val audioUrl: String,
    val videoUrl: String?,
    val via: String,
    /** A picture with no sound. It plays together with [audioUrl]. */
    val pictureUrl: String? = null,
    /** Sent with every request, for a login. */
    val headers: Map<String, String> = emptyMap(),
) {
    val hasPicture: Boolean get() = videoUrl != null || pictureUrl != null
}

/**
 * What differs between the apps: how an id becomes something to play. ObsiTube asks YouTube,
 * ObsiLearn asks the course's source. The player itself is the same.
 */
interface StreamSource {
    /** Where [id] plays from, best first. The next one is only used when the one before fails. */
    fun candidates(id: String): Flow<Streams>

    /** A copy on the phone that needs no lookup, or null. Played first; the others are asked only if it fails. */
    fun local(id: String): Streams? = null

    /** [s] played well. Keep it, so the next start is quick. */
    fun remember(id: String, s: Streams) {}

    /**
     * Reads the bytes of [url]. [s] is the stream it belongs to, for its headers. Both are null for the
     * player's own default reader.
     */
    fun dataSource(url: String?, s: Streams?): DataSource.Factory

    /** True when a refused link (a 4xx answer) stays refused, so the player moves on at once. */
    val refusalIsFinal: Boolean get() = false

    /** Said when no source at all was found. */
    val noSourceText: String get() = "Nothing would play this. Check your connection, then try again."

    /** Said when every source failed while playing. [why] is the player's own code name. */
    fun allFailedText(why: String): String = "It would not play ($why). Try again."
}

/** A network reader with the player's usual time limits. */
fun playerHttp(userAgent: String? = null, headers: Map<String, String> = emptyMap()): DefaultHttpDataSource.Factory =
    DefaultHttpDataSource.Factory()
        .setAllowCrossProtocolRedirects(true)
        .setConnectTimeoutMs(15_000)
        .setReadTimeoutMs(20_000)
        .setUserAgent(userAgent)
        .setDefaultRequestProperties(headers)
