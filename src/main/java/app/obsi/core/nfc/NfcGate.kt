package app.obsi.core.nfc

/**
 * Keeps one tap from running twice. A tag left against the phone is found again whenever reading starts over: each
 * time an app screen comes back (after the "not set up" sheet, after Android hands the tap to the screen, after the
 * Tags screen stops writing). Those finds are the same tag still in the field, not a new tap, so a read of the same
 * hardware id is dropped while reading has only just started ([quietMs] after [armed]) or while that id was read a
 * moment ago ([sameMs]). Covers tags that are not set up too, so their sheet never comes back on its own. Pure, for
 * the tests; [NfcReader] keeps the one the app uses.
 */
class ReadGate(private val quietMs: Long = 1_500L, private val sameMs: Long = 2_500L) {
    private var armedAt = Long.MIN_VALUE / 2
    private var lastUid = ""
    private var lastAt = Long.MIN_VALUE / 2

    /** Reading (re)started at [now]. */
    @Synchronized fun armed(now: Long) { armedAt = now }

    /** A read that is used some other way (the Tags screen writing), so it still counts as the tag last seen. */
    @Synchronized fun saw(uid: String, now: Long) { if (uid.isNotBlank()) { lastUid = uid; lastAt = now } }

    /** True when the read of [uid] at [now] is a new tap; false for the same tag found again. */
    @Synchronized fun pass(uid: String, now: Long): Boolean {
        if (uid.isBlank()) return true
        val same = uid.equals(lastUid, ignoreCase = true)
        val again = same && (within(now, armedAt, quietMs) || within(now, lastAt, sameMs))
        lastUid = uid
        lastAt = now
        return !again
    }

    private fun within(now: Long, at: Long, ms: Long) = now >= at && now - at < ms
}

/** Small rules of the tap screens, pure for the tests. */
object NfcRules {
    /**
     * True when a tag that is not set up should get the "not set up" sheet: only once there is at least one tag set
     * up, so a hotel key, office badge or transit card never pops a sheet on a phone that does not use tags.
     */
    fun askUnknown(doc: NfcDoc): Boolean = doc.answerUnknown && doc.tags.isNotEmpty()

    /**
     * True when the tag holds something that is not this tag's Obsi id and not the id of any tag this phone knows: a
     * link, a contact, another app's data. Writing over it must be asked first.
     */
    fun holdsOther(read: TagRead, tagId: String, doc: NfcDoc): Boolean {
        if (read.empty) return false
        val id = read.obsiId ?: return true
        if (id == tagId) return false
        return doc.tags.none { it.id == id }
    }
}
