package app.obsi.core.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.documentfile.provider.DocumentFile
import app.obsi.core.ObsiHost
import app.obsi.core.obsidian.VaultNotes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Pictures in a card you wrote in Cards.md: "![[Heron.png]] What is this? :: A heron", or "![](Pictures/heron.png)".
 * The text keeps the embed, as the Spaced Writing plugin does, so both name the card the same way.
 */
object CardImages {
    /** "![[name]]", "![[name|200]]" and "![alt](path)". */
    val embed = Regex("!\\[\\[([^\\]|]+)(?:\\|[^\\]]*)?]]|!\\[[^\\]]*]\\(([^)]+)\\)")

    /** The pictures in [text], as written, and the text without them. */
    fun split(text: String): Pair<List<String>, String> {
        val found = embed.findAll(text).map { m -> m.groupValues[1].ifBlank { m.groupValues[2] }.trim() }
            .map { if ('%' in it) runCatching { java.net.URLDecoder.decode(it.replace("+", "%2B"), "UTF-8") }.getOrDefault(it) else it }.filter { it.isNotBlank() }.toList()
        return found to text.replace(embed, " ").replace(Regex("\\s+"), " ").trim()
    }

    /** The text with no pictures, for lists. */
    fun text(text: String): String = split(text).second

    /** Obsidian's attachment folder, from .obsidian/app.json. "" for the vault's top folder. */
    fun attachmentFolder(appJson: String?): String {
        val v = appJson?.let { Regex("\"attachmentFolderPath\"\\s*:\\s*\"([^\"]*)\"").find(it)?.groupValues?.get(1) }.orEmpty()
        // "./" means next to the note. Cards.md is in the Obsi folder.
        return v.trim().trim('/')
    }

    /** Where to look for [name], in order: as written, the attachment folder, the Obsi folder, the top folder. */
    fun places(name: String, attachments: String, obsiRoot: String): List<String> {
        val n = name.trim().trimStart('/')
        if ('/' in n) return listOf(n)
        val dirs = listOf(
            if (attachments.startsWith(".")) (obsiRoot + "/" + attachments.removePrefix(".").trim('/')).trim('/') else attachments,
            obsiRoot, "",
        ).distinct()
        return dirs.map { if (it.isBlank()) n else "$it/$n" }
    }

    private val cache = HashMap<String, Bitmap?>()

    /** The picture [name] from the vault, made small enough for a card. Null when it is not found. */
    suspend fun load(context: Context, name: String, maxSide: Int = 1400): Bitmap? = withContext(Dispatchers.IO) {
        cache[name]?.let { return@withContext it }
        runCatching {
            val s = (context.applicationContext as? ObsiHost)?.settings?.value ?: return@runCatching null
            val root = VaultNotes.folder(context, s, "", false) ?: return@runCatching null
            val appJson = root.findFile(".obsidian")?.findFile("app.json")?.let { f ->
                context.contentResolver.openInputStream(f.uri)?.bufferedReader()?.use { it.readText() }
            }
            val obsi = app.obsi.core.obsidian.ObsiFolder.root(s)
            val file = places(name, attachmentFolder(appJson), obsi).firstNotNullOfOrNull { find(root, it) } ?: return@runCatching null
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(file.uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSide) sample *= 2
            context.contentResolver.openInputStream(file.uri)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) }
        }.getOrNull().also { cache[name] = it }
    }

    private fun find(root: DocumentFile, path: String): DocumentFile? {
        var dir = root
        val parts = path.split("/").filter { it.isNotBlank() }
        for (p in parts.dropLast(1)) dir = dir.findFile(p)?.takeIf { it.isDirectory } ?: return null
        return dir.findFile(parts.lastOrNull() ?: return null)?.takeIf { it.isFile }
    }
}
