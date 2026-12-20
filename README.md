<p align="center"><img src="docs/ecosystem/icons/obsitube-large.png" width="64" alt=""> <img src="docs/ecosystem/icons/obsiread-large.png" width="64" alt=""> <img src="docs/ecosystem/icons/obsilearn-large.png" width="64" alt=""> <img src="docs/ecosystem/icons/obsitime-large.png" width="64" alt=""></p>

<h1 align="center">obsi-core</h1>

<p align="center">
  <b>The shared code under ObsiTube, ObsiRead, ObsiLearn and ObsiTime.</b><br>
  Each app is still its own app, with its own package, key and updates. Each one builds this code as its <code>:core</code> module.
</p>

<!-- obsi-ecosystem:start -->
## Part of the Obsi family

<p align="center"><img src="docs/ecosystem/banner.png" width="880" alt="Four Android apps and four Obsidian plugins around one Obsidian vault. ObsiTube, ObsiRead, ObsiLearn and ObsiTime write into Obsi/ and your daily notes. Spaced Writing, Reel, Clips and Hours read them. GitSync on Android and Obsidian Git on your computer keep the notes the same."></p>

**Four Android apps and four Obsidian plugins. One vault, in plain markdown.**
Each app writes its notes into its own folder under `Obsi/` in your Obsidian vault. The plugins read them on
your computer. Nothing runs on a server, and every part works on its own.

