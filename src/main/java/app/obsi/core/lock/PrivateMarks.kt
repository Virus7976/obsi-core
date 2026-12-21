package app.obsi.core.lock

import android.content.Context
import app.obsi.core.data.JsonFileStore
import app.obsi.core.data.storeJson
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import java.io.File

/**
 * One item marked private, or marked not private again. [kind] is what it is ("video", "playlist",
 * "channel", "article", "book", "course" ...), [id] its id in that app. A "Make not private" keeps the
 * entry with [on] false and a newer [at], so sync spreads the change instead of an old copy coming back.
 */
@Serializable
data class PrivateMark(val kind: String, val id: String, val on: Boolean = true, val at: Long = 0L) {
    val key: String get() = keyOf(kind, id)

    companion object {
        fun keyOf(kind: String, id: String) = "$kind:$id"
    }
}

/** The filtering rules, apart from the phone, so unit tests can run them. */
object PrivateRules {
    /** The keys ("kind:id") of everything private now. */
    fun hiddenKeys(marks: Collection<PrivateMark>): Set<String> = marks.filter { it.on }.mapTo(HashSet()) { it.key }

    /** [list] without the items whose id is private for [kind]. Keeps the order. */
    fun <T> shown(list: List<T>, hidden: Set<String>, kind: String, idOf: (T) -> String): List<T> {
        if (hidden.isEmpty()) return list
        val prefix = "$kind:"
        if (hidden.none { it.startsWith(prefix) }) return list
        return list.filter { PrivateMark.keyOf(kind, idOf(it)) !in hidden }
    }

    /**
     * Playlists and folders without the private ones, and without everything inside a private folder (else
     * those would show at the top, as if they had no folder).
     */
    fun playlists(all: List<app.obsi.core.data.Playlist>, hidden: Set<String>): List<app.obsi.core.data.Playlist> {
        if (hidden.none { it.startsWith("playlist:") }) return all
        val gone = HashSet<String>()
        all.filter { PrivateMark.keyOf("playlist", it.id) in hidden }.forEach { p ->
            gone += p.id
            if (p.folder) app.obsi.core.data.PlaylistTree.below(all, p.id).forEach { gone += it.id }
        }
        return all.filter { it.id !in gone }
    }

    /**
     * What screens leave out of their lists: everything private while Private is locked, nothing while it is
     * open ([revealed]), so private things sit in All with every action of a normal item.
     */
    fun inLists(hidden: Set<String>, revealed: Boolean): Set<String> = if (revealed) emptySet() else hidden

    /**
     * Sitting idle with Private open in the library: true locks it (the PIN is asked again), false only takes
     * private things out of the lists again. With the whole-app lock on, locking would cover the whole app in
     * the middle of a video, so it only hides them.
     */
    fun idleLocks(wholeApp: Boolean): Boolean = !wholeApp

    /** What a private item is called where the lock never reaches: the notification, the lock screen, widgets. */
    const val OUTSIDE_TITLE = "Private"

    /** [title] as shown outside the app: [OUTSIDE_TITLE] for a private item, open or locked. */
    fun outsideTitle(title: String, private: Boolean): String = if (private) OUTSIDE_TITLE else title

    /** The ids private for [kind]. */
    fun ids(hidden: Set<String>, kind: String): Set<String> {
        val prefix = "$kind:"
        return hidden.filter { it.startsWith(prefix) }.mapTo(HashSet()) { it.removePrefix(prefix) }
    }

    /** [set] for each of [ids]. */
    fun setMany(marks: List<PrivateMark>, kind: String, ids: Collection<String>, on: Boolean, now: Long): List<PrivateMark> =
        ids.distinct().fold(marks) { acc, id -> set(acc, kind, id, on, now) }

    /** [marks] with [kind]/[id] set to [on] at [now]. Turning off a mark that never existed adds nothing. */
    fun set(marks: List<PrivateMark>, kind: String, id: String, on: Boolean, now: Long): List<PrivateMark> {
        val key = PrivateMark.keyOf(kind, id)
        val old = marks.firstOrNull { it.key == key }
        if (old == null && !on) return marks
        if (old != null && old.on == on) return marks
        val mark = PrivateMark(kind, id, on, maxOf(now, (old?.at ?: 0L) + 1))
        return if (old == null) marks + mark else marks.map { if (it.key == key) mark else it }
    }

    /** Two copies of one mark from two phones: the one changed last wins, the same on every phone. */
    fun join(a: PrivateMark, b: PrivateMark): PrivateMark = when {
        a.at != b.at -> if (a.at > b.at) a else b
        else -> if (a.on) a else b
    }
}

