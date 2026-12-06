package app.obsi.core.share

import android.content.Context
import app.obsi.core.Brand
import app.obsi.core.ObsiHost
import app.obsi.core.data.AppSettings
import app.obsi.core.data.ReviewCard
import app.obsi.core.data.ReviewCards
import app.obsi.core.data.storeJson
import app.obsi.core.obsidian.ObsiFolder
import app.obsi.core.obsidian.VaultNotes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable

/** A note you write about in the Spaced Writing plugin. In the apps you explain it out loud. */
@Serializable
data class WritingTopic(
    val id: String,
    val title: String = "",
    /** The note's text, cut short. */
    val text: String = "",
    /** Where the note is in the vault. */
    val path: String = "",
    /** The vault's name, to open the note in Obsidian. */
    val vault: String = "",
    /** Its review schedule. Null until you first wrote about it. */
    val card: ReviewCard? = null,
)

/** One highlight you picked to memorize, as the Spaced Writing plugin reads it. */
@Serializable
data class PickedHighlight(
    /** The highlight's id, which is also its review card's id. */
    val id: String,
    val text: String,
    val note: String = "",
    /** The article, video or book it is in. */
    val title: String = "",
    val place: String = "",
    val created: Long = 0L,
)

@Serializable
data class PickedFile(val v: Int = 1, val app: String = "", val device: String = "", val at: Long = 0L, val items: List<PickedHighlight> = emptyList())

/**
 * Review shared with the Spaced Writing plugin in Obsidian, through files in the vault.
 *
 * - The highlights you picked to memorize go to Obsi/<App>/Review/picked-<device>.json, so the plugin can
 *   show them. Their schedules are already in the vault, in the "review" sync files.
 * - The notes you write about in the plugin come from Obsi/<any>/Sync/topics-<device>.json. Review shows the
 *   ones you started writing about as "Explain it out loud". A grade here goes to this app's own topics file.
 *
 * For each topic the newest change wins, like every other synced thing. Each device writes only its own files.
 */
object ReviewShare {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var started = false
    private var lastPicked = 0

    /** Keeps the picked-highlights file up to date. Called once by the app, with its review schedule. */
    @OptIn(FlowPreview::class)
    fun start(context: Context, cards: ReviewCards) {
        if (started) return
        started = true
        val app = context.applicationContext
        scope.launch { cards.cards.debounce(4000).collect { runCatching { writePicked(app, it) } } }
        runCatching {
            androidx.lifecycle.ProcessLifecycleOwner.get().lifecycle.addObserver(object : androidx.lifecycle.DefaultLifecycleObserver {
                override fun onStart(owner: androidx.lifecycle.LifecycleOwner) { scope.launch { runCatching { writePicked(app, cards.cards.value) } } }
            })
        }
    }

    private fun settings(context: Context): AppSettings? = (context.applicationContext as? ObsiHost)?.settings?.value

    /** The highlights you picked to memorize and did not stop: those [cards] say are chosen and not dropped. */
    fun picked(all: List<SharedHighlight>, cards: Map<String, ReviewCard>): List<PickedHighlight> =
        all.filter { h -> h.key.isNotBlank() && (h.text.isNotBlank() || h.note.isNotBlank()) && cards[h.key]?.let { it.chosen && !it.dropped } == true }
            .map { PickedHighlight(it.key, it.text, it.note, it.itemTitle, it.place, it.created) }
            .sortedBy { it.id }

    private fun writePicked(context: Context, cards: Map<String, ReviewCard>) {
        val s = settings(context) ?: return
        val list = picked(SharedHighlights.source?.invoke().orEmpty(), cards)
        val hash = list.hashCode()
        if (hash == lastPicked) return
        val name = "picked-${DeviceSync.device(context)}.json"
        val dir = VaultNotes.folder(context, s, ObsiFolder.of(s, "Review"), list.isNotEmpty()) ?: return
        val f = dir.findFile(name) ?: (if (list.isEmpty()) null else dir.createFile("application/octet-stream", name)) ?: run { lastPicked = hash; return }
        val text = storeJson.encodeToString(PickedFile.serializer(), PickedFile(1, Brand.app.title, DeviceSync.device(context), System.currentTimeMillis(), list))
        context.contentResolver.openOutputStream(f.uri, "wt")!!.use { it.write(text.toByteArray()) }
        lastPicked = hash
    }

