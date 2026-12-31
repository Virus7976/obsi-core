package app.obsi.core.obsidian

/**
 * When the Obsi apps ask GitSync to sync, as pure rules, so the tests can pin them. See [GitSync] for the
 * part that talks to the phone, and docs/gitsync.md for what GitSync itself does with a request.
 *
 * Why the timing matters: GitSync only pulls into a clean working tree. When a note was changed and not yet
 * committed, its pull step skips ("Uncommitted changes exist") and the push step commits first, then rebases
 * on the remote; two edits to the same lines then stop on GitSync's conflict screen. So the apps pull while
 * the tree is clean (when they come to the front, before writing after a long gap), and push soon after a
 * burst of writes, before the desktop edits the same note.
 *
 * Times are wall-clock milliseconds. "Any app" times are the newest across the four Obsi apps, read through
 * the share door, so four apps writing at once make one request, not four.
 */
object GitSyncPlan {
    /** A pull is due when no Obsi app asked for a sync this long ago. */
    const val IDLE_MS = 10L * 60_000L

    /** Writes must stop for this long before the push request goes out, unless the Sync page says otherwise. */
    const val QUIET_MS = 25_000L

    /** The longest a write waits for a pull it asked for. Under a broadcast's 10 s limit. */
    const val WAIT_MS = 6_000L

    /** True when the apps should pull before writing. [lastRequestAny]: the newest request by any Obsi app, 0 for never. */
    fun pullDue(lastRequestAny: Long, now: Long, idleMs: Long = IDLE_MS): Boolean =
        lastRequestAny <= 0L || now < lastRequestAny || now - lastRequestAny >= idleMs

    /** What to do about writes not yet pushed. */
    sealed class Push {
        /** Nothing waits to be pushed, or a request made after the last write covers it. */
        data object None : Push()
        /** Writes are still coming: check again in [ms]. */
        data class Wait(val ms: Long) : Push()
        /** Quiet long enough: ask for a sync now. */
        data object Send : Push()
    }

    /**
     * The push step. [lastWriteAny]: the newest vault write by any Obsi app. [lastRequestAny]: the newest request
     * by any Obsi app. A request made after the last write covers it, because GitSync commits every change in the
     * folder, whichever app made it. [leaving]: the app is going to the background, so it sends without waiting
     * for quiet (the process may not live 25 s more).
     */
    fun push(lastWriteAny: Long, lastRequestAny: Long, now: Long, leaving: Boolean = false, quietMs: Long = QUIET_MS): Push {
        if (lastWriteAny <= 0L || lastRequestAny > lastWriteAny) return Push.None
        if (leaving) return Push.Send
        // A clock set back: the write counts as just made.
        val since = if (now < lastWriteAny) 0L else now - lastWriteAny
        return if (since >= quietMs) Push.Send else Push.Wait(quietMs - since)
    }

    /**
     * True when a write that asked for a pull at [requestedAt] may go ahead. GitSync sends nothing back, so the
     * sign is in the repo: libgit2 rewrites .git/FETCH_HEAD on every fetch ([fetchHeadAt], 0 when unknown), and
     * holds .git/index.lock while it changes the files ([locked]). Done when a fetch after the request is in and
     * the lock is gone, or when [waitedMs] reaches [maxMs] (offline, GitSync idle): the note is then written from
     * a fresh read, as always, so nothing is lost by going on.
     */
    fun pullDone(requestedAt: Long, fetchHeadAt: Long, locked: Boolean, waitedMs: Long, maxMs: Long = WAIT_MS): Boolean {
        if (waitedMs >= maxMs) return true
        // Storage times can be a second coarse: a fetch in the same second as the request counts.
        val fetched = fetchHeadAt > 0L && fetchHeadAt >= requestedAt - 1_000L
        return fetched && !locked
    }

    /**
     * How long after a request GitSync has to show it fetched, before the row says it did not answer. A big vault
     * on a slow network can take most of a minute to fetch, so 30 s cried wolf.
     */
    const val ANSWER_MS = 60_000L

    /** While GitSync shows it is at work (it holds .git/index.lock), the wait stretches to this. */
    const val BUSY_ANSWER_MS = 180_000L

    /**
     * "Not synced" shows only when GitSync has not synced for this long. A single request that went unanswered
     * soon after a good sync is not worth a notification: the next request (the next save, or opening the app)
     * carries the same changes.
     */
    const val STALE_MS = 30L * 60_000L

    const val NO_ANSWER = "GitSync did not answer. Open GitSync to wake it and sync."

    /**
     * Did GitSync act on a request made at [requestedAt]? Every sync starts with a fetch, which rewrites
     * .git/FETCH_HEAD ([fetchHeadAt], 0 when unknown). Android can stop GitSync so hard that the request wakes it
     * but its sync never starts: then FETCH_HEAD stays old.
     */
    fun answered(requestedAt: Long, fetchHeadAt: Long): Boolean = fetchHeadAt > 0L && fetchHeadAt >= requestedAt - 1_000L

