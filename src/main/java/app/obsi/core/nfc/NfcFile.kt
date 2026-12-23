package app.obsi.core.nfc

import android.content.Context
import android.net.Uri
import app.obsi.core.Brand
import app.obsi.core.ObsiApp
import app.obsi.core.ObsiHost
import app.obsi.core.obsidian.ObsiFolder
import app.obsi.core.obsidian.VaultNotes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Tag recipes as a file, so a set of tags moves to a new phone: "NFC tags.json" in this app's Obsi folder in the vault
 * (Obsi/ObsiTime/NFC tags.json), or any file you pick. Taps stay on the phone; tag ids and recipes go with the file.
 */
object NfcFile {
    const val NAME = "NFC tags.json"

    private fun host(context: Context) = context.applicationContext as? ObsiHost

    /** Saves the tags into the vault. The path it saved to, or null when there is no vault or it failed. */
    suspend fun saveToVault(context: Context): String? = withContext(Dispatchers.IO) {
        val s = host(context)?.settings?.value ?: return@withContext null
        val path = ObsiFolder.of(s)
        val dir = VaultNotes.folder(context, s, path, create = true) ?: return@withContext null
        val text = NfcModel.exportText(NfcStore.value(context), Brand.name, System.currentTimeMillis())
        runCatching {
            val f = dir.findFile(NAME) ?: dir.createFile("application/json", NAME) ?: return@withContext null
            context.contentResolver.openOutputStream(f.uri, "wt")!!.bufferedWriter().use { it.write(text) }
            "$path/$NAME"
        }.getOrNull()
    }

    /**
     * Takes in the newest tags file in the vault, from any Obsi app's folder. Null when there is none. The other
     * apps' folders count, so a file saved from ObsiTube loads in ObsiRead.
     */
    suspend fun loadFromVault(context: Context): NfcModel.Imported? = withContext(Dispatchers.IO) {
        val s = host(context)?.settings?.value ?: return@withContext null
        val newest = Brand.live.mapNotNull { app -> runCatching {
            VaultNotes.folder(context, s, ObsiFolder.of(s, app = app), create = false)?.findFile(NAME)
        }.getOrNull() }.maxByOrNull { it.lastModified() } ?: return@withContext null
        val text = runCatching { context.contentResolver.openInputStream(newest.uri)!!.bufferedReader().use { it.readText() } }.getOrNull() ?: return@withContext null
        take(context, text)
    }

    /** Writes the tags to a file you picked. */
    suspend fun writeTo(context: Context, uri: Uri): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val text = NfcModel.exportText(NfcStore.value(context), Brand.name, System.currentTimeMillis())
            context.contentResolver.openOutputStream(uri, "wt")!!.bufferedWriter().use { it.write(text) }
        }.isSuccess
    }

    /** Takes in tags from a file you picked. Null when it is not a tags file. */
    suspend fun readFrom(context: Context, uri: Uri): NfcModel.Imported? = withContext(Dispatchers.IO) {
        val text = runCatching { context.contentResolver.openInputStream(uri)!!.bufferedReader().use { it.readText() } }.getOrNull() ?: return@withContext null
        take(context, text)
    }

    private fun take(context: Context, text: String): NfcModel.Imported? {
        val tags = NfcModel.readExport(text) ?: return null
        var result: NfcModel.Imported? = null
        NfcStore.edit(context) { d -> NfcModel.import(d, tags, System.currentTimeMillis()).also { result = it }.doc }
        return result
    }

    /** "Added 3 tags. 1 updated." */
    fun said(r: NfcModel.Imported): String {
        fun n(k: Int) = if (k == 1) "1 tag" else "$k tags"
        val parts = listOfNotNull(
            if (r.added > 0) "Added ${n(r.added)}." else null,
            if (r.updated > 0) "${n(r.updated)} updated." else null,
            if (r.added == 0 && r.updated == 0) "Nothing new: ${n(r.same)} already here." else null,
        )
        return parts.joinToString(" ")
    }

    /** The app a written tag opens: the one most of its steps belong to, if it is on the phone, else this one. */
    fun ownerOf(context: Context, tag: NfcTag): ObsiApp {
        ObsiApp.entries.firstOrNull { it.name == tag.opensIn && it.installed(context) }?.let { return it }
        val counts = tag.recipes.flatMap { it.steps }.mapNotNull { s -> ObsiApp.entries.firstOrNull { it.name == s.app } }.groupingBy { it }.eachCount()
        return counts.entries.sortedByDescending { it.value }.map { it.key }.firstOrNull { it == Brand.app || it.installed(context) } ?: Brand.app
    }
}
