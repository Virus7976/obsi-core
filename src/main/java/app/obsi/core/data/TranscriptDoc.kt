package app.obsi.core.data

import app.obsi.core.*
import app.obsi.core.data.*
import app.obsi.core.obsidian.*
import app.obsi.core.ui.*
import app.obsi.core.update.*
import app.obsi.core.link.*
import app.obsi.core.share.*

/** [noise] marks caption marks that are not speech, such as ">>" and "[music]". They stay in the word list so saved highlights keep their place, but the reader hides them. */
data class Word(val start: Double, val charStart: Int, val charEnd: Int, val noise: Boolean = false)

/** A block of speech. [charStart] is where its timestamp begins, [firstWord] is its first spoken word. */
data class Para(val charStart: Int, val charEnd: Int, val startSec: Double, val firstWord: Int, val lastWord: Int)

/**
 * The transcript as one piece of text, with a map from every character to the word and the
 * time it belongs to. The reader shows [text] in a single selectable view, so a selection can
 * start and end on any word, across lines and chapters.
 */
class TranscriptDoc(
    val text: String,
    val words: List<Word>,
    val paras: List<Para>,
    /** Character ranges of chapter headings. */
    val headings: List<IntRange>,
    /** Character ranges of the small timestamps. */
    val stamps: List<IntRange>,
    /** Character ranges the page shows but a copy leaves out, like footnote numbers: "sulcus.20" copies as "sulcus.". */
    val skip: List<IntRange> = emptyList(),
    /** Character ranges of sung lines (song lyrics in a film's subtitles), drawn apart from speech. */
    val music: List<IntRange> = emptyList(),
    /** Where each new voice starts, in order (see [TranscriptTurns]). Empty when speakers are not shown. */
    val turns: List<Turn> = emptyList(),
) {
    /** The word that contains [c], or the next one after it. -1 if there is none. */
    fun wordAtChar(c: Int): Int {
        if (words.isEmpty()) return -1
        var lo = 0
        var hi = words.lastIndex
        var ans = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (words[mid].charEnd > c) {
                ans = mid
                hi = mid - 1
            } else lo = mid + 1
        }
        return ans
    }

    /** The word being spoken at [t] seconds. -1 before the first word. */
    fun wordAtTime(t: Double): Int {
        var lo = 0
        var hi = words.lastIndex
        var ans = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (words[mid].start <= t + 0.05) {
                ans = mid
                lo = mid + 1
            } else hi = mid - 1
        }
        return ans
    }

    /** Words touched by the character selection [a, b). Null if the selection holds no spoken word. */
    fun wordsInSelection(a: Int, b: Int): IntRange? {
        val first = wordAtChar(a)
        if (first < 0) return null
        var last = wordAtChar(b - 1).let { if (it < 0) words.lastIndex else it }
        if (words[last].charStart >= b) last--
        return if (last >= first && words[first].charStart < b) first..last else null
    }

    /** Character ranges the reader draws as nothing: caption marks, and a paragraph that holds only marks. */
    val hidden: List<IntRange> by lazy {
        val out = ArrayList<IntRange>()
        for (p in paras) {
            if (p.firstWord in words.indices && p.lastWord in words.indices && (p.firstWord..p.lastWord).all { words[it].noise }) {
                out += p.charStart until p.charEnd
            }
        }
        for (w in words) {
            if (!w.noise) continue
            val end = if (w.charEnd < text.length && text[w.charEnd] == ' ') w.charEnd + 1 else w.charEnd
            if (end > w.charStart) out += w.charStart until end
        }
        // A paragraph of marks also holds its marks: merge overlaps so no character is hidden twice.
        val merged = ArrayList<IntRange>()
        for (r in out.sortedBy { it.first }) {
            val last = merged.lastOrNull()
            if (last != null && r.first <= last.last + 1) merged[merged.size - 1] = last.first..maxOf(last.last, r.last) else merged += r
        }
        merged
    }

    fun paraOfWord(i: Int): Int = paras.indexOfLast { it.firstWord <= i }

    fun plainText(i0: Int, i1: Int): String {
        val sb = StringBuilder()
        for (i in i0..i1) {
            if (words[i].noise) continue
            if (sb.isNotEmpty()) sb.append(' ')
            val w = words[i]
            if (skip.isEmpty()) { sb.append(text, w.charStart, w.charEnd); continue }
            for (c in w.charStart until w.charEnd) if (!skipped(c)) sb.append(text[c])
        }
        return sb.toString()
    }

    /** [skip] in order with overlaps joined, so a letter is looked up, not checked against every range. */
    private val skipSorted: Array<IntRange> by lazy {
        val out = ArrayList<IntRange>()
        for (r in skip.filter { !it.isEmpty() }.sortedBy { it.first }) {
            val last = out.lastOrNull()
            if (last != null && r.first <= last.last + 1) out[out.lastIndex] = last.first..maxOf(last.last, r.last) else out += r
        }
        out.toTypedArray()
    }

    /** True when letter [c] is one a copy leaves out. */
    fun skipped(c: Int): Boolean {
        val a = skipSorted
        var lo = 0
        var hi = a.size - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val r = a[mid]
            when {
                c < r.first -> hi = mid - 1
                c > r.last -> lo = mid + 1
                else -> return true
            }
        }
        return false
    }

    companion object {

        private val sentenceEnd = Regex("[.?!][\"')\\]]?$")
        private val spaces = Regex("\\s+")

        /** The note set before each sung block. */
        const val NOTE = "\u266A"

        /**
         * [musicApart] sets sung cues (song lyrics) apart: each song gets its own block, one cue per line, with a
         * note in front, and never shares a paragraph with speech. Films use it; videos do not.
         * [speakers] starts a new paragraph at each change of voice (">>", a dialogue dash, "JOHN:") and keeps
         * where in [turns]. The word list is the same either way, so saved highlights never move.
         */
        fun build(cues: List<Cue>, chapters: List<Chapter>, lengthSetting: Int, showStamps: Boolean, musicApart: Boolean = false, speakers: Boolean = true): TranscriptDoc {
            val (target, max) = when (lengthSetting) {
                0 -> 90 to 150
                2 -> 300 to 480
                else -> 170 to 280
            }
            // 1. every word with its time
            class W(
                val text: String, val t: Double, val noise: Boolean = false, val music: Boolean = false, val cueFirst: Boolean = false,
                val turn: Boolean = false, val speaker: String? = null, val mark: Boolean = false, val dash: Boolean = false,
            )
            val all = ArrayList<W>(cues.size * 6)
            val sung = if (musicApart) MusicCues.split(cues) else cues.map { MusicCues.Sung(it, false) }
            var prevEnded = true
            for ((c, sungCue) in sung) {
                val tokens = c.text.split(spaces).filter { it.isNotEmpty() }
                if (tokens.isEmpty()) continue
                // ">>" and tags like [music] are marks, not speech. [upbeat music] is two tokens.
                var inTag = false
                val noise = BooleanArray(tokens.size) { i ->
                    val tk = tokens[i]
                    if (inTag || tk.startsWith("[")) { inTag = !tk.contains("]"); true }
                    else tk.all { it == '>' }
                }
                // A change of voice: ">>", a dialogue dash, a name like "JOHN:". Its marks are not speech either.
                val m = if (speakers) TranscriptTurns.marks(tokens, prevEnded) else null
                if (m != null) for (i in tokens.indices) if (m.mark[i]) noise[i] = true
                prevEnded = TranscriptTurns.endsSentence(tokens.last())
                fun word(i: Int, t: Double) = W(
                    tokens[i], t, noise[i], sungCue, i == 0,
                    turn = m?.starts?.get(i) == true, speaker = m?.speaker?.get(i), mark = m?.mark?.get(i) == true, dash = m?.dash?.get(i) == true,
                )
                val offs = c.offs?.takeIf { it.size == tokens.size }
                if (offs != null) {
                    tokens.indices.forEach { i -> all += word(i, c.start + offs[i]) }
                } else {
                    val total = tokens.sumOf { it.length + 1 }.toDouble()
                    var cum = 0
                    val span = if (c.dur > 0) c.dur else tokens.size * 0.35
                    tokens.forEachIndexed { i, tk ->
                        all += word(i, c.start + span * (cum / total))
                        cum += tk.length + 1
                    }
                }
            }

            // 2. paragraphs, headings, timestamps
            val sb = StringBuilder()
            val words = ArrayList<Word>(all.size)
            val paras = ArrayList<Para>()
            val headings = ArrayList<IntRange>()
            val stamps = ArrayList<IntRange>()
            val music = ArrayList<IntRange>()
            var paraMusic = false
            var musicStart = -1
            var chapter = -1
            var paraStartChar = -1
            var paraFirst = -1
            var paraStartSec = 0.0
            var paraLen = 0
            var lastT = -100.0
            var lastText = ""
            // Turns as they are found: first word, name, and where the mark starts and ends.
            val turnWord = ArrayList<Int>()
            val turnSpeaker = ArrayList<String?>()
            val markFrom = ArrayList<Int>()
            val markTo = ArrayList<Int>()
            var markOpen = false
            val dashes = ArrayList<IntRange>()

            fun closePara() {
                if (paraFirst >= 0 && words.size > paraFirst) {
                    paras += Para(paraStartChar, sb.length, paraStartSec, paraFirst, words.lastIndex)
                    if (paraMusic && musicStart >= 0) music += musicStart until sb.length
                    sb.append("\n\n")
                }
                paraFirst = -1
                paraLen = 0
                paraMusic = false
                musicStart = -1
            }

            for (w in all) {
                val ci = chapters.indexOfLast { it.start <= w.t + 0.5 }
                val newChapter = ci != chapter && ci >= 0
                val silence = paraFirst >= 0 && w.t - lastT > 4.0
                val long = paraFirst >= 0 && ((paraLen >= target && sentenceEnd.containsMatchIn(lastText)) || paraLen >= max)
                // Song and speech never share a paragraph.
                val turn = paraFirst >= 0 && w.music != paraMusic
                // A new voice starts a new paragraph.
                val voice = paraFirst >= 0 && w.turn
                if (paraFirst >= 0 && (newChapter || silence || long || turn || voice)) closePara()
                if (newChapter) {
                    chapter = ci
                    val h0 = sb.length
                    sb.append("— ").append(chapters[ci].title)
                    headings += h0 until sb.length
                    sb.append("\n")
                }
                if (paraFirst < 0) {
                    paraStartChar = sb.length
                    paraStartSec = w.t
                    if (showStamps) {
                        val s0 = sb.length
                        sb.append(app.obsi.core.link.Sources.time(w.t))
                        stamps += s0 until sb.length
                        sb.append("  ")
                    }
                    if (w.music) {
                        paraMusic = true
                        musicStart = sb.length
                        sb.append(NOTE).append("  ")
                    }
                    paraFirst = words.size
                } else sb.append(if (paraMusic && w.cueFirst) '\n' else ' ')
                val c0 = sb.length
                sb.append(w.text)
                if (w.turn) {
                    turnWord += words.size
                    turnSpeaker += w.speaker
                    markFrom += c0
                    markTo += if (w.dash) c0 + 1 else sb.length
                    markOpen = !w.dash && w.mark
                    if (w.dash) dashes += c0..c0
                } else if (markOpen && w.mark) markTo[markTo.lastIndex] = sb.length
                else markOpen = false
                words += Word(w.t, c0, sb.length, w.noise)
                paraLen += w.text.length + 1
                lastT = w.t
                lastText = w.text
            }
            closePara()
            val text = sb.toString().trimEnd()
            val turns = ArrayList<Turn>(turnWord.size + 1)
            for (k in turnWord.indices) {
                val w0 = turnWord[k]
                // A paragraph that holds only marks is drawn as nothing, mark and all.
                val p = paras.lastOrNull { it.firstWord <= w0 }
                val onlyMarks = p != null && (p.firstWord..p.lastWord).all { words[it].noise }
                var to = markTo[k]
                if (to < text.length && text[to] == ' ') to++
                val mark = if (onlyMarks || markFrom[k] >= text.length) IntRange.EMPTY else markFrom[k] until to.coerceAtMost(text.length)
                turns += Turn(w0, turnSpeaker[k], mark)
            }
            // The opening voice, before the first mark, is a turn too, so the voices take turns from the start.
            if (turns.isNotEmpty() && turns[0].word > 0 && (0 until turns[0].word).any { !words[it].noise }) turns.add(0, Turn(0))
            return TranscriptDoc(text, words, paras, headings, stamps, skip = dashes, music = music, turns = turns)
        }
    }
}
