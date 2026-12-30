package app.obsi.core.eval

import app.obsi.core.ai.Ai
import app.obsi.core.ai.AiException
import app.obsi.core.ai.AiProvider
import app.obsi.core.ai.Analysis
import app.obsi.core.ai.AnalysisAsk
import app.obsi.core.ai.AnalysisAsker
import app.obsi.core.ai.AnalysisGot
import app.obsi.core.ai.AnalysisMemory
import app.obsi.core.ai.AnalysisPlan
import app.obsi.core.export.ExportDoc
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.concurrent.TimeUnit

/**
 * The deep-analysis test set: the real pipeline ([Analysis.deep] then [AnalysisPlan.build]) run on saved inputs, each
 * note checked by code and graded against a written rubric by a second AI, all in one report. Run it after every
 * prompt change, so a fix for one kind of video that breaks another shows up as a fail before a release.
 *
 * Runs only when asked: `OBSI_EVAL=1` in the environment and a key in `~/.config/obsi-eval/deepseek.key`. Inputs and
 * reports live outside every repo, in `~/Documents/obsi-eval` (`OBSI_EVAL_DIR`), since some are books. Each input is
 * a folder with `meta.json` (title, author, kind, app) and `transcript.txt` (`[m:ss] words` lines) or `text.txt`
 * (paragraphs, `# ` headings). `OBSI_EVAL_ONLY=a,b` runs only those folders. Part answers are kept in `cache/`, so a
 * change to the join or the note layout pays only for the join and the grading.
 */
class AnalysisEval {
    private val home = File(System.getProperty("user.home"))
    private val dir = File(System.getenv("OBSI_EVAL_DIR") ?: File(home, "Documents/obsi-eval").path)
    private val keyFile = File(home, ".config/obsi-eval/deepseek.key")
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val http = OkHttpClient.Builder().connectTimeout(20, TimeUnit.SECONDS).readTimeout(15, TimeUnit.MINUTES).callTimeout(20, TimeUnit.MINUTES).build()
    private val model = System.getenv("OBSI_EVAL_MODEL") ?: "deepseek-chat"

    @Test fun deepAnalysisTestSet() = runBlocking {
        assumeTrue("set OBSI_EVAL=1 to run the analysis test set", System.getenv("OBSI_EVAL") == "1")
        assumeTrue("no key at $keyFile", keyFile.isFile)
        val key = keyFile.readText().trim()
        val only = System.getenv("OBSI_EVAL_ONLY")?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
        val inputs = File(dir, "inputs").listFiles().orEmpty().filter { it.isDirectory && File(it, "meta.json").isFile }
            .filter { only.isEmpty() || it.name in only }.sortedBy { it.name }
        assumeTrue("no inputs in $dir/inputs", inputs.isNotEmpty())
        val stamp = SimpleDateFormat("yyyy-MM-dd_HHmm").format(Date())
        val out = File(dir, "runs/$stamp").apply { mkdirs() }
        val rows = ArrayList<Row>()
        for (input in inputs) {
            val started = System.currentTimeMillis()
            val row = try { runOne(input, key, out) } catch (e: Exception) { Row(input.name, error = "${e.javaClass.simpleName}: ${e.message}") }
            rows += row.copy(seconds = ((System.currentTimeMillis() - started) / 1000).toInt())
            println("eval ${input.name}: " + (row.error ?: "${row.passed}/${row.graded} passed, ${row.flags.size} code flags"))
        }
        val report = report(stamp, rows, previous(out))
        File(out, "report.md").writeText(report)
        File(out, "results.json").writeText(json.encodeToString(kotlinx.serialization.builtins.ListSerializer(Row.serializer()), rows))
        println("eval report: ${File(out, "report.md").path}")
    }

    // ------------------------------------------------------------------ one input

