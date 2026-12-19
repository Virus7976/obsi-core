package app.obsi.core.lock

import kotlinx.coroutines.flow.MutableStateFlow

/**
 * One private thing, as the Private place shows it. [group] is the heading it sits under ("Videos",
 * "Books"). [children] are the things inside it, shown under it (the videos of a private playlist):
 * they open like any item but are not themselves marked.
 */
class PrivateItem(
    val kind: String,
    val id: String,
    val title: String,
    val group: String,
    val subtitle: String = "",
    /** A picture link (http, file or content), or empty. */
    val thumb: String = "",
    val children: List<PrivateItem> = emptyList(),
    /** False for a thing that cannot be opened by itself (a folder): only its children open. */
    val opens: Boolean = true,
)

/** What the screens ask of the Private feature, and the app answers. */
object PrivateUi {
    /** An item tapped in the Private place. The app opens it, then sets this back to null. */
    val opening = MutableStateFlow<PrivateItem?>(null)

    /** A "Make private" that waits for a lock to be set up first: (kind, ids). One item, or many picked at once. */
    val pendingMark = MutableStateFlow<Pair<String, List<String>>?>(null)

    /**
     * "Make private" from a hold menu. With a lock already set up it is marked at once; without one, the
     * lock setup opens first (see AppLockGate) and the item is marked when it is done. Returns true when
     * it was marked now.
     */
    fun makePrivate(kind: String, id: String): Boolean {
        if (PrivateLock.setup.value.isSet) {
            PrivateMarks.set(kind, id, true)
            return true
        }
        pendingMark.value = kind to listOf(id)
        return false
    }

    /** [makePrivate] for many picked at once: one lock setup, then all are marked. True when marked now. */
    fun makePrivateAll(kind: String, ids: Collection<String>): Boolean {
        if (ids.isEmpty()) return true
        if (PrivateLock.setup.value.isSet) {
            PrivateMarks.setMany(kind, ids, true)
            return true
        }
        pendingMark.value = kind to ids.distinct()
        return false
    }

    fun makeNotPrivate(kind: String, id: String) = PrivateMarks.set(kind, id, false)
}
