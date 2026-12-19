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

    /** A "Make private" that waits for a lock to be set up first: (kind, id). */
    val pendingMark = MutableStateFlow<Pair<String, String>?>(null)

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
        pendingMark.value = kind to id
        return false
    }

    fun makeNotPrivate(kind: String, id: String) = PrivateMarks.set(kind, id, false)
}
