package app.obsi.core.obsidian

import app.obsi.core.ObsiApp
import app.obsi.core.data.AppSettings

/**
 * When the Obsi apps ask GitSync to sync, and which app does the asking. Pure rules, no Android, so they can be
 * tested; [SyncTriggers] runs them. The choices live in [AppSettings] and travel with the shared settings, so one
 * change in any app changes them in every app.
 *
 * - **High** (ObsiTime by default): syncs when you unlock the phone, when you open it, and every few minutes while
 *   the screen is on. It keeps its widgets and notifications fresh with the app closed.
 * - **Normal**: syncs when you open it, and reads again whenever GitSync brings changes in. Never on a timer.
 * - **Off**: only when you tap Sync now.
 *
 * Every app still pushes its own saves (Push after saving), whatever its priority: a change made on the phone must
 * reach git.
 *
 * Battery: one ask per [GAP_MS] across all apps. The newest of this app's own ask and GitSync's last fetch
 * (.git/FETCH_HEAD, which any app's ask moves) is the clock, so a second app never asks right after the first.
 */
object SyncPlan {
    enum class Priority(val key: String, val label: String) {
        High("high", "High"), Normal("normal", "Normal"), Off("off", "Off");

        companion object {
            fun of(key: String?): Priority? = entries.firstOrNull { it.key == key }
        }
    }

    /** What started a sync. [Manual] is Sync now. */
    enum class Trigger { Unlock, Open, Tick, Manual }

    /** At most one ask in this long, across every Obsi app. */
    const val GAP_MS = 60_000L

    /** The choices for "Sync every", in minutes; 0 is off. Android may run a short one a little late. */
    val EVERY = listOf(0, 5, 15, 30, 60)

    fun everyLabel(min: Int): String = when {
        min <= 0 -> "Off"
        min < 60 -> "$min min"
        min == 60 -> "1 hour"
        else -> "${min / 60} hours"
    }

    /** The app that keeps the vault fresh when no app is open, unless you choose otherwise. */
    fun defaultPriority(app: ObsiApp): Priority = if (app == ObsiApp.Time) Priority.High else Priority.Normal

    fun priority(s: AppSettings, app: ObsiApp): Priority = Priority.of(s.syncPriority[app.name]) ?: defaultPriority(app)

    /** [s] with [app] set to [p]. A choice equal to the default is still written, so it sticks if the default moves. */
    fun withPriority(s: AppSettings, app: ObsiApp, p: Priority): AppSettings = s.copy(syncPriority = s.syncPriority + (app.name to p.key))

    /** Whether [trigger] may start a sync in an app of priority [p], by the switches in [s]. */
    fun allowed(trigger: Trigger, p: Priority, s: AppSettings): Boolean = when (trigger) {
        Trigger.Manual -> true
        Trigger.Open -> p != Priority.Off && s.syncOnOpen
        Trigger.Unlock -> p == Priority.High && s.syncOnUnlock
        Trigger.Tick -> p == Priority.High && s.syncEveryMin > 0
    }

    /**
     * True when this app should ask GitSync now. [lastAsk]: the newest of this app's last ask and GitSync's last fetch,
     * 0 for never. A clock set back (lastAsk in the future) counts as long ago.
     */
    fun shouldAsk(trigger: Trigger, p: Priority, s: AppSettings, lastAsk: Long, now: Long): Boolean {
        if (!allowed(trigger, p, s)) return false
        if (trigger == Trigger.Manual) return true
        return lastAsk <= 0L || now < lastAsk || now - lastAsk >= GAP_MS
    }

    /** Whether the unlock listener should run (it needs a quiet notification so Android keeps it). */
    fun listenForUnlock(s: AppSettings, p: Priority, gitSyncOn: Boolean): Boolean =
        gitSyncOn && p == Priority.High && s.syncOnUnlock

    /**
     * How the unlock listener runs. [Keeper.Service]: a foreground service with its quiet notice, so Android keeps
     * it. [Keeper.Quiet]: you swiped that notice away ([hidden]), so it never comes back: the app listens only while
     * Android keeps it in memory (the timer and opening the app catch up the rest). [Keeper.None]: not listening.
     */
    enum class Keeper { None, Service, Quiet }

    fun keeper(listen: Boolean, hidden: Boolean): Keeper = when {
        !listen -> Keeper.None
        hidden -> Keeper.Quiet
        else -> Keeper.Service
    }

    /** When the next timed sync is due, or null for none. */
    fun nextTick(s: AppSettings, p: Priority, gitSyncOn: Boolean, now: Long): Long? =
        if (gitSyncOn && allowed(Trigger.Tick, p, s)) now + s.syncEveryMin * 60_000L else null

    /**
     * Whether a timed sync that came due should ask. Only with the screen on: a phone in a pocket shows nothing,
     * and the unlock sync catches up the moment you look.
     */
    fun tickAsks(screenOn: Boolean): Boolean = screenOn
}
