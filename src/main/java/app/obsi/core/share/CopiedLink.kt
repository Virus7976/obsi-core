package app.obsi.core.share

import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.view.textclassifier.TextClassifier

/**
 * A web address you just copied in another app, so the Add button can show a dot: tap Add and it is filled in.
 * Only the clip's description is looked at until you tap, so Android never shows its "pasted from your
 * clipboard" notice for a look. Each copy is offered once: [seen] keeps the time of the last one offered.
 * The phone only lets an app look while its window has focus, so ask when the window gains it.
 */
object CopiedLink {
    private const val PREFS = "obsi_copied_link"
    private const val SEEN = "seen"

    private val url = Regex("https?://[^\\s<>\"]+", RegexOption.IGNORE_CASE)

    /** The first web address in [text], without the mark that ends a sentence. Null when there is none. */
    fun find(text: String?): String? = text?.let { url.find(it)?.value?.trimEnd('.', ',', ';', ':', '!', '?', '\'', '"') }

    /**
     * The rule, with no Android in it. [api] is the phone's Android level. [score] is how sure the phone is that
     * the clip is a web address (Android 12 and up), or null when it has not said yet. [text] is the clip's
     * words, read only on older phones, which show no notice for it.
     */
    fun offer(api: Int, isText: Boolean, stamp: Long, seen: Long, score: Float?, text: String?): Boolean {
        if (!isText || stamp <= seen) return false
        return if (api >= Build.VERSION_CODES.S) (score ?: 0f) >= 0.5f else find(text) != null
    }

    /** The time of a copied web address not offered yet, or null. Call when the window has focus. */
    fun waiting(context: Context): Long? = runCatching {
        val cm = context.getSystemService(ClipboardManager::class.java) ?: return null
        val d = cm.primaryClipDescription ?: return null
        val isText = d.hasMimeType("text/*")
        val api = Build.VERSION.SDK_INT
        val score = if (api >= Build.VERSION_CODES.S && d.classificationStatus == ClipDescription.CLASSIFICATION_COMPLETE)
            d.getConfidenceScore(TextClassifier.TYPE_URL) else null
        // Older phones show no notice, so the words can be read to be sure.
        val text = if (api < Build.VERSION_CODES.S && isText) cm.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString() else null
        d.timestamp.takeIf { offer(api, isText, it, seen(context), score, text) }
    }.getOrNull()

    /** Reads the copied web address, because you tapped to add it, and marks this copy as offered. */
    fun take(context: Context): String? = runCatching {
        val cm = context.getSystemService(ClipboardManager::class.java) ?: return null
        cm.primaryClipDescription?.timestamp?.let { markSeen(context, it) }
        find(cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString())
    }.getOrNull()

    fun seen(context: Context): Long = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(SEEN, 0L)

    fun markSeen(context: Context, stamp: Long) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong(SEEN, stamp).apply()
    }
}