    private suspend fun runOne(input: File, key: String, out: File): Row {
        val meta = json.parseToJsonElement(File(input, "meta.json").readText()).jsonObject
        fun m(k: String) = meta[k]?.jsonPrimitive?.contentOrNull.orEmpty()
        val doc = docOf(input, m("title"), m("author"), m("kind").ifBlank { "video" }, m("app").ifBlank { "ObsiTube" })
        val ask = asker(key)
        val book = AnalysisMemory.Book(File(dir, "cache/${input.name}").apply { mkdirs() })
        val found = Analysis.deep(doc, ask, book, "DeepSeek $model", "eval:${input.name}")
        val plan = AnalysisPlan.build(AnalysisPlan.Input(doc, found.result, Analysis.Mode.Deep, "DeepSeek $model", System.currentTimeMillis(), "Obsi/${doc.app}", parts = found.parts, missed = found.missed, itemKey = "eval:${input.name}"))
        val note = plan.items.first { it.role == "analysis" }.text
        // As the app writes it with the "note for each person and idea" switch off (the default): no map.
        val shown = AnalysisPlan.unlinkMissing(
            AnalysisPlan.withoutMap(note, plan.mapPath.substringAfterLast('/').removeSuffix(".md")),
            plan.items.filter { it.action == AnalysisPlan.CREATE && it.role != "analysis" }.map { it.title },
        )
        File(out, "${input.name}.md").writeText(shown)
        File(out, "${input.name}.result.json").writeText(json.encodeToString(Analysis.Result.serializer(), found.result))
        val source = Analysis.fullText(doc)
        val flags = codeChecks(shown, words(source))
        // A note graded before (same words, same rules) keeps its grade: nothing is paid twice.
        val gradeKey = AnalysisMemory.hash(body(shown) + rubric.joinToString { it.second })
        val gradeFile = File(dir, "cache/${input.name}/grade-$gradeKey.json")
        val grade = gradeFile.takeIf { it.isFile }?.let { f ->
            runCatching { json.decodeFromString(Saved.serializer(), f.readText()) }.getOrNull()?.let { Grade(it.checks, it.worst) }
        } ?: grade(key, doc, source, body(shown)).also { g ->
            if (g.checks.isNotEmpty()) gradeFile.writeText(json.encodeToString(Saved.serializer(), Saved(g.checks, g.worst)))
        }
        return Row(
            input.name, doc.kind, words(source), words(body(shown)), found.parts, found.usage.input, found.usage.output, flags,
            grade.checks, grade.worst, grade.checks.count { it.pass }, grade.checks.size,
        )
    }

    /** The input as the app would hand it to [Analysis]: a timed transcript in paragraphs, or a text with its headings. */
    internal fun docOf(input: File, title: String, author: String, kind: String, app: String): ExportDoc {
        val t = File(input, "transcript.txt")
        val blocks = if (t.isFile) transcriptBlocks(t.readLines()) else File(input, "text.txt").readText().split(Regex("\n\\s*\n")).mapNotNull { p ->
            val s = p.trim()
            when {
                s.isEmpty() -> null
                s.startsWith("# ") -> ExportDoc.Block.Heading(s.removePrefix("# ").trim(), 2)
                else -> ExportDoc.Block.Para(s.replace(Regex("\\s+"), " "))
            }
        }
        return ExportDoc(title, author = author, kind = kind, app = app, blocks = blocks)
    }

    private val timeMark = Regex("""^\[(?:(\d+):)?(\d+):(\d{2})]\s*(.*)$""")

    /** Caption lines joined into paragraphs of about 80 words, each with the time it starts at. */
    internal fun transcriptBlocks(lines: List<String>): List<ExportDoc.Block> {
        val out = ArrayList<ExportDoc.Block>()
        val cur = StringBuilder()
        var at: Double? = null
        fun flush() { if (cur.isNotBlank()) out += ExportDoc.Block.Para(cur.toString().trim(), at = at); cur.setLength(0); at = null }
        for (line in lines) {
            val mm = timeMark.find(line.trim()) ?: continue
            val (h, mi, s, text) = mm.destructured
            if (at == null) at = (h.toIntOrNull() ?: 0) * 3600.0 + mi.toInt() * 60 + s.toInt()
            cur.append(text).append(' ')
            if (words(cur.toString()) >= 80 && text.trimEnd().endsWith(".") || words(cur.toString()) >= 140) flush()
        }
        flush()
        return out
    }

    // ------------------------------------------------------------------ the AI

