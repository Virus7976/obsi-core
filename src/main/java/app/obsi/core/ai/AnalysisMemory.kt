package app.obsi.core.ai

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest

/**
 * Everything AI found in an item, kept on the phone (app storage, never the vault), so no item is ever analysed twice:
 * running Deep analysis again pays only for the join, and a later feature (search, "ask about this") reads what is
 * here instead of sending the item to AI again.
 *
 * Kept per item, in `files/analysis-memory/<item>/`:
 * - `part-<key>.json`: one [PartRecord] per part of the text that AI read: the part's own words, where it sits in the
 *   whole text, everything found in it (with each quote's place in the part's words) and AI's own answer;
 * - `item.json`: the latest [ItemRecord]: the whole item's joined result, which parts it was made from, and its cost.
 *
 * The records are a stable format: fields are only ever added (with defaults), never renamed or removed; [VERSION]
 * goes up when the meaning of one changes. Pure Kotlin over a folder ([Book]), tested on the computer.
 */
object AnalysisMemory {
    /** The format of [PartRecord] and [ItemRecord]. */
    const val VERSION = 1

    /**
     * One part of an item's text, as AI read it, and everything it found there.
     *
     * - [key]: the answer's identity: a SHA-256 of the model, the prompt and the part's words ([key]). The same key
     *   means the same question to the same model, so the saved answer is used instead of asking again.
     * - [textHash]: SHA-256 of [text] alone: the same words, whatever the model or prompt.
     * - [app], [itemKey], [title], [author], [kind]: the item ("ObsiTube", the app's id for it, ...).
     * - [index] of [parts]: which part, from 0. [start]: where [text] starts in the whole text as
     *   [Analysis.fullText] gives it (-1 when not found). [from]: the time of its first line, in seconds, for a
     *   transcript. [words]: how many words [text] has.
     * - [text]: the part's words exactly as sent (caption repeats taken out, `[m:ss]` time marks in). Every
     *   [Analysis.Quote.start] and [Analysis.Quote.end] in [result] is a place in this text.
     * - [highlights]: the ids ("H3") of the reader's highlights in this part, as sent.
     * - [model]: who answered ("DeepSeek deepseek-chat"). [at]: when, in ms since 1970.
     * - [digest]: a short summary of the part (3 to 6 sentences), for a quick look or a search index.
     * - [result]: everything found: ideas, arguments, claims, numbers, dates, quotes, definitions, entities,
     *   sections, highlight takes.
     * - [reply]: AI's answer word for word, so a newer app can read it again with a better parser at no cost.
     * - [usage]: what the answer cost in tokens.
     */
    @Serializable
    data class PartRecord(
        val version: Int = VERSION,
        val key: String,
        val textHash: String = "",
        val app: String = "",
        val itemKey: String = "",
        val title: String = "",
        val author: String = "",
        val kind: String = "",
        val index: Int = 0,
        val parts: Int = 1,
        val start: Int = -1,
        val from: Double? = null,
        val words: Int = 0,
        val highlights: List<String> = emptyList(),
        val model: String = "",
        val at: Long = 0L,
        val digest: String = "",
        val text: String = "",
        val result: Analysis.Result = Analysis.Result(),
        val reply: String = "",
        val usage: Ai.Usage = Ai.Usage(),
    )

    /**
     * The latest whole analysis of an item: [result] is the joined result the notes were written from; [partKeys]
     * the [PartRecord.key]s it was made from, in order; [runId] the [AnalysisJournal.Run] it went into. [words] and
     * [parts]: how much was read; [reused]: parts taken from an earlier run (no AI paid); [usage]: what this run cost.
     */
    @Serializable
    data class ItemRecord(
        val version: Int = VERSION,
        val itemKey: String,
        val app: String = "",
        val title: String = "",
        val author: String = "",
        val kind: String = "",
        val url: String = "",
        val mode: String = "",
        val model: String = "",
        val at: Long = 0L,
        val runId: String = "",
        val words: Int = 0,
        val parts: Int = 0,
        val partKeys: List<String> = emptyList(),
        val reused: Int = 0,
        val result: Analysis.Result = Analysis.Result(),
        val usage: Ai.Usage = Ai.Usage(),
    )