    // ---------- writing topics ----------

    /** The topics in these sync files: for each, the newest copy, unless it was removed after that. */
    fun newest(files: List<SyncFile>): List<WritingTopic> {
        val best = HashMap<String, Pair<Long, WritingTopic>>()
        val gone = HashMap<String, Long>()
        for (f in files) {
            for ((id, e) in f.items) {
                val t = runCatching { storeJson.decodeFromJsonElement(WritingTopic.serializer(), e.data) }.getOrNull() ?: continue
                if (e.at > (best[id]?.first ?: -1L)) best[id] = e.at to t.copy(id = id)
            }
            f.gone.forEach { (id, at) -> if (at > (gone[id] ?: -1L)) gone[id] = at }
        }
        return best.filter { (id, v) -> (gone[id] ?: -1L) < v.first }.values.map { it.second }.sortedBy { it.id }
    }

    /** The topics you started writing about, which Review can show. Not the ones you stopped. */
    fun started(topics: List<WritingTopic>): List<WritingTopic> = topics.filter { t -> t.card?.let { !it.dropped && it.lastAt > 0 } == true }

    /** Every topic in the vault's Obsi folder, from every app and the plugin. Empty with no vault. */
    suspend fun topics(context: Context): List<WritingTopic> = withContext(Dispatchers.IO) {
        runCatching {
            val s = settings(context) ?: return@runCatching emptyList()
            val root = VaultNotes.folder(context, s, ObsiFolder.root(s), false) ?: return@runCatching emptyList()
            val files = root.listFiles().filter { it.isDirectory }.mapNotNull { it.findFile("Sync")?.takeIf { d -> d.isDirectory } }
                .flatMap { d -> d.listFiles().filter { f -> f.isFile && f.name.orEmpty().let { n -> n.startsWith("topics-") && n.endsWith(".json") } } }
                .mapNotNull { f -> runCatching { context.contentResolver.openInputStream(f.uri)!!.bufferedReader().use { storeJson.decodeFromString(SyncFile.serializer(), it.readText()) } }.getOrNull() }
            newest(files)
        }.getOrDefault(emptyList())
    }

    /** [old] with [topic] put in or changed at [now]. Only topics graded on this device are in this app's file. */
    fun withTopic(old: SyncFile?, device: String, topic: WritingTopic, now: Long): SyncFile {
        val items = (old?.items ?: emptyMap()) + (topic.id to SyncEntry(now, storeJson.encodeToJsonElement(WritingTopic.serializer(), topic)))
        return SyncFile(1, device, Brand.app.title, now, items, old?.gone ?: emptyMap())
    }

    /** Saves a grade for [topic] given in Review: its new [card] goes to this app's topics file. */
    suspend fun grade(context: Context, topic: WritingTopic, card: ReviewCard) = withContext(Dispatchers.IO) {
        runCatching {
            val s = settings(context) ?: return@runCatching
            val me = DeviceSync.device(context)
            val name = "topics-$me.json"
            val dir = VaultNotes.folder(context, s, ObsiFolder.of(s, "Sync"), true) ?: return@runCatching
            val f = dir.findFile(name)
            val old = f?.let { runCatching { context.contentResolver.openInputStream(it.uri)!!.bufferedReader().use { r -> storeJson.decodeFromString(SyncFile.serializer(), r.readText()) } }.getOrNull() }
            val text = storeJson.encodeToString(SyncFile.serializer(), withTopic(old, me, topic.copy(card = card), System.currentTimeMillis()))
            val out = f ?: dir.createFile("application/octet-stream", name) ?: return@runCatching
            context.contentResolver.openOutputStream(out.uri, "wt")!!.use { it.write(text.toByteArray()) }
        }
    }
}