    /** The same request the app sends to DeepSeek ([Ai.openAiBody]) and the same reading of the answer. */
    private fun asker(key: String): AnalysisAsker = { a: AnalysisAsk ->
        var last: Exception? = null
        var got: AnalysisGot? = null
        for (i in 0 until 2) {
            try {
                val r = call(key, a.system, a.user, a.maxTokens, think = a.think ?: a.big)
                val text = Ai.stripFence(r.text.trim())
                val parsed = Analysis.parse(text, a.source)
                if (parsed != null) { got = AnalysisGot(parsed, text, r.usage, "DeepSeek $model"); break }
                last = AiException("unreadable answer (cut=${r.cut}, thought=${r.thought}, ${text.length} chars, out=${r.usage.output})")
                File(dir, "last-unreadable.txt").writeText(text)
            } catch (e: app.obsi.core.ai.AiFiltered) { println("eval filtered (${a.system.take(30)}...)"); throw e
            } catch (e: Exception) { last = e }
            println("eval ask failed (${a.system.take(40)}...): ${last?.message}")
        }
        got ?: throw (last as? AiException ?: AiException(last?.message ?: "no answer"))
    }

    /** As the app's own call: an empty answer gets one more try, with the room and JSON mode [Ai.retry] picks. */
    private fun call(key: String, system: String, user: String, maxTokens: Int, think: Boolean): Ai.Reply {
        val first = once(key, system, user, true, maxTokens, think)
        if (first.text.isNotBlank()) return first
        if (first.filtered) throw app.obsi.core.ai.AiFiltered("DeepSeek's content filter stopped the answer.")
        val (room, json) = Ai.retry(first, AiProvider.DeepSeek, true, maxTokens, model, think)
        val again = once(key, system, user, json, room, think)
        return Ai.Reply(again.text, again.cut, again.thought, first.usage + again.usage)
    }

    private fun once(key: String, system: String, user: String, jsonOut: Boolean, maxTokens: Int, think: Boolean): Ai.Reply {
        val body = Ai.openAiBody(AiProvider.DeepSeek, system, user, jsonOut, maxTokens, model, think)
        val req = Request.Builder().url("https://api.deepseek.com/v1/chat/completions")
            .header("Authorization", "Bearer $key")
            .post(body.toString().toRequestBody("application/json".toMediaType())).build()
        http.newCall(req).execute().use { r ->
            val raw = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw AiException("DeepSeek HTTP ${r.code}: ${raw.take(200)}")
            val got = Ai.reply(raw)
            // An empty answer: keep what DeepSeek really sent (without the long text), to see why.
            if (got.text.isBlank()) File(dir, "last-empty.json").writeText(raw.replace(Regex("\"(content|reasoning_content)\":\"((?:[^\"\\\\]|\\\\.){200})(?:[^\"\\\\]|\\\\.)*\""), "\"$1\":\"$2...\""))
            return got
        }
    }

    // ------------------------------------------------------------------ checks by code

    /** The note without its frontmatter. */
    private fun body(note: String): String = if (note.startsWith("---")) note.substringAfter("\n---\n", note) else note

    private fun words(s: String) = s.split(Regex("\\s+")).count { it.isNotBlank() }