/**
 * What is marked private in this app. One small file, private.json, in the app's own folder, so it is in
 * every backup; and one sync collection, so a phone that syncs the library hides the same things.
 */
object PrivateMarks {
    private class Store(file: File) : JsonFileStore<List<PrivateMark>>(file) {
        val state = MutableStateFlow(readOrNull().orEmpty())
        override fun encode(value: List<PrivateMark>) = storeJson.encodeToString(ListSerializer(PrivateMark.serializer()), value)
        override fun decode(text: String) = storeJson.decodeFromString(ListSerializer(PrivateMark.serializer()), text)
        fun edit(block: (List<PrivateMark>) -> List<PrivateMark>) {
            state.update(block)
            persist(state.value)
        }
    }

    @Volatile private var store: Store? = null
    private val _hidden = MutableStateFlow<Set<String>>(emptySet())

    /**
     * The keys ("kind:id") of everything private now, open or locked. Widgets, notifications, the vault, other
     * apps, the AI and hold menus use this. Screen lists use [inLists].
     */
    val hidden: StateFlow<Set<String>> = _hidden.asStateFlow()

    private val _inLists = MutableStateFlow<Set<String>>(emptySet())

    /**
     * What a screen leaves out of its lists now: [hidden] while Private is locked, nothing while it is open
     * ([PrivateLock.revealed]). Then private things show in All, search and folders like any other item, with
     * play, queue and every other action. Only for what is on screen in the app: never for a widget, a
     * notification or anything written out.
     */
    val inLists: StateFlow<Set<String>> = _inLists.asStateFlow()

    private fun setHidden(keys: Set<String>) {
        _hidden.value = keys
        refreshLists()
    }

    /** Works [inLists] out again. Called when marks change and when Private opens or locks. */
    internal fun refreshLists() { _inLists.value = PrivateRules.inLists(_hidden.value, PrivateLock.revealed.value) }

    /** Reads the file and joins sync. Called once by ObsiStart. */
    fun init(context: Context) {
        if (store != null) return
        val s = Store(File(context.applicationContext.filesDir, "private.json"))
        store = s
        setHidden(PrivateRules.hiddenKeys(s.state.value))
        app.obsi.core.share.DeviceSync.add(
            app.obsi.core.share.DeviceSync.Collection(
                name = "private",
                serializer = PrivateMark.serializer(),
                idOf = { it.key },
                current = { s.state.value },
                replace = { list -> s.edit { list }; setHidden(PrivateRules.hiddenKeys(s.state.value)) },
                changes = s.state,
                edit = { step -> s.edit(step); setHidden(PrivateRules.hiddenKeys(s.state.value)) },
                combine = { newer, older -> PrivateRules.join(newer, older) },
            ),
        )
    }

    fun isPrivate(kind: String, id: String): Boolean = PrivateMark.keyOf(kind, id) in _hidden.value

    /** Marks one item private, or not private. */
    fun set(kind: String, id: String, on: Boolean) {
        val s = store ?: return
        s.edit { PrivateRules.set(it, kind, id, on, System.currentTimeMillis()) }
        setHidden(PrivateRules.hiddenKeys(s.state.value))
    }

    /** Marks many items private, or not private, in one write. */
    fun setMany(kind: String, ids: Collection<String>, on: Boolean) {
        val s = store ?: return
        if (ids.isEmpty()) return
        s.edit { PrivateRules.setMany(it, kind, ids, on, System.currentTimeMillis()) }
        setHidden(PrivateRules.hiddenKeys(s.state.value))
    }

    /** The ids private for [kind]. */
    fun ids(kind: String): Set<String> = PrivateRules.ids(_hidden.value, kind)

    /** How many things are private. */
    fun count(): Int = _hidden.value.size

    /** Every private item, as (kind, id). */
    fun all(): List<Pair<String, String>> = _hidden.value.map { it.substringBefore(':') to it.substringAfter(':') }

    /** Makes everything normal again. Used when the lock is turned off. */
    fun clearAll() {
        val s = store ?: return
        val now = System.currentTimeMillis()
        s.edit { list -> list.map { if (it.on) it.copy(on = false, at = maxOf(now, it.at + 1)) else it } }
        setHidden(emptySet())
    }
}

/** [this] without the items private for [kind]. For code that is not a screen: widgets, search, counts. */
fun <T> List<T>.withoutPrivate(kind: String, idOf: (T) -> String): List<T> =
    PrivateRules.shown(this, PrivateMarks.hidden.value, kind, idOf)
