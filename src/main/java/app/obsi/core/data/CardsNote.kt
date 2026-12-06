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

    private val link = Regex("\\[([^\\]]*)]\\(([^)]*)\\)")
    private val wiki = Regex("\\[\\[(?:[^\\]|]*\\|)?([^\\]]*)]]")

    /** Markdown down to plain words: links to their names, marks and bold taken off. */
    private fun plain(s: String) = s.replace(link) { it.groupValues[1] }.replace(wiki) { it.groupValues[1] }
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

    /** The ones in [found] that are not in [have] yet, removed ones too, so a deleted card stays deleted. */
    fun fresh(found: List<VocabWord>, have: List<VocabWord>): List<VocabWord> {
        val keys = have.mapTo(HashSet()) { it.key }
        return found.filter { it.key !in keys }
    }

    /** Reads the note and adds what is new. How many were added. Nothing happens with no vault or no note. */
    suspend fun pull(context: Context): Int = withContext(Dispatchers.IO) {
        runCatching {
            val s = (context.applicationContext as? ObsiHost)?.settings?.value ?: return@runCatching 0
            val dir = VaultNotes.folder(context, s, ObsiFolder.root(s), false) ?: return@runCatching 0
            val f = dir.findFile(NAME)?.takeIf { it.isFile } ?: return@runCatching 0
            val text = context.contentResolver.openInputStream(f.uri)!!.bufferedReader().use { it.readText() }
            val vocab = Vocabulary.get(context)
            val add = fresh(parse(text), vocab.everything())
            add.forEach { vocab.put(it) }
            add.size
        }.getOrDefault(0)
    }
}