    /** The newest of [times], 0 when none. */
    fun newest(vararg times: Long): Long = times.maxOrNull()?.coerceAtLeast(0L) ?: 0L

    /** On or off, from the setting: "on", "off", or "" for automatic (on when GitSync is installed and the vault is a git repo). */
    fun on(setting: String, installed: Boolean, vaultIsRepo: Boolean): Boolean = when (setting) {
        "on" -> installed
        "off" -> false
        else -> installed && vaultIsRepo
    }

    /**
     * The Sync page's line: what went wrong, else when GitSync last synced. [fetchHeadAt]: when .git/FETCH_HEAD
     * last changed (every GitSync sync starts with a fetch), 0 when unknown. [problem]: why the last request failed.
     */
    fun status(on: Boolean, vaultIsRepo: Boolean, lastRequestAny: Long, fetchHeadAt: Long, problem: String?, now: Long): String = when {
        problem != null -> problem
        !on && !vaultIsRepo -> "Your vault folder is not a git repo."
        !on -> "Pulls before the app saves, pushes after."
        pending(lastRequestAny, fetchHeadAt, now) -> "Syncing…"
        fetchHeadAt > 0L -> "Synced " + ago(now - fetchHeadAt)
        lastRequestAny > 0L -> "Last sync request " + ago(now - lastRequestAny)
        else -> "Pulls before the app saves, pushes after."
    }

    /** True while a request waits for GitSync: asked less than [ANSWER_MS] ago and no fetch since. */
    fun pending(lastRequestAny: Long, fetchHeadAt: Long, now: Long): Boolean =
        lastRequestAny > 0L && now >= lastRequestAny && now - lastRequestAny < ANSWER_MS && !answered(lastRequestAny, fetchHeadAt)

    /**
     * The short line for a screen that is not Settings (ObsiTime's time log): "Synced 2 min ago", "Syncing…",
     * "Not synced", or null when there is nothing to say yet.
     */
    fun shortLine(problem: Boolean, lastRequestAny: Long, fetchHeadAt: Long, now: Long): String? = when {
        problem -> "Not synced"
        pending(lastRequestAny, fetchHeadAt, now) -> "Syncing…"
        fetchHeadAt > 0L -> "Synced " + ago(now - fetchHeadAt)
        else -> null
    }

    /**
     * A "did not answer" left from an earlier request no longer holds once GitSync fetched after it (opened by
     * hand, or its own schedule): true when [problem] should be forgotten.
     */
    fun problemCleared(problem: String?, lastRequestAny: Long, fetchHeadAt: Long): Boolean =
        problem == NO_ANSWER && lastRequestAny > 0L && answered(lastRequestAny, fetchHeadAt)

    // ---------- what a request ends in ----------

    /** Where a request stands, read from the repo. */
    enum class Answer { Waiting, Synced, NoAnswer }

    /**
     * Where a request made at [requestedAt] stands after [waitedMs]. Synced once a fetch after it landed and
     * .git/index.lock is gone (the push step holds it). At [maxMs] a fetch that landed still counts as synced
     * (GitSync is busy pushing); no fetch is NoAnswer.
     */
    fun answer(requestedAt: Long, fetchHeadAt: Long, locked: Boolean, waitedMs: Long, maxMs: Long = ANSWER_MS, busy: Boolean = false): Answer {
        val fetched = answered(requestedAt, fetchHeadAt)
        return when {
            fetched && !locked -> Answer.Synced
            waitedMs < maxMs -> Answer.Waiting
            // GitSync was seen at work (index.lock) during the wait: give it longer before saying it did not answer.
            busy && waitedMs < BUSY_ANSWER_MS -> Answer.Waiting
            fetched -> Answer.Synced
            else -> Answer.NoAnswer
        }
    }

    /** The notification for a request, or null for none. [show]: "Show sync in notifications". */
    enum class Notice(val text: String) {
        Syncing("Syncing with GitSync…"),
        Synced("Synced"),
        NotSynced("Not synced. Tap to sync"),
    }

    /**
     * What an unanswered request does next. The first one asks GitSync once more, quietly: a request that lands
     * while GitSync is still busy with the last one can be dropped. A second one in a row shows "Not synced" only
     * when GitSync has not synced for [STALE_MS] ([fetchHeadAt]: the last fetch, 0 when unknown); otherwise the
     * app's own sync line says "Not synced" and nothing pops up.
     */
    enum class Missed { Retry, Notify, Quiet }

    fun missed(retried: Boolean, fetchHeadAt: Long, now: Long, staleMs: Long = STALE_MS): Missed = when {
        !retried -> Missed.Retry
        fetchHeadAt <= 0L || now < fetchHeadAt || now - fetchHeadAt >= staleMs -> Missed.Notify
        else -> Missed.Quiet
    }

    /** A sync that ran by itself (open, unlock, timer, saves) shows "Not synced" at most this often. */
    const val FAIL_GAP_MS = 4L * 60L * 60_000L

