package app.obsi.core.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import java.io.File

/** Where you were in one item, and when you were there. */
@Serializable
data class SavedPlace(val sec: Double, val at: Long)

/**
 * The playing or reading place of every item, in its own small file. The place changes every few seconds
 * while something plays; writing it into the whole library (and its backup copy) each time cost a big
 * write per minute of listening, and woke everything that watches the library. Here a change writes a few
 * hundred bytes, at most once per [soonMillis]. The library takes the places in when it is read
 * ([mergeInto]) and carries them from then on, so this file only holds what the library file may lack.
 */
class PlaceStore(file: File) : JsonFileStore<Map<String, SavedPlace>>(file) {
    override val soonMillis: Long = 2_000L
    private val map: MutableMap<String, SavedPlace> by lazy { HashMap(readOrNull().orEmpty()) }

    override fun encode(value: Map<String, SavedPlace>) = storeJson.encodeToString(serializer, value)
    override fun decode(text: String) = storeJson.decodeFromString(serializer, text)

    /** Every place kept, by item id. Reads the file the first time; call it off the main thread then. */
    fun all(): Map<String, SavedPlace> = synchronized(this) { HashMap(map) }

    /** Keeps [sec] as the place in [id]. Written a moment later, with whatever else changed by then. */
    fun put(id: String, sec: Double, at: Long = System.currentTimeMillis()) {
        val now = synchronized(this) {
            map[id] = SavedPlace(sec, at)
            if (map.size > MAX) { val keep = trimmed(map, MAX); map.clear(); map.putAll(keep) }
            HashMap(map)
        }
        persistSoon(now)
    }

    /** Forgets the place in [id]: the library set it another way (start over, mark not done). */
    fun drop(id: String) {
        if (synchronized(this) { id !in map }) return
        prune { k, _ -> k != id }
    }

    /** Drops the places [keep] says no to (already in the library file, or the item is gone). */
    fun prune(keep: (String, SavedPlace) -> Boolean) {
        val now = synchronized(this) {
            val before = map.size
            map.entries.removeAll { !keep(it.key, it.value) }
            if (map.size == before) return
            HashMap(map)
        }
        persistSoon(now)
    }

    companion object {
        private val serializer = MapSerializer(String.serializer(), SavedPlace.serializer())

        /** The most places kept. The newest stay. */
        const val MAX = 1_000

        /** [m] with only its [max] newest places. Pure, for the tests. */
        fun trimmed(m: Map<String, SavedPlace>, max: Int): Map<String, SavedPlace> =
            if (m.size <= max) m else m.entries.sortedByDescending { it.value.at }.take(max).associate { it.key to it.value }

        /**
         * [items] with each newer place from [places] put in. [at] is when the item's own place was saved;
         * a place from the file wins only when it is newer. Items with nothing newer stay the same object.
         */
        fun <T> mergeInto(items: List<T>, places: Map<String, SavedPlace>, id: (T) -> String, at: (T) -> Long, apply: (T, SavedPlace) -> T): List<T> {
            if (places.isEmpty()) return items
            var changed = false
            val out = items.map { item ->
                val p = places[id(item)]
                if (p != null && p.at > at(item)) { changed = true; apply(item, p) } else item
            }
            return if (changed) out else items
        }
    }
}
