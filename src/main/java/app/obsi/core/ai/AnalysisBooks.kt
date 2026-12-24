package app.obsi.core.ai

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.widget.Toast
import app.obsi.core.ObsiApp
import app.obsi.core.export.ExportDoc
import app.obsi.core.export.ExportNames
import app.obsi.core.export.ExportSave
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

/**
 * "Add to ObsiRead Books" for a finished analysis ([AnalysisBook]). In ObsiRead the book goes straight into Books
 * ([addHere], which ObsiRead sets); in ObsiTube and ObsiLearn the EPUB is sent to ObsiRead, or to the share sheet
 * when ObsiRead is not on the phone.
 */
object AnalysisBooks {
    /**
     * Set by ObsiRead: adds an EPUB file to its Books, replacing the earlier book of the same analysis, and opens it.
     * Null in the other apps.
     */
    @Volatile var addHere: (suspend (Context, File) -> Unit)? = null

    /** What the action is called here: ObsiRead itself, ObsiRead on the phone, or neither (the share sheet). */
    fun label(context: Context): String =
        if (addHere != null || ObsiApp.Read.installed(context)) "Add to ObsiRead Books" else "Share as book"

    /** Whether [run] can be made a book (runs made before books have none). */
    fun has(run: AnalysisJournal.Run): Boolean = !run.plan.book.isEmpty

    /**
     * Keeps the item's cover (a video's thumbnail, a book's cover), when the doc already has it, as a file for the
     * book. No download: a doc with no cover gives null, and the book gets the plain title page.
     */
    fun keepCover(context: Context, doc: ExportDoc, itemKey: String): String? = runCatching {
        val c = doc.cover ?: return null
        val dir = File(context.filesDir, "analysis-covers").apply { mkdirs() }
        val f = File(dir, hash(itemKey) + "." + c.ext)
        f.writeBytes(c.bytes)
        f.absolutePath
    }.getOrNull()

    /** Makes the book of [run] and adds or sends it. Says what went wrong in a toast. */
    suspend fun send(context: Context, run: AnalysisJournal.Run) {
        val book = run.plan.book
        if (book.isEmpty) { say(context, "This analysis was made before books. Run it again to make one."); return }
        val file = try {
            ExportSave.toCache(context, AnalysisBook.fileName(book)) { out -> AnalysisBook.write(book, out, cover(book)) }
        } catch (e: Exception) {
            say(context, "Could not make the book."); return
        }
        addHere?.let { add -> runCatching { add(context, file) }.onFailure { say(context, "Could not add the book.") }; return }
        withContext(Dispatchers.Main) {
            val uri = ExportSave.uriFor(context, file)
            val mime = "application/epub+zip"
            if (ObsiApp.Read.installed(context)) {
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = mime
                    setPackage(ObsiApp.Read.pkg)
                    putExtra(Intent.EXTRA_STREAM, uri)
                    putExtra(Intent.EXTRA_TITLE, file.name)
                    clipData = ClipData.newRawUri(file.name, uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                if (runCatching { context.startActivity(send) }.isSuccess) return@withContext
            }
            if (!ExportSave.share(context, uri, mime, file.name)) say(context, "Could not share the book.")
        }
    }

    private fun cover(b: AnalysisBook.Book): ExportDoc.Picture? = b.cover.takeIf { it.isNotBlank() }?.let { File(it) }?.takeIf { it.isFile }?.let { f ->
        runCatching { ExportDoc.Picture(f.readBytes(), ExportNames.mime(f.extension)) }.getOrNull()
    }

    private fun hash(s: String): String = MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }.take(20)

    private suspend fun say(context: Context, text: String) = withContext(Dispatchers.Main) {
        Toast.makeText(context, text, Toast.LENGTH_LONG).show()
    }
}
