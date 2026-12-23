package app.obsi.core.export

import java.util.Locale

/**
 * Caption files from timed lines: SubRip (`.srt`, every player and editor reads it) and WebVTT (`.vtt`, browsers
 * and most players). Pure Kotlin, tested on the computer.
 *
 * ```
 * val lines = transcript.map { Captions.Line(it.start, it.end, it.text) }
 * val srt = Captions.srt(lines)
 * val clipVtt = Captions.vtt(Captions.clip(lines, from = 60.0, to = 90.0))
 * ```
 */
object Captions {
    /** One caption: shown from [start] to [end], in seconds. [end] at or before [start] is fixed by [tidy]. */
    data class Line(val start: Double, val end: Double, val text: String)

    /** How long the last caption stays, in seconds, when its end is missing or before its start. */
    const val LAST_SHOW = 2.0

    /** The longest a caption stays when the next one is far away and its own end is missing. */
    const val MAX_SHOW = 7.0

    /**
     * Lines made safe to write: blank ones dropped, sorted by start, a missing or backwards end set to the next
     * line's start (at most [MAX_SHOW] on; [LAST_SHOW] for the last line), and an end that runs into the next line cut back
     * to it, so no two captions show at once. Text is trimmed and inner blank lines are removed (a blank line ends
     * a caption in both formats).
     */
    fun tidy(lines: List<Line>): List<Line> {
        val sorted = lines.asSequence()
            .map { it.copy(start = it.start.coerceAtLeast(0.0), text = clean(it.text)) }
            .filter { it.text.isNotEmpty() }
            .sortedBy { it.start }
            .toList()
        return sorted.mapIndexed { i, l ->
            val next = sorted.getOrNull(i + 1)?.start
            var end = l.end
            // No end of its own: show it until the next line starts, within MAX_SHOW; the last line gets 2 seconds.
            if (end <= l.start) end = if (next != null && next > l.start) minOf(next, l.start + MAX_SHOW) else l.start + LAST_SHOW
            if (next != null && next > l.start && end > next) end = next
            l.copy(end = end)
        }
    }

    private fun clean(text: String) = text.replace("\r\n", "\n").replace('\r', '\n')
        .lines().map { it.trim() }.filter { it.isNotEmpty() }.joinToString("\n")
        // "-->" inside the words would read as a timing line.
        .replace("-->", "->")

    /** A SubRip file: numbered cues, `00:01:02,345 --> 00:01:04,000`, a blank line between. */
    fun srt(lines: List<Line>): String = buildString {
        tidy(lines).forEachIndexed { i, l ->
            append(i + 1).append('\n')
            append(time(l.start, ',')).append(" --> ").append(time(l.end, ',')).append('\n')
            append(l.text).append("\n\n")
        }
    }

    /**
     * A WebVTT file: the `WEBVTT` header (with [title] after it when given), then cues timed
     * `00:01:02.345 --> 00:01:04.000`. `<`, `>` and `&` in the words are escaped, as the format asks.
     */
    fun vtt(lines: List<Line>, title: String? = null): String = buildString {
        append("WEBVTT")
        if (!title.isNullOrBlank()) append(" - ").append(title.replace('\n', ' ').replace("-->", "->"))
        append("\n\n")
        tidy(lines).forEach { l ->
            append(time(l.start, '.')).append(" --> ").append(time(l.end, '.')).append('\n')
            append(l.text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")).append("\n\n")
        }
    }

    /**
     * Only the lines that show between [from] and [to] (seconds), moved so the clip starts at 0: captions for a
     * clip saved as its own video or audio. A line cut by an edge keeps the part inside.
     */
    fun clip(lines: List<Line>, from: Double, to: Double): List<Line> {
        if (to <= from) return emptyList()
        return tidy(lines).filter { it.end > from && it.start < to }.map {
            Line((it.start - from).coerceAtLeast(0.0), (minOf(it.end, to) - from), it.text)
        }
    }

    /** `HH:MM:SS,mmm` (SubRip, [sep] ',') or `HH:MM:SS.mmm` (WebVTT, [sep] '.'). */
    fun time(seconds: Double, sep: Char): String {
        val ms = Math.round(seconds.coerceAtLeast(0.0) * 1000)
        val h = ms / 3_600_000
        val m = (ms / 60_000) % 60
        val s = (ms / 1000) % 60
        val milli = ms % 1000
        return String.format(Locale.US, "%02d:%02d:%02d%c%03d", h, m, s, sep, milli)
    }
}
