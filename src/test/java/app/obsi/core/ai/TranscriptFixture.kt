package app.obsi.core.ai

import app.obsi.core.export.ExportDoc

/**
 * A timed caption transcript as ObsiTube saves it, for tests: lines like `[1:23:02] text` (auto captions, `>>` where
 * the speaker changes) made into timed paragraphs. A paragraph starts at each speaker turn, after 30 seconds, or after
 * a gap of more than 20 seconds (where an excerpt skips ahead).
 */
internal object TranscriptFixture {
    private val LINE = Regex("^\\[(\\d{1,3}(?::\\d{2}){1,2})\\]\\s*(.*)$")

    fun paragraphs(lines: List<String>): List<ExportDoc.Block.Para> {
        val out = ArrayList<Pair<Double, MutableList<String>>>()
        var prev = -1.0
        lines.forEach { raw ->
            val m = LINE.find(raw.trim()) ?: return@forEach
            val t = Analysis.seconds(m.groupValues[1]) ?: return@forEach
            val text = m.groupValues[2].trim()
            if (text.isEmpty()) return@forEach
            val last = out.lastOrNull()
            if (last == null || text.startsWith(">>") || t - last.first >= 30 || t - prev > 20) out += t to mutableListOf(text)
            else last.second += text
            prev = t
        }
        return out.map { (t, xs) -> ExportDoc.Block.Para(xs.joinToString(" "), at = t) }
    }

    fun doc(lines: List<String>, title: String = "Podcast", author: String = "", videoId: String = "vid") = ExportDoc(
        title, author = author, kind = "video", app = "ObsiTube", blocks = paragraphs(lines),
        properties = mapOf("video" to videoId),
        timeLink = { t -> "https://www.youtube.com/watch?v=$videoId&t=${t.toLong()}s" },
        openAt = { t -> "obsitube://watch?v=$videoId&t=${t.toLong()}" },
    )

    /** The short excerpt in test resources: a story, speaker turns and hour marks. */
    fun sample(): List<String> =
        (TranscriptFixture::class.java.classLoader!!.getResourceAsStream("deep/podcast-sample.txt") ?: error("deep/podcast-sample.txt missing"))
            .bufferedReader(Charsets.UTF_8).readLines()
}