    internal val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }

    /** SHA-256 of [s], as 64 hex digits. */
    fun hash(s: String): String = MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    /** The key of one answer: the model, the prompt (system and user) and the answer's cap. Any change asks again. */
    fun key(model: String, system: String, user: String, maxTokens: Int): String =
        hash(listOf("v$VERSION", model, maxTokens.toString(), system, user).joinToString("\u0000"))

    /** The folder an item's records live in: a hash of its key, so any id is a safe folder name. */
    internal fun folderName(itemKey: String): String = hash(itemKey.ifBlank { "_" }).take(24)

    private fun root(context: Context) = File(context.filesDir, "analysis-memory")

    /** The records of one item ([itemKey] as the app names it). */
    fun book(context: Context, itemKey: String): Book = Book(File(root(context), folderName(itemKey)))

    /** The latest analysis of every item kept, newest first: the start for a search index or "ask about it later". */
    fun items(context: Context): List<ItemRecord> =
        root(context).listFiles().orEmpty().mapNotNull { Book(it).item() }.sortedByDescending { it.at }

    /** One item's records, in [dir]. Safe to use from many coroutines at once: each record is its own file. */
    class Book(val dir: File) {
        private fun partFile(key: String) = File(dir, "part-${key.filter { it.isLetterOrDigit() }}.json")
        private val itemFile get() = File(dir, "item.json")

        /** The saved part with this [key], or null. */
        fun find(key: String): PartRecord? = read(partFile(key))?.let { runCatching { json.decodeFromString(PartRecord.serializer(), it) }.getOrNull() }

        /** Saves [r] (over an older one with the same key). */
        fun keep(r: PartRecord) = write(partFile(r.key), json.encodeToString(PartRecord.serializer(), r))

        /** Every saved part, in reading order (the newest first for the same place). */
        fun parts(): List<PartRecord> = dir.listFiles { f -> f.name.startsWith("part-") && f.name.endsWith(".json") }.orEmpty()
            .mapNotNull { f -> read(f)?.let { runCatching { json.decodeFromString(PartRecord.serializer(), it) }.getOrNull() } }
            .sortedWith(compareBy<PartRecord> { it.index }.thenByDescending { it.at })

        /** The latest whole analysis, or null. */
        fun item(): ItemRecord? = read(itemFile)?.let { runCatching { json.decodeFromString(ItemRecord.serializer(), it) }.getOrNull() }

        /**
         * Saves [r] as the latest whole analysis. Parts no longer used by it (the text or the model changed since) are
         * taken out, so the folder holds one copy of the item, not every run's.
         */
        fun keepItem(r: ItemRecord) {
            write(itemFile, json.encodeToString(ItemRecord.serializer(), r))
            val keep = r.partKeys.map { partFile(it).name }.toSet()
            if (keep.isEmpty()) return
            dir.listFiles { f -> f.name.startsWith("part-") && f.name.endsWith(".json") && f.name !in keep }.orEmpty().forEach { it.delete() }
        }

        private fun read(f: File): String? = runCatching { if (f.isFile) f.readText(Charsets.UTF_8) else null }.getOrNull()

        /** Written whole or not at all: to a side file first, then moved into place. */
        private fun write(f: File, text: String) {
            dir.mkdirs()
            val tmp = File(dir, f.name + ".tmp-" + System.nanoTime())
            tmp.writeText(text, Charsets.UTF_8)
            if (!tmp.renameTo(f)) { f.delete(); if (!tmp.renameTo(f)) { tmp.copyTo(f, overwrite = true); tmp.delete() } }
        }
    }
}