| | Name | What it does | Get it |
|:-:|---|---|---|
| <img src="docs/ecosystem/icons/obsitube.png" width="40" alt=""> | [**ObsiTube**](https://github.com/Virus7976/obsidian-web-clipper-YouTube-android-Private)<br><sub>Android app</sub> | Watch YouTube and films with the words on screen. Highlight what is said and keep it as a note. | [APK](https://github.com/Virus7976/obsidian-web-clipper-YouTube-android-Private/releases/latest) |
| <img src="docs/ecosystem/icons/obsiread.png" width="40" alt=""> | [**ObsiRead**](https://github.com/Virus7976/obsiread)<br><sub>Android app</sub> | Read web pages, books and PDFs in a clean reader. Highlight them and clip them to your vault. | [APK](https://github.com/Virus7976/obsiread/releases/latest) |
| <img src="docs/ecosystem/icons/obsilearn.png" width="40" alt=""> | [**ObsiLearn**](https://github.com/Virus7976/Obsi-Learn)<br><sub>Android app</sub> | Your video courses from a folder, a NAS, Drive or a feed. Highlight what the teacher says. | [APK](https://github.com/Virus7976/Obsi-Learn/releases/latest) |
| <img src="docs/ecosystem/icons/obsitime.png" width="40" alt=""> | [**ObsiTime**](https://github.com/Virus7976/Obsitime)<br><sub>Android app</sub> | Track your time with one tap, rate how it went, and find it in your daily notes. | [APK](https://github.com/Virus7976/Obsitime/releases/latest) |
| <img src="docs/ecosystem/icons/hours.png" width="40" alt=""> | [**Hours**](https://github.com/Virus7976/Time-tracker-integration-)<br><sub>Obsidian plugin</sub> | The ObsiTime timer inside Obsidian. Start, stop, and read your days back like a diary. | [Plugin](https://community.obsidian.md/plugins/hours) |
| <img src="docs/ecosystem/icons/clips.png" width="40" alt=""> | [**Clips**](https://github.com/Virus7976/Obsi-Clips)<br><sub>Obsidian plugin</sub> | Puts the highlights that fit the note you are writing beside it, and brings back ones you forgot. | [Plugin](https://community.obsidian.md/plugins/clips) |
| <img src="docs/ecosystem/icons/reel.png" width="40" alt=""> | [**Reel**](https://github.com/Virus7976/2026-08-16_obsidian_plugin-movie-tracker_v1)<br><sub>Obsidian plugin</sub> | Tracks films and series. A film you watch in ObsiTube shows in its diary, with your quotes. | [Plugin](https://community.obsidian.md/plugins/reel) |
| <img src="docs/ecosystem/icons/spaced-writing.png" width="40" alt=""> | [**Spaced Writing**](https://github.com/Virus7976/obsidian-spaced-witing-repetition)<br><sub>Obsidian plugin</sub> | Spaced repetition by writing. The words and quotes you save in the apps come in too. | [Plugin](https://community.obsidian.md/plugins/spaced-writing) |

The four apps are built on one shared library, [obsi-core](https://github.com/Virus7976/obsi-core) (you are here): one look, one vault setup, one review.

### How they work together

- **Highlight on the phone, use it at the desk.** Save a highlight in ObsiTube, ObsiRead or ObsiLearn. It lands in `Obsi/<App>/`. On your computer, **Clips** shows it beside the note you are writing.
- **Films go to Reel.** Watch a film in ObsiTube and keep a quote. **Reel** logs the day in its diary and shows your quotes on the film's page.
- **One timer, two screens.** Start a timer in ObsiTime. The entry goes into today's daily note, and **Hours** on your computer shows it running. Stop it on the computer and Hours asks Obsidian Git to push, so the phone has it when you open ObsiTime.
- **The timer peeks in every app.** While ObsiTime runs, ObsiTube, ObsiRead and ObsiLearn show it now and then. Tap it for Stop, Switch or Open ObsiTime.
- **One tap between apps.** Hold the bottom bar to switch apps, or swipe it sideways for the next one. A link shared to the wrong app is passed to the right one.
- **Set up once.** A new app offers "Set up like ObsiRead": the same vault and the same tags, in one tap. Your look, your saved words and your review are shared too.
- **Words you save, written about later.** A word saved in any app joins one vocabulary. **Spaced Writing** brings it into your list, and a review on either side sets the same next date.

### Sync

It is all plain markdown in your vault, so any sync that moves files works. With git, the apps and plugins
help each other:

- **On Android, [GitSync](https://play.google.com/store/apps/details?id=com.viscouspot.gitsync).** The apps ask GitSync to pull when one opens, and to push about 25 seconds after the last write. Four apps make one request. It turns itself on when the vault is a git repo (Settings › Obsidian › Git).
- **On your computer, [Obsidian Git](https://github.com/Vinzent03/obsidian-git).** Hours pushes a few seconds after you start or stop a timer.

How it avoids merge conflicts: [obsi-core/docs/gitsync.md](https://github.com/Virus7976/obsi-core/blob/main/docs/gitsync.md).
<!-- obsi-ecosystem:end -->

## What is here

- `Brand`: which app is running, its name, and words like "3 videos" or "3 articles".
- `link/Links`: sends a shared link to the app that reads it. A YouTube link goes to ObsiTube,
  any other web page to ObsiRead. So it does not matter which app you pick in the share menu.
- `link/Sources`: how two links are found to be the same video or page.
- `share/SharedHighlights`: each app hands its highlights to the others. Only an app signed with
  one of the Obsi keys can read them (`res/values/obsi_certs.xml`, Android 12 and up).
- `ui/ObsiApps`: the "Your Obsi apps" switcher, and the "From ObsiTube" style highlight rows.
- Shared screens and parts: `ui/Components`, `ui/Omni` (the quick switcher), `ui/SettingsParts`,
  `ui/Motion`, the vault index, templates, Templater, the note sender, the installers.

## How the apps get it

Each app repo has this repo as a git submodule in `core/`. GitHub builds use that pinned copy.
On the PC, the `obsi-core` folder next to the app repo is used instead, so one edit reaches all
the apps at once (see each app's `settings.gradle.kts`).

After a change here:

1. Build and test every app.
2. Commit and push this repo.
3. In each app repo: `git -C core pull origin main`, commit the new pin, and release.

## Tools

- `scripts/adopt.py` moves a file from one app into the core and fixes the app's imports.
- `scripts/patch.py` swaps exact text in a file and keeps its line endings.
- `tools/icons/render.py` makes an app's glass launcher icon.
- `tools/ecosystem/banner.py` draws the family banner and icons in `docs/ecosystem/`. `tools/ecosystem/apply.py`
  puts the shared "Part of the Obsi family" section into a README. See `docs/ecosystem/README-for-plugins.md`.
