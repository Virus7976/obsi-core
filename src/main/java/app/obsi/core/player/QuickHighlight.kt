package app.obsi.core.player

import app.obsi.core.data.Chapter
import app.obsi.core.data.Highlight
import app.obsi.core.data.Highlights
import app.obsi.core.data.TranscriptDoc
import app.obsi.core.ui.LockScreenHost

/**
 * Highlights the sentence being spoken right now, without opening the app.
 * Used by the Highlight button on the media notification and the lock screen.
 */
object QuickHighlight {
    /** What a built transcript was made from. Any change means it is built again. */
    private data class Key(val id: String, val stamp: Long, val chapters: List<Chapter>, val lineLength: Int, val timestamps: Boolean)

    /** The last transcript built, so a tap on Highlight does not read and lay out the whole file again. */
    @Volatile private var cached: Pair<Key, TranscriptDoc>? = null

    /** The transcript laid out for [id], from the cache when nothing changed. Null when there is none. */
    private fun docFor(host: LockScreenHost, id: String, chapters: List<Chapter>): TranscriptDoc? {
        val s = host.settings.value
        val key = Key(id, host.transcriptStamp(id), chapters, s.lineLength, s.showTimestamps)
        if (key.stamp >= 0) cached?.let { (k, d) -> if (k == key) return d }
        val cues = host.cues(id) ?: return null
        val doc = TranscriptDoc.build(cues, chapters, key.lineLength, key.timestamps)
        if (key.stamp >= 0) cached = key to doc
        return doc
    }

    /** Builds the transcript of [id] ahead of time. Call it off the main thread. */
    fun warm(host: LockScreenHost, id: String) {
        val item = host.item(id) ?: return
        runCatching { docFor(host, id, item.chapters) }
    }

    /** Returns a short message for the user. */
    fun run(host: LockScreenHost): String {
        val ps = host.playingNow
        val id = ps.itemId ?: return "Nothing is playing."
        val item = host.item(id) ?: return "This is not in your library."
        val s = host.settings.value
        val doc = docFor(host, id, item.chapters)
        if (doc == null) {
            // No captions, for example a song. Keep the moment, so a note can be added to it later.
            val t = ps.positionSec
            val mark = Highlight(java.util.UUID.randomUUID().toString(), t, t, "", "", s.highlightColor, createdAt = System.currentTimeMillis())
            host.editHighlights(id) { it + mark }
            return "Marked " + host.formatTime(t) + "."
        }
        val w = doc.wordAtTime(ps.positionSec)
        if (w < 0) return "No words here yet."

        fun endsSentence(i: Int): Boolean {
            val from = doc.words[i].charStart
            val to = if (i < doc.words.lastIndex) doc.words[i + 1].charStart else doc.text.length
            return doc.text.substring(from, to).trimEnd().trimEnd('"', '\'', ')', '”').let { it.endsWith('.') || it.endsWith('?') || it.endsWith('!') }
        }
        var a = w
        while (a > 0 && w - a < 40 && !endsSentence(a - 1)) a--
        var b = w
        while (b < doc.words.lastIndex && b - w < 40 && !endsSentence(b)) b++

        val text = doc.plainText(a, b)
        host.editHighlights(id) { Highlights.apply(it, doc.words, doc::plainText, a, b, s.highlightColor) }
        return "Highlighted: " + text.take(60)
    }
}
