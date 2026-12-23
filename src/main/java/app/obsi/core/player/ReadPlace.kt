package app.obsi.core.player

import app.obsi.core.data.Highlights
import app.obsi.core.data.TranscriptDoc

/**
 * Sentences in a transcript, and where to pick a video up again.
 *
 * Auto captions often have no full stops at all, so a sentence also ends at a pause in the speech (a long gap
 * between two words) and at a new paragraph. That way "the sentence you were in" works on every video, not only
 * on ones with written captions.
 */
object ReadPlace {
    /** A gap this long between the starts of two words is a pause: a new sentence starts after it. */
    const val PAUSE_SEC = 1.6

    /** A sentence never runs longer than this many words each way, so a transcript with no stops stays sane. */
    const val REACH = 40

    /** Picking up never goes back further than this. */
    const val MAX_BACK_SEC = 20.0

    /** Away for less than this: start right where you left off. */
    const val FRESH_MS = 3L * 60 * 1000

    /** Away for longer than this: go back one more sentence, for a little context. */
    const val LONG_AWAY_MS = 12L * 60 * 60 * 1000

    /** Starts this far before the first word, so its first sound is not cut. */
    const val LEAD_SEC = 0.15

    /** True when a new sentence starts at word [i] (it is the first word, a new paragraph, or follows a stop or a pause). */
    fun startsSentence(doc: TranscriptDoc, i: Int): Boolean {
        if (i <= 0) return true
        if (i > doc.words.lastIndex) return false
        if (endsWithStop(doc, i - 1)) return true
        if (doc.words[i].start - doc.words[i - 1].start >= PAUSE_SEC) return true
        return doc.paras.any { it.firstWord == i }
    }

    private fun endsWithStop(doc: TranscriptDoc, i: Int): Boolean {
        val w = doc.words[i]
        val to = if (i < doc.words.lastIndex) doc.words[i + 1].charStart else doc.text.length
        if (w.charStart >= to || to > doc.text.length) return false
        return Highlights.wordEndsSentence(doc.text.substring(w.charStart, to))
    }

    /** The first word of the sentence that holds word [w]. */
    fun sentenceStart(doc: TranscriptDoc, w: Int): Int {
        if (doc.words.isEmpty()) return -1
        var a = w.coerceIn(0, doc.words.lastIndex)
        val from = a
        while (a > 0 && from - a < REACH && !startsSentence(doc, a)) a--
        // Caption marks like [Music] are not where anyone wants to start.
        while (a < from && doc.words[a].noise) a++
        return a
    }

    /** The last word of the sentence that holds word [w]. */
    fun sentenceEnd(doc: TranscriptDoc, w: Int): Int {
        if (doc.words.isEmpty()) return -1
        var b = w.coerceIn(0, doc.words.lastIndex)
        val from = b
        while (b < doc.words.lastIndex && b - from < REACH && !startsSentence(doc, b + 1)) b++
        return b
    }

    /** The words of the sentence being said at [w]. Null when the transcript is empty. */
    fun sentence(doc: TranscriptDoc, w: Int): IntRange? {
        if (doc.words.isEmpty() || w < 0) return null
        return sentenceStart(doc, w)..sentenceEnd(doc, w)
    }

    /**
     * Where to start a video you left at [resumeSec], [awayMs] ago. Back from a short break it starts right there.
     * After longer, it starts at the beginning of the sentence you were in, so you hear it whole, and after a
     * night away one sentence before that. Never more than [MAX_BACK_SEC] back.
     */
    fun resumeAt(doc: TranscriptDoc, resumeSec: Double, awayMs: Long): Double {
        if (resumeSec < 3 || awayMs < FRESH_MS || doc.words.isEmpty()) return resumeSec
        val w = doc.wordAtTime(resumeSec)
        if (w < 0) return resumeSec
        var a = sentenceStart(doc, w)
        if (awayMs >= LONG_AWAY_MS && a > 0) {
            val before = sentenceStart(doc, a - 1)
            if (resumeSec - doc.words[before].start <= MAX_BACK_SEC) a = before
        }
        val t = doc.words[a].start
        if (resumeSec - t > MAX_BACK_SEC) return (resumeSec - 3).coerceAtLeast(0.0)
        return (t - LEAD_SEC).coerceIn(0.0, resumeSec)
    }
}