    /** Things a rule can find for sure. Each is a short line for the report. */
    internal fun codeChecks(full: String, sourceWords: Int = 0): List<String> {
        // The list of places at the end is links, not reading: it does not count toward length.
        val note = full.substringBefore("\n## Where it is said")
        val b = body(note)
        val flags = ArrayList<String>()
        // Sections that run long: every heading's text up to the next heading, links left out.
        val sections = Regex("(?m)^#{2,4} (.+)$").findAll(b).toList()
        sections.forEachIndexed { i, h ->
            val end = sections.getOrNull(i + 1)?.range?.first ?: b.length
            val text = b.substring(h.range.last + 1, end).replace(Regex("\\[[^]]*]\\([^)]*\\)"), "")
            val n = words(text)
            if (n > 180 && !h.groupValues[1].startsWith("What this covers")) flags += "long section (${n} words): ${h.groupValues[1].take(60)}"
        }
        val tells = listOf(
            "this highlights", "highlights the", "it's worth noting", "it is worth noting", "delve", "underscores", "a testament to",
            "in conclusion", "overall,", "plays a crucial role", "it matters because", "this matters because", "serves as a reminder",
            "the speaker", "the video", "the author argues", "the narrator", "used to show", "navigat", "tapestry", "landscape of",
        )
        val low = b.lowercase()
        for (t in tells) { val n = Regex(Regex.escape(t)).findAll(low).count(); if (n > 0) flags += "AI phrase \"$t\" x$n" }
        Regex("\\b\\d{1,3}% (in|into|through)\\b").findAll(low).count().takeIf { it > 0 }?.let { flags += "percent place x$it" }
        if (sourceWords > 0) {
            val n = words(b); val cap = if (sourceWords < 5000) sourceWords / 2 else maxOf(2500, sourceWords / 6)
            if (n > cap) flags += "too long: $n words for a $sourceWords-word source (cap $cap)"
        }
        Regex("\\[\\[[^]]+]]").findAll(b).count().takeIf { it > 0 }?.let { flags += "wiki links x$it" }
        val dashes = b.count { it == '—' }
        if (dashes > 2) flags += "em dashes x$dashes"
        if ("Map: [[" in b) flags += "links to a map that is not written"
        // The same sentence twice.
        val seen = HashMap<String, Int>()
        Regex("[^.!?\\n]{40,}[.!?]").findAll(b.replace(Regex("\\[[^]]*]\\([^)]*\\)"), "")).forEach {
            val k = it.value.lowercase().filter { c -> c.isLetter() }
            seen[k] = (seen[k] ?: 0) + 1
        }
        seen.values.count { it > 1 }.takeIf { it > 0 }?.let { flags += "repeated sentences x$it" }
        return flags
    }

    // ------------------------------------------------------------------ the grader

    @kotlinx.serialization.Serializable
    data class Check(val id: String, val pass: Boolean, val why: String = "")

    private class Grade(val checks: List<Check>, val worst: String)

    @kotlinx.serialization.Serializable
    data class Saved(val checks: List<Check>, val worst: String)

    private val rubric = listOf(
        "ideas_not_order" to "Organised by idea or question, most important first. Not a retelling in the order things were said. (A story may follow time; a how-to may follow steps.)",
        "critical_first" to "Someone who reads only the first screen gets the main lessons, claims or plot. No warm-up.",
        "earns_place" to "Every chapter and section says something the others do not. Nothing is padding or a thin restatement.",
        "said_once" to "Each point, example and quote appears once. No repeats across chapters or lists.",
        "compact" to "Short and dense. No filler sentences, no throat-clearing, no lists that only repeat the prose.",
        "faithful" to "Everything is supported by the source. Nothing invented, nothing distorted, views stated as the speaker's.",
        "no_ai_voice" to "Reads like a sharp human editor wrote it. No stock phrases (highlights, underscores, it is worth noting, delve), no 'the speaker says' framing, no moralising endings.",
        "good_aloud" to "Reads well when listened to: full sentences that flow, no clutter of links or symbols inside sentences, headings that make sense spoken. (Time links on a line of their own are navigation for the reader and are fine.)",
        "shape_fits" to "The structure fits this kind of work (talk, interview, story, how-to, book, article). Not a one-size template.",
        "would_keep" to "A busy reader would keep this as a reference and come back to it, the way they would a good primer like Bob Doto's A System for Writing.",
    )

