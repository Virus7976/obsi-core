package app.obsi.core.movie

import android.content.Context
import app.obsi.core.ObsiHost
import app.obsi.core.data.Secrets
import app.obsi.core.obsidian.VaultNotes
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Reel is Jake's Obsidian plugin that tracks films. It reads the movie notes this app writes
 * (`type: obsitube-movie` with `tmdb_id`): their quotes show on the film's page, and the day is logged.
 *
 * This side borrows Reel's TMDB key, so the key is typed in one place. Only a key Reel keeps
 * in plain text can be read: a key locked with a passphrase stays locked.
 */
object ReelLink {
    /** Reel's settings file, inside the vault. */
    private val DATA = listOf(".obsidian", "plugins", "reel")

    /** The TMDB key in Reel's settings JSON, or "" when there is none or it is locked. */
    fun keyIn(json: String): String = runCatching {
        val o = Movies.json.parseToJsonElement(json) as? JsonObject ?: return ""
        val plain = o["keysPlain"] as? JsonObject ?: return ""
        (plain["tmdb"] as? JsonPrimitive)?.contentOrNull.orEmpty().trim()
    }.getOrDefault("")

    /** Reel's settings file from the linked vault, or "" when there is no Reel. */
    fun readData(context: Context): String = runCatching {
        val host = context.applicationContext as? ObsiHost ?: return ""
        val dir = VaultNotes.folder(context, host.settings.value, DATA.joinToString("/"), false) ?: return ""
        val f = dir.findFile("data.json")?.takeIf { it.isFile } ?: return ""
        context.contentResolver.openInputStream(f.uri)!!.bufferedReader().use { it.readText() }
    }.getOrDefault("")

    /** Reel's TMDB key from the linked vault, or "". */
    fun readKey(context: Context): String = keyIn(readData(context))

    /** No TMDB key here yet: take Reel's, if it has one. True when a key was taken. */
    fun adoptKey(context: Context): Boolean {
        val st = Movies.store(context)
        if (st.settings.value.tmdbKey.isNotBlank()) return false
        val key = readKey(context).ifBlank { return false }
        st.setSettings { if (it.tmdbKey.isBlank()) it.copy(tmdbKey = Secrets.seal(key)) else it }
        return true
    }
}
