package app.obsi.core.data

import android.content.Context
import app.obsi.core.ObsiHost
import app.obsi.core.obsidian.ObsiFolder
import app.obsi.core.obsidian.VaultNotes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Cards you write on a computer. Make a note called Cards in the Obsi folder of the vault:
 *
 *     Front of a card :: Back of the card
 *     > A quote you want to remember.
 *     — Where it is from
 *
 * Each new card or quote comes into Review in every Obsi app the next time Review opens. The note is only
 * read, never written. A card you delete in the app does not come back from the note.
 */
object CardsNote {
    const val NAME = "Cards.md"

    /** Where the note is, like "Obsi/Cards.md". */
    fun path(obsiRoot: String) = "$obsiRoot/$NAME"

    private val link = Regex("(!?)\\[([^\\]]*)]\\(([^)]*)\\)")
    private val wiki = Regex("(!?)\\[\\[(?:[^\\]|]*\\|)?([^\\]]*)]]")

    /** Markdown down to plain words: links to their names, marks and bold taken off. Pictures ("![[x.png]]") stay, as in the plugin. */
    private fun plain(s: String) = s.replace(link) { if (it.groupValues[1].isNotEmpty()) it.value else it.groupValues[2] }
        .replace(wiki) { if (it.groupValues[1].isNotEmpty()) it.value else it.groupValues[2] }
        .replace("==", "").replace("**", "").replace(Regex("\\s+"), " ").trim()

    private fun isSource(line: String) = line.startsWith("—") || line.startsWith("– ") || line.startsWith("-- ") || line.startsWith("~ ")
    private fun source(line: String) = plain(line.trimStart('—', '–', '-', '~', ' '))

    /** The cards and quotes in the note's [text]. */
    fun parse(text: String, now: Long = System.currentTimeMillis()): List<VocabWord> {
        val lines = text.replace("\r\n", "\n").split("\n")
        val out = ArrayList<VocabWord>()
        var i = 0
        // Properties at the top are not cards.
        if (lines.firstOrNull()?.trim() == "---") {
            i = 1
            while (i < lines.size && lines[i].trim() != "---") i++
            i++
        }
        var code = false
        while (i < lines.size) {
            val line = lines[i].trim()
            if (line.startsWith("```")) { code = !code; i++; continue }
            if (code || line.isBlank() || line.startsWith("#") || line.startsWith("%%")) { i++; continue }
            if (line.startsWith(">")) {
                // A quote: every line of it, then its source on the last line or the line under it.
                val parts = ArrayList<String>()
                while (i < lines.size && lines[i].trim().startsWith(">")) {
                    val l = lines[i].trim().trimStart('>').trim()
                    if (!l.startsWith("[!")) parts += l
                    i++
                }
                var from = ""
                if (parts.isNotEmpty() && isSource(parts.last())) from = source(parts.removeAt(parts.lastIndex))
                else if (i < lines.size && isSource(lines[i].trim())) { from = source(lines[i].trim()); i++ }
                val quote = plain(parts.joinToString(" "))
                if (quote.length >= 3) out += VocabWord(quote, "learning", source = from, addedAt = now, app = "Obsidian", kind = "quote")
                continue
            }
            val raw = line.removePrefix("- ").removePrefix("* ")
            // A cloze, as in Anki: one card for each number, with that part hidden. Before "::", which it contains.
            if (cloze.containsMatchIn(raw)) {
                val whole = plain(raw.replace(cloze) { it.groupValues[2] })
                for (p in clozeParts(raw)) {
                    val cue = plain(p.first)
                    if (cue.isNotBlank() && p.second.isNotBlank()) out += VocabWord(cue, "learning", context = whole, meaning = plain(p.second), addedAt = now, app = "Obsidian", kind = "card")
                }
                i++; continue
            }
            // "Front ::: Back" asks both ways: two cards.
            val two = line.indexOf(":::")
            if (two > 0) {
                val front = plain(raw.substring(0, raw.indexOf(":::")))
                val back = plain(line.substring(two + 3))
                if (front.isNotBlank() && back.isNotBlank()) {
                    out += VocabWord(front, "learning", meaning = back, addedAt = now, app = "Obsidian", kind = "card")
                    out += VocabWord(back, "learning", meaning = front, addedAt = now, app = "Obsidian", kind = "card")
                }
                i++; continue
            }
            val at = line.indexOf("::")
            if (at > 0) {
                val front = plain(line.substring(0, at).removePrefix("- ").removePrefix("* "))
                val back = plain(line.substring(at + 2))
                if (front.isNotBlank() && back.isNotBlank()) out += VocabWord(front, "learning", meaning = back, addedAt = now, app = "Obsidian", kind = "card")
            }
            i++
        }
        return out.distinctBy { it.key }
    }

    private val cloze = Regex("\\{\\{c(\\d+)::(.*?)(?:::(.*?))?\\}\\}")

    /**
     * One question for each cloze number, as Anki does: c1 and c2 are two questions, two c1 are one. Each is
     * the line with that number hidden as "[…]" (or "[hint]") and the others shown, and what was hidden.
     */
    fun clozeParts(line: String): List<Pair<String, String>> {
        val nums = cloze.findAll(line).map { it.groupValues[1].toInt() }.toSortedSet()
        return nums.map { n ->
            val answers = ArrayList<String>()
            val cue = line.replace(cloze) { m ->
                if (m.groupValues[1].toInt() != n) m.groupValues[2]
                else { answers += m.groupValues[2]; if (m.groupValues[3].isNotEmpty()) "[${m.groupValues[3]}]" else "[…]" }
            }
            cue to answers.joinToString(", ")
        }
    }

    /** The ones in [found] that are not in [have] yet, removed ones too, so a deleted card stays deleted. */
    fun fresh(found: List<VocabWord>, have: List<VocabWord>): List<VocabWord> {
        val keys = have.mapTo(HashSet()) { it.key }
        return found.filter { it.key !in keys }
    }

    /**
     * The cards whose line was in the note last time and is gone now: deleted in Obsidian, so they go here too.
     * A card that was never in the note (made on the phone, or changed here) is not in [before], so it stays.
     */
    fun deleted(before: Set<String>, now: Set<String>): Set<String> = before - now

    /** Reads the note, adds what is new and removes what was deleted from it. How many were added. Nothing happens with no vault or no note. */
    suspend fun pull(context: Context): Int = withContext(Dispatchers.IO) {
        runCatching {
            val s = (context.applicationContext as? ObsiHost)?.settings?.value ?: return@runCatching 0
            val dir = VaultNotes.folder(context, s, ObsiFolder.root(s), false) ?: return@runCatching 0
            val f = dir.findFile(NAME)?.takeIf { it.isFile } ?: return@runCatching 0
            val text = context.contentResolver.openInputStream(f.uri)!!.bufferedReader().use { it.readText() }
            // An empty read (a sync half done) must not take every card away.
            if (text.isBlank()) return@runCatching 0
            val vocab = Vocabulary.get(context)
            val found = parse(text)
            val add = fresh(found, vocab.everything())
            add.forEach { vocab.put(it) }
            val prefs = context.getSharedPreferences("obsi_cards_note", Context.MODE_PRIVATE)
            val now = found.mapTo(HashSet()) { it.key }
            val gone = deleted(prefs.getStringSet("seen", null).orEmpty(), now)
            vocab.everything().filter { !it.gone && it.key in gone }.forEach { vocab.remove(it.word) }
            prefs.edit().putStringSet("seen", now).apply()
            add.size
        }.getOrDefault(0)
    }
}
