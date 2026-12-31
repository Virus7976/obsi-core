package app.obsi.core.share

import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import app.obsi.core.Brand
import app.obsi.core.ObsiApp
import app.obsi.core.data.AppSettings
import app.obsi.core.data.SettingsStore
import app.obsi.core.data.storeJson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/**
 * One set of settings for every Obsi app. Change a setting in one app and the others take it when they
 * come to the front. The newest change wins. Each app can turn this off, or leave some apps out.
 * Things that belong to one app stay with it: its vault folders, home tabs, templates, updates.
 */
object SharedSettings {
    /** This app's settings. Set by the app. */
    @Volatile
    var source: (() -> AppSettings)? = null

    /** Settings that stay with each app. */
    private val ownKeys = setOf(
        // stamps and the sync choices themselves
        "styleAt", "settingsAt", "syncSettings", "syncSkip", "tabsVersion", "onboarded",
        // each app has its own tabs, queue, sort words, searches and font file
        "homeTabs", "queue", "librarySort", "librarySortReversed", "libraryStatus", "recentSearches", "recentSubjects",
        "customFontPath", "customFontName", "uiFontCustom",
        // Android gives each app its own folder access; the vault is shared by SharedSetup
        "vaults", "vault", "vaultFolderUri", "vaultFolders", "recentTags",
        // a note's layout and templates have words only one app knows ({time} is ObsiTube's)
        "highlightFormat", "templates", "selectedTemplateId",
        // each app updates itself from its own repo
        "autoCheckUpdates", "updateRepo", "updateToken", "updateMirror", "ignoredVersion", "installMethod", "lastUpdateCheck",
    )

    /** The part of [s] every app shares. */
    fun shared(s: AppSettings): JsonObject =
        JsonObject(storeJson.encodeToJsonElement(AppSettings.serializer(), s).jsonObject.filterKeys { it !in ownKeys })

    /** True when [a] and [b] differ in a shared setting. */
    fun differ(a: AppSettings, b: AppSettings) = shared(a) != shared(b)

    /** [mine] with the shared settings of [theirs]. */
    fun merge(mine: AppSettings, theirs: JsonObject, at: Long): AppSettings {
        val own = storeJson.encodeToJsonElement(AppSettings.serializer(), mine).jsonObject
        val out = JsonObject(own + theirs.filterKeys { it !in ownKeys && it in own })
        val taken = runCatching { storeJson.decodeFromJsonElement(AppSettings.serializer(), out) }.getOrDefault(mine)
        // The heartbeats are joined, never replaced: each app's own entry stays its own.
        return taken.copy(settingsAt = at, reviewArmed = app.obsi.core.ReviewArmed.union(mine.reviewArmed, armed(theirs), Brand.app.name))
    }

    /** The Review heartbeats in another app's shared settings. */
    internal fun armed(json: JsonObject): Map<String, Long> = runCatching {
        (json["reviewArmed"] as? JsonObject).orEmpty().mapNotNull { (k, v) ->
            (v as? kotlinx.serialization.json.JsonPrimitive)?.content?.toLongOrNull()?.let { k to it }
        }.toMap()
    }.getOrDefault(emptyMap())

    /** Does this app share with [other]? */
    fun sharesWith(s: AppSettings, other: ObsiApp) = s.syncSettings && other.name !in s.syncSkip

    /** What this app hands to [caller]: nothing when sync is off or that app is left out. */
    internal fun cursor(caller: String?): Cursor = MatrixCursor(arrayOf("at", "json"), 1).apply {
        val s = runCatching { source?.invoke() }.getOrNull() ?: return@apply
        val from = caller?.let { ObsiApp.ofPackage(it) } ?: return@apply
        // Sent even with no stamp yet: the Review heartbeats travel on their own ([pull]); a 0 stamp never merges.
        if (!sharesWith(s, from)) return@apply
        addRow(arrayOf<Any>(s.settingsAt, shared(s).toString()))
    }

    private fun read(context: Context, from: ObsiApp): Pair<Long, JsonObject>? = runCatching {
        context.contentResolver.query(Uri.parse("content://${SharedHighlights.authority(from)}/settings"), null, null, null, null)?.use { c ->
            if (!c.moveToFirst()) null else c.getLong(0) to storeJson.parseToJsonElement(c.getString(1)).jsonObject
        }
    }.getOrNull()

    /** Takes the newest settings from the other apps, if newer than this app's. True when something changed. */
    suspend fun pull(context: Context, settings: SettingsStore): Boolean = withContext(Dispatchers.IO) {
        val s = settings.value
        if (!s.syncSettings) return@withContext false
        val all = Brand.others.filter { sharesWith(s, it) && it.installed(context) }.mapNotNull { read(context, it) }
        // The Review heartbeats travel whatever the stamps say: they are facts about each app, not choices.
        val beats = all.fold(s.reviewArmed) { acc, other -> app.obsi.core.ReviewArmed.union(acc, armed(other.second), Brand.app.name) }
        if (beats != settings.value.reviewArmed) settings.syncStyle { it.copy(reviewArmed = app.obsi.core.ReviewArmed.union(it.reviewArmed, beats, Brand.app.name)) }
        val newest = all.maxByOrNull { it.first } ?: return@withContext false
        if (newest.first <= settings.value.settingsAt) return@withContext false
        val before = settings.value
        settings.syncStyle { merge(it, newest.second, newest.first) }
        differ(before, settings.value)
    }
}