    private suspend fun grade(key: String, doc: ExportDoc, source: String, note: String): Grade {
        val sys = buildString {
            append("You grade a study note made from a ").append(doc.kind).append(". Be strict: pass only when the note fully meets the rule; when unsure, fail.\n")
            append("Rules:\n")
            rubric.forEach { (id, rule) -> append("- ").append(id).append(": ").append(rule).append('\n') }
            append("Answer JSON only: {\"checks\":[{\"id\":\"...\",\"pass\":true|false,\"why\":\"one short sentence, quote the note when it fails\"}],\"worst\":\"the single biggest problem, one sentence\"}")
        }
        val src = source.split(Regex("\\s+")).let { if (it.size > 25000) it.take(25000).joinToString(" ") + " [... the rest left out to save cost; judge faithfulness on what is shown]" else source }
        val user = "Title: ${doc.title}\nAuthor: ${doc.author}\nThe source is ${words(source)} words; the note is ${words(note)} words.\n\nTHE SOURCE:\n$src\n\nTHE NOTE:\n$note"
        var last: Exception? = null
        repeat(2) {
            try {
                val r = call(key, sys, user, 4000, think = false)
                val o = json.parseToJsonElement(Ai.stripFence(r.text.trim())).jsonObject
                val checks = (o["checks"] as? JsonArray).orEmpty().mapNotNull { e ->
                    val c = e as? JsonObject ?: return@mapNotNull null
                    Check(c["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null, c["pass"]?.jsonPrimitive?.booleanOrNull == true, c["why"]?.jsonPrimitive?.contentOrNull.orEmpty())
                }
                if (checks.isNotEmpty()) return Grade(checks, o["worst"]?.jsonPrimitive?.contentOrNull.orEmpty())
            } catch (e: Exception) { last = e }
        }
        return Grade(emptyList(), "grading failed: ${last?.message}")
    }

    // ------------------------------------------------------------------ the report

    @kotlinx.serialization.Serializable
    data class Row(
        val name: String, val kind: String = "", val sourceWords: Int = 0, val noteWords: Int = 0, val parts: Int = 0,
        val tokensIn: Int = 0, val tokensOut: Int = 0, val flags: List<String> = emptyList(), val checks: List<Check> = emptyList(),
        val worst: String = "", val passed: Int = 0, val graded: Int = 0, val error: String? = null, val seconds: Int = 0,
    )

    private fun previous(out: File): List<Row> {
        val last = File(dir, "runs").listFiles().orEmpty().filter { it.isDirectory && it.name < out.name && File(it, "results.json").isFile }.maxByOrNull { it.name } ?: return emptyList()
        return runCatching { json.decodeFromString(kotlinx.serialization.builtins.ListSerializer(Row.serializer()), File(last, "results.json").readText()) }.getOrDefault(emptyList())
    }

    private fun report(stamp: String, rows: List<Row>, before: List<Row>): String = buildString {
        val pass = rows.sumOf { it.passed }; val all = rows.sumOf { it.graded }
        val oldPass = before.sumOf { it.passed }; val oldAll = before.sumOf { it.graded }
        append("# Analysis test set, ").append(stamp.replace('_', ' ')).append("\n\n")
        append("**").append(pass).append(" of ").append(all).append(" checks passed**")
        if (oldAll > 0) append(" (last run: ").append(oldPass).append(" of ").append(oldAll).append(")")
        append(". Code flags: ").append(rows.sumOf { it.flags.size }).append(".\n\n")
        append("Analysis tokens this run: ").append(rows.sumOf { it.tokensIn }).append(" in, ").append(rows.sumOf { it.tokensOut }).append(" out (saved parts are free).\n\n")
        append("| Input | Kind | Passed | Was | Flags | Words in → note |\n|---|---|---|---|---|---|\n")
        for (r in rows) {
            val was = before.firstOrNull { it.name == r.name }?.let { "${it.passed}/${it.graded}" } ?: "-"
            append("| ").append(r.name).append(" | ").append(r.kind).append(" | ")
            append(if (r.error != null) "error" else "${r.passed}/${r.graded}").append(" | ").append(was).append(" | ").append(r.flags.size)
            append(" | ").append(r.sourceWords).append(" → ").append(r.noteWords).append(" |\n")
        }
        // Which rule fails most: where to work next.
        val byRule = rubric.map { (id, _) -> id to rows.count { r -> r.checks.any { it.id == id && !it.pass } } }.sortedByDescending { it.second }
        append("\n## Fails by rule\n\n")
        byRule.forEach { (id, n) -> append("- ").append(id).append(": ").append(n).append(" of ").append(rows.size).append('\n') }
        for (r in rows) {
            append("\n## ").append(r.name).append("\n\n")
            if (r.error != null) { append("Error: ").append(r.error).append("\n"); continue }
            if (r.worst.isNotBlank()) append("**Biggest problem:** ").append(r.worst).append("\n\n")
            r.checks.filter { !it.pass }.forEach { append("- FAIL ").append(it.id).append(": ").append(it.why).append('\n') }
            r.flags.forEach { append("- FLAG ").append(it).append('\n') }
            append("\nNote: [").append(r.name).append(".md](").append(r.name).append(".md)\n")
        }
    }
}