    /**
     * Whether a failed sync may show "Not synced" now. [manual]: you started it, so it always says how it went.
     * Else at most once per [gapMs] since [lastFailNoticeAt] (0 for never): unlocking the phone ten times with
     * GitSync asleep makes one notice, not ten. A clock set back counts as long ago.
     */
    fun failNotice(manual: Boolean, lastFailNoticeAt: Long, now: Long, gapMs: Long = FAIL_GAP_MS): Boolean =
        manual || lastFailNoticeAt <= 0L || now < lastFailNoticeAt || now - lastFailNoticeAt >= gapMs

    fun notice(show: Boolean, answer: Answer): Notice? = if (!show) null else when (answer) {
        Answer.Waiting -> Notice.Syncing
        Answer.Synced -> Notice.Synced
        Answer.NoAnswer -> Notice.NotSynced
    }

    /**
     * The two lines of "Not synced". [asleep]: GitSync is not on the phone's battery allowlist (battery
     * "Optimized"), so Android stops it and only a tap wakes it. Then the notice says how to stop that.
     */
    fun notSyncedLines(asleep: Boolean): Pair<String, String> =
        if (asleep) "GitSync is asleep. Tap to sync" to "Set GitSync's battery to Unrestricted to stop this."
        else Notice.NotSynced.text to "GitSync has not synced for a while."

    // ---------- one sync notice across the Obsi apps ----------

    /** The share door's call() method by which an Obsi app tells the others to take their sync notice away. Nothing else is sent. */
    const val CANCEL_METHOD = "syncNoticeCancel"

    /**
     * Whether this app tells the other Obsi apps to take their sync notice away, so the phone shows one at most.
     * [posted]: this app just showed [answer]. [requestedAt]: the request it answers, 0 when it is not a watched
     * request. [toldOthersFor]: the request this app last told the others for. [toldAt]: when another app last
     * told this one, 0 for never.
     *
     * A new "Syncing…" always tells. An answer tells again only when the others were not told for this request,
     * or one of them posted since. "Synced" tells even when this app shows nothing: their "Not synced" is over.
     */
    fun tellOthers(answer: Answer, posted: Boolean, requestedAt: Long, toldOthersFor: Long, toldAt: Long): Boolean {
        if (answer != Answer.Synced && !posted) return false
        if (answer == Answer.Waiting || requestedAt <= 0L) return true
        return toldOthersFor != requestedAt || toldAt >= requestedAt
    }

    /**
     * Whether the answer to a request made at [requestedAt] is still shown after another app took the notice
     * over at [toldAt] (0 for never). That app's newer request covers this one, so only "Synced" still shows:
     * it is good news for both.
     */
    fun showAfterTold(answer: Answer, requestedAt: Long, toldAt: Long): Boolean =
        answer == Answer.Synced || requestedAt <= 0L || toldAt < requestedAt

    /** "Synced" goes away by itself after this long. */
    const val SYNCED_TIMEOUT_MS = 4_000L

    /** "Syncing…" never outlives the answer check by much, even when the check itself dies with the app. */
    const val SYNCING_TIMEOUT_MS = BUSY_ANSWER_MS + 10_000L

    /** How often the answer check looks in the repo. */
    const val POLL_MS = 1_500L

    // ---------- the Sync page's knobs ----------

    /** "Push after saving": how long the apps wait for saving to stop, in seconds, and the words for it. */
    val PUSH_DELAYS = listOf(3 to "Right away", 30 to "After 30 s", 120 to "After 2 min")

    /** The words for a push delay in seconds. */
    fun pushDelayLabel(seconds: Int): String = PUSH_DELAYS.firstOrNull { it.first == seconds }?.second ?: "After $seconds s"

    /** The quiet the push waits for, from the setting in seconds. Kept between 1 s and 10 min. */
    fun quietMs(seconds: Int): Long = seconds.coerceIn(1, 600) * 1_000L

    /**
     * Whether a push check runs at all. [leaving]: the app just left the screen ("Sync when you leave the app");
     * otherwise it is the alarm or timer after a save ("Push after saving").
     */
    fun pushWanted(leaving: Boolean, pushAfterSave: Boolean, onLeave: Boolean): Boolean = if (leaving) onLeave else pushAfterSave

    /** The words for the on/off setting: "" automatic, "on", "off". */
    val MODES = listOf("" to "Automatic", "on" to "On", "off" to "Off")

    fun modeLabel(setting: String): String = MODES.firstOrNull { it.first == setting }?.second ?: "Automatic"

    /** "just now", "2 min ago", "3 h ago", "2 days ago". */
    fun ago(ms: Long): String {
        val min = ms.coerceAtLeast(0L) / 60_000L
        return when {
            min < 1 -> "just now"
            min < 60 -> "$min min ago"
            min < 48 * 60 -> "${min / 60} h ago"
            else -> "${min / (24 * 60)} days ago"
        }
    }
}
