package app.obsi.core.ai

import app.obsi.core.export.ExportDoc
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Runs the whole deep analysis on a real transcript with canned AI answers, and writes the vault note, to review it.
 * Skipped unless a folder is given: system property `obsi.deep` or environment variable `OBSI_DEEP` (Gradle passes
 * the environment to tests; a system property needs `systemProperty` in the test task). No AI is ever called.
 *
 * The folder holds:
 * - `transcript.txt`: lines like `[1:23:02] text` (auto captions, `>>` at speaker changes);
 * - optional `title.txt`, `author.txt`, `video.txt` (the YouTube id, for time links);
 * - `part-1.json` ... `part-N.json` and `join.json`: the answers, as the model would give them.
 *
 * Each run writes `ask-part-N.txt` and `ask-join.txt` (system prompt, then the user message, exactly as they would be
 * sent), so the answers can be made from them; then, once every answer is there, `note.md` (the analysis note),
 * `map.md` and `found.json` (the topics with their places, as the app shows them). `status.txt` says what is missing.
 */
class DeepAnalysisHarnessTest {
    @Test fun runTheTranscriptWithCannedAnswers() = runBlocking {
        val path = System.getProperty("obsi.deep")?.ifBlank { null } ?: System.getenv("OBSI_DEEP")?.ifBlank { null }
        assumeTrue("set obsi.deep or OBSI_DEEP to a folder to run this", path != null)
        val dir = File(path!!)
        val transcript = File(dir, "transcript.txt")
        assumeTrue("no transcript.txt in $dir", transcript.isFile)
        fun opt(name: String, or: String) = File(dir, name).takeIf { it.isFile }?.readText(Charsets.UTF_8)?.trim()?.ifBlank { null } ?: or
        val doc = TranscriptFixture.doc(
            transcript.readLines(Charsets.UTF_8), title = opt("title.txt", "Transcript"), author = opt("author.txt", ""), videoId = opt("video.txt", "video"),
        )
        val missing = ArrayList<String>()
        val ask: AnalysisAsker = { a ->
            val name = when {
                a.system.contains("one part of a longer") -> "part-" + (Regex("Text of part (\\d+) of").find(a.user)?.groupValues?.get(1) ?: "x")
                a.system.contains("join study notes") -> "join"
                else -> "cover"
            }
            File(dir, "ask-$name.txt").writeText(a.system + "\n\n=====\n\n" + a.user, Charsets.UTF_8)
            val answer = File(dir, "$name.json")
            if (!answer.isFile) { synchronized(missing) { missing += answer.name }; throw AiException("No canned answer: ${answer.name}") }
            val reply = answer.readText(Charsets.UTF_8)
            val r = Analysis.parse(reply, a.source) ?: throw AiException("Canned answer does not read: ${answer.name}")
            AnalysisGot(r, reply, Ai.Usage(), "canned")
        }
        val found = runCatching { Analysis.deep(doc, ask, null, "canned", "tube:" + opt("video.txt", "video")) }
        val status = StringBuilder()
        status.append("parts: ").append(Analysis.parts(doc).size).append('\n')
        if (missing.isNotEmpty()) status.append("missing: ").append(missing.sorted().joinToString(", ")).append('\n')
        found.exceptionOrNull()?.let { status.append("stopped: ").append(it.message).append('\n') }
        val f = found.getOrNull()
        if (f != null) {
            val plan = AnalysisPlan.build(AnalysisPlan.Input(doc, f.result, Analysis.Mode.Deep, "canned", System.currentTimeMillis(), "Obsi/ObsiTube", parts = f.parts, missed = f.missed))
            File(dir, "note.md").writeText(plan.items.first { it.role == "analysis" }.text, Charsets.UTF_8)
            File(dir, "map.md").writeText(plan.items.first { it.role == "map" }.text, Charsets.UTF_8)
            File(dir, "found.json").writeText(AnalysisMemory.json.encodeToString(AnalysisPlan.Compiled.serializer(), plan.found), Charsets.UTF_8)
            status.append("points: ").append(f.result.points.size).append(", topics: ").append(f.result.topics.size)
                .append(", missed parts: ").append(f.missed).append('\n')
        }
        File(dir, "status.txt").writeText(status.toString(), Charsets.UTF_8)
        println(status)
    }

    /** Keeps the fixture's doc builder honest for the harness: the excerpt reads as timed paragraphs with turns. */
    @Test fun theExcerptReadsAsTimedParagraphs() {
        val paras = TranscriptFixture.paragraphs(TranscriptFixture.sample())
        assertEquals(7, paras.size)
        assertEquals(listOf(1989.0, 2018.0, 3353.0, 3355.0, 3365.0, 4522.0, 4531.0), paras.map { it.at })
        assertTrue(paras.count { it.text.startsWith(">>") } == 5)
        assertTrue(ExportDoc("x", blocks = paras).blocks.isNotEmpty())
    }
}
