package app.obsi.core.obsidian

import android.content.Context
import app.obsi.core.Brand
import app.obsi.core.data.AppSettings
import app.obsi.core.data.ColourNames
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Writes the colour key note ("Highlight colours.md") into this app's vault folder, so the words you gave your
 * colours are in the vault beside the notes that use them. Highlight lines themselves never change.
 * Made only once you named a colour, and only when a vault is linked; kept up to date after, names cleared too.
 */
object ColourKey {
    const val FILE = "Highlight colours.md"

    /** The note's frontmatter type, like "obsiread-colours". */
    fun type(): String = ObsiFolder.name(Brand.app).lowercase() + "-colours"

    /** One write at a time: two quick renames in a row never interleave (or make the note twice). */
    private val lock = Mutex()

    /**
     * True when the note was written. Runs on IO. With no own names left, a note already there is rewritten
     * (plain colour names, so it never keeps words you cleared); none is made.
     */
    suspend fun write(context: Context, s: AppSettings): Boolean = withContext(Dispatchers.IO) {
        lock.withLock {
            runCatching {
                if (!VaultNotes.hasVault(s)) return@runCatching false
                val own = ColourNames.anyOwn(s.colourNames)
                val dir = VaultNotes.folder(context, s, ObsiFolder.of(s), own) ?: return@runCatching false
                val have = dir.findFile(FILE)?.takeIf { it.isFile }
                if (!own && have == null) return@runCatching false
                val text = ColourNames.key(s.colourNames, type(), Brand.app.title)
                val f = have ?: dir.createFile("application/octet-stream", FILE) ?: return@runCatching false
                Sender.writeText(context, f.uri.toString(), text)
            }.getOrDefault(false)
        }
    }
}
