# GitSync and the Obsi apps

How the Obsi apps work with [GitSync](https://github.com/ViscousPot/GitSync) (Android: `com.viscouspot.gitsync`)
so a vault kept in git hits fewer merge conflicts. The code is `obsidian/GitSync.kt` (talks to the phone) and
`obsidian/GitSyncPlan.kt` (the timing rules, tested in `GitSyncPlanTest`).

Everything below was read in GitSync's source at commit
[`0cd3c81`](https://github.com/ViscousPot/GitSync/tree/0cd3c812e24b8417225d1e77d00ffed17a7601d0) (2026-11-20),
plus its wiki. "Not in the source" means I looked and found nothing. "Inferred" means it follows from Android's
rules, not from GitSync's code.

## What GitSync offers another app

### The sync intent: a service, not a broadcast

- [`AndroidManifest.xml`](https://github.com/ViscousPot/GitSync/blob/0cd3c812e24b8417225d1e77d00ffed17a7601d0/android/app/src/main/AndroidManifest.xml):
  `.GitSyncService` is `exported="true"`, **no permission**, intent filter action `INTENT_SYNC`.
- [`GitSyncService.kt`](https://github.com/ViscousPot/GitSync/blob/0cd3c812e24b8417225d1e77d00ffed17a7601d0/android/app/src/main/kotlin/com/viscouspot/gitsync/GitSyncService.kt):
  on `INTENT_SYNC` it forwards to its Flutter background service with two optional extras:
  - `index` (int, `getIntExtra`): which repo ("container"), 0-based. Missing = the repo selected in GitSync.
  - `message` (string): the commit message for that sync. Missing = GitSync's own sync message.
- [`lib/main.dart`](https://github.com/ViscousPot/GitSync/blob/0cd3c812e24b8417225d1e77d00ffed17a7601d0/lib/main.dart)
  (`service.on(GitsyncService.INTENT_SYNC)`): runs `debouncedSync(index, forced: false)`, a normal sync.
  There is no "force" choice on this intent.
- The wiki agrees: [Custom Intent](https://gitsync.viscouspotenti.al/wiki/sync-options/background/custom-intent):
  `adb shell am startservice -n com.viscouspot.gitsync/.GitSyncService -a INTENT_SYNC`, optional `--ei index 1`;
  Tasker "Send Intent", target Service.
- **Nothing to turn on in GitSync.** The service is always exported; no setting gates it (not in the source,
  not in the wiki).
- `com.viscouspot.gitsync.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION` (seen on the F-Droid listing) is not a door
  for other apps. It is the signature permission AndroidX adds to any app that registers a not-exported
  receiver at run time. Nothing to use.

### What a sync does

From [`lib/gitsync_service.dart`](https://github.com/ViscousPot/GitSync/blob/0cd3c812e24b8417225d1e77d00ffed17a7601d0/lib/gitsync_service.dart)
(`debouncedSync`, `_sync`) and
[`rust/src/api/git_manager.rs`](https://github.com/ViscousPot/GitSync/blob/0cd3c812e24b8417225d1e77d00ffed17a7601d0/rust/src/api/git_manager.rs)
(libgit2 through `git2` 0.21):

1. Requests within 500 ms are joined. A request during a sync queues one more sync after it.
2. If a merge conflict is open, it stops ("Ongoing merge conflict").
3. **Pull** (`pull_changes_priv`): fetch, then fast-forward or a normal merge, **only when the working tree is
   clean**. With uncommitted changes it logs "Uncommitted changes exist" and skips the pull. A normal merge that
   conflicts fails with "Push your local changes first to trigger the merge conflict UI".
4. **Push** (`upload_changes`, `push_changes_priv`): stage everything, commit, push. When the remote is ahead
   (`REJECTED_NONFASTFORWARD`) it rebases the local commits on the remote. A rebase that hits the same lines
   stops on **GitSync's own conflict screen** (a notification opens it); you pick lines there, then it commits
   with `MERGE`.

So conflicts come from one thing: a note changed on the phone and on the computer since the last sync, on the
same lines. Two edits to different lines of a note rebase cleanly. Two appends at the very end of the same note
are the same lines to git, and conflict.

### What GitSync tells other apps

- **Nothing.** No broadcast back (no `sendBroadcast` in its Kotlin or Dart), no content provider, no result.
  Not in the source.
- The only sign is in the repo itself: libgit2 rewrites `.git/FETCH_HEAD` on every fetch (the code reads it,
  `find_reference("FETCH_HEAD")`), and holds `.git/index.lock` while it changes the index. The apps read both
  through the vault folder they already have.

### Sync when an app opens or closes

[`accessibilityEvent` in gitsync_service.dart](https://github.com/ViscousPot/GitSync/blob/0cd3c812e24b8417225d1e77d00ffed17a7601d0/lib/gitsync_service.dart):
GitSync's accessibility service sees which app is in front. Per repo you pick apps and turn on "Sync on app(s)
opened" and/or "Sync on app(s) closed" (both off by default, `storage.dart`). It then runs a normal sync.
Wiki: [App-based](https://gitsync.viscouspotenti.al/wiki/sync-options/background/app-based).
This works with the Obsi apps with no code at all, and it keeps GitSync's process alive (Android binds an
accessibility service), which also lets the intent above start every time.

### Package names

- Release (Google Play and F-Droid build the same `applicationId`): `com.viscouspot.gitsync`
  ([`android/app/build.gradle`](https://github.com/ViscousPot/GitSync/blob/0cd3c812e24b8417225d1e77d00ffed17a7601d0/android/app/build.gradle)).
- Debug: `com.viscouspot.gitsync.dev` (`applicationIdSuffix ".dev"`). Class names stay `com.viscouspot.gitsync.*`.
- Both are in core's manifest `<queries>`, so Android 11+ lets the apps see GitSync.

### Android's limit on starting GitSync (inferred)

`GitSyncService` is a plain background service. From Android 8, `startService` to an app that sits idle in the
background throws `IllegalStateException` in the caller. GitSync runs its Flutter service with
`isForegroundMode: false`, so after a minute in the background it is idle, unless its accessibility service is
on (bound by the system) or it was just used.

So the apps catch that and fall back to the path GitSync's own home-screen "Sync now" shortcut and widget use:
an explicit broadcast to `es.antonborri.home_widget.HomeWidgetBackgroundReceiver` (exported, from the
`home_widget` 0.9.2 package) with data `gitsync://sync-now`. Android delivers explicit broadcasts to idle apps.
GitSync's `backgroundCallback` (main.dart) runs a forced sync for it. This path is **not documented** by GitSync
and could change in a later version; it needs GitSync to have been opened once (that is when it registers the
callback).

## What the apps do

All in core, so ObsiTube, ObsiRead, ObsiLearn and ObsiTime share it.

- **Settings › Sync** (its own page, group "Your data"; search "sync", "git", "push", "pull" finds it). One choice
  for every Obsi app (shared settings): Sync with GitSync (Automatic / On / Off; Automatic = on when GitSync is
  installed and the vault folder has a `.git` folder at its top), Sync now with the last result, Open GitSync,
  Pull before saving, Push after saving (Right away = 3 s / After 30 s / After 2 min / Off), Sync when you leave
  the app, Sync when you open the app, Show sync in notifications. Fields: `AppSettings.gitSync`, `syncNotice`,
  `syncPullFirst`, `syncPushAfter`, `syncPushDelay`, `syncOnLeave`, `syncOnOpen`.
- **Pull when the app comes to the front**, if no Obsi app asked in the last 10 minutes. Never waits.
- **Pull before writing after a gap:** `GitSync.beforeWrite` in `Sender.update`, `SafTimeIo.process/create`
  (ObsiTime) and ObsiLearn's progress notes. After 10 minutes with no request, it asks and waits for a fetch to
  land (FETCH_HEAD newer than the request, no index.lock), at most 6 s, never on the main thread. The writer then
  reads the note fresh, as it always does, so a pull that is slower than 6 s still loses nothing.
- **Push after writing:** each vault write calls `GitSync.wrote`. When all four apps have been quiet for the
  "Push after saving" time, one request goes out. While the app is on screen a main-thread timer runs that check
  on time; an inexact `setAndAllowWhileIdle` alarm (no permission) is the back-up for a closed app and gets
  through Doze. The apps read each other's last write and request through the share door
  (`content://<app>.obsi/gitsync`): a request made after the newest write covers it, so four apps make one request.
- **Push when the app leaves the screen** with writes not yet sent.
- **Waking an idle GitSync (inferred from Android's rules, not tested on every version):** `startService` first.
  When Android refuses it (GitSync idle) and this app is on screen, the app binds to `GitSyncService`
  (`BIND_AUTO_CREATE`). GitSyncService's `onBind` returns null (read in its source), but the binding still holds
  GitSync's process at the client's standing, which takes GitSync's uid out of idle, so a retried `startService`
  (every 250 ms, up to 3 s) is allowed. The binding is let go when the answer check ends. With the app in the
  background, the bind cannot help (GitSync would inherit a background standing), so the widget broadcast goes
  out, now with `FLAG_RECEIVER_FOREGROUND`. That path goes through home_widget's job queue, which Android may hold.
- **Every request is watched and shown:** the app looks at FETCH_HEAD every 1.5 s for 30 s. A quiet notification
  (channel "Sync", low importance) says "Syncing with GitSync…", then "Synced" (gone after 4 s) or "Not synced.
  Tap to sync". The tap opens `GitSyncOpenActivity` (invisible), which opens GitSync and asks again 2 s later,
  as the page's Open GitSync does. Off in Settings › Sync, or by the notification permission.
  "Syncing…" and "Synced" show only for a sync you started (Sync now, the tap on "Not synced"). The syncs that run
  by themselves (open, unlock, the timer, around saves) are silent unless they fail, and a failure pops up at most
  once per 4 hours (`GitSyncPlan.failNotice`); the Sync page's line says "Not synced" every time.
- **Sync on unlock's own notice:** the foreground service that keeps the unlock listener alive posts one quiet
  notice per run. Swiped away (Android 14+), it is never posted again (`SyncPlan.Keeper.Quiet`): the service stops,
  and the app listens for the unlock only while Android keeps it in memory. Turning unlock sync off and on shows it
  once more.
- **One sync notice across the apps:** an app that posts "Syncing…" (or an answer, when another app posted since)
  calls `syncNoticeCancel` on each other app's share door, which takes theirs away. "Synced" calls it even with
  notices off. A request whose "did not answer" comes after another app took over stays quiet: the newer request
  covers it. Only the method name crosses; the share door checks the Obsi permission as for every call.
- **GitSync asleep:** with GitSync's battery on "Optimized" (not on the allowlist), Android refuses other apps'
  `startService` while GitSync is idle. On "Unrestricted" (`PowerManager.isIgnoringBatteryOptimizations(gitsync)`
  is true) the background-start limits do not apply to it. Settings › Sync then shows "Let GitSync sync on its own",
  and "Not synced" reads "GitSync is asleep. Tap to sync" with a "Battery setting" button; both open GitSync's app
  page in the phone's settings.
- **The page's line** reads FETCH_HEAD: "Synced 2 min ago", "Syncing…", or what went wrong. A "did not answer"
  clears itself once GitSync fetched later (opened by hand). ObsiTime's time log shows the short form in one line.

## Set-up for the person

1. Install GitSync, clone the vault repo, open GitSync once.
2. In GitSync, for the vault repo: if syncs do not start, turn on "Sync on app(s) opened" for one rarely-used
   app, or for the Obsi apps (this keeps GitSync's accessibility service on, and so GitSync awake). Optional.
3. Pick the same folder as the vault in the Obsi apps. The row turns itself on.

## Writers that rewrite more than they need to

Every writer goes through a fresh read and keeps your text; these still rewrite a whole file or lines on both
devices, which is where git can still conflict:

- `time/` daily notes: the front matter totals (numbers) change on every entry. Two devices tracking time on the
  same day both change the same `total` lines. Entry lines are line-scoped and fine.
- Notes that end in an appended list (`SourceFinder` source notes, ObsiTime regions at the end of a day note):
  two devices appending at the end of the same note touch the same spot.
- `source/SourceNotes.add` turns "\r\n" into "\n" for the whole note. A source note made on Windows comes back
  with every line changed, which conflicts with any edit on the computer. Worth fixing the way `Sender.update`
  does it (`ObsidianText.lineEnds`).
- `movie/MovieMarker` watchlist note (`WatchlistNote.markdown`) and the Reel settings note: rebuilt whole on each
  change, with an `updated:` day line.
- `obsidian/WeeklyNote`: rebuilt whole.
- `share/DeviceSync` and `share/ReviewShare` (`Obsi/<App>/Sync/*-<device>.json`): one file per device, so no
  conflict, but `storeJson` has `prettyPrint = false`: the whole file is one line, so every change stores the
  whole file again in git history.
- ObsiLearn `ProgressNotes` is the good example: it skips the write when only the front matter would change.
