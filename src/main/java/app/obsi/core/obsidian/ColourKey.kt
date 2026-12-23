package app.obsi.core.obsidian

import android.content.Context
import app.obsi.core.Brand
import app.obsi.core.data.AppSettings
import app.obsi.core.data.ColourNames
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Writes the colour key note ("Highlight colours.md") into this app's vault folder, so the words you gave your
 * colours are in the vault beside the notes that use them. Highlight lines themselves never change.
 * Written only once you named a colour, and only when a vault is linked.
 */
object ColourKey {
    const val FILE = "Highlight colours.md"

    /** The note's frontmatter type, like "obsiread-colours". */
    fun type(): String = ObsiFolder.name(Brand.app).lowercase() + "-colours"

    /** True when the note was written. Runs on IO. */
    suspend fun write(context: Context, s: AppSettings): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            if (!VaultNotes.hasVault(s) || !ColourNames.anyOwn(s.colourNames)) return@runCatching false
            val dir = VaultNotes.folder(context, s, ObsiFolder.of(s), true) ?: return@runCatching false
            val text = ColourNames.key(s.colourNames, type(), Brand.app.title)
            val f = dir.findFile(FILE)?.takeIf { it.isFile } ?: dir.createFile("application/octet-stream", FILE) ?: return@runCatching false
            Sender.writeText(context, f.uri.toString(), text)
        }.getOrDefault(false)
    }
}
