# The Obsi family

This is the shared section every Obsi README carries. Edit it here, then run `tools/ecosystem/apply.py`
on each README (see [README-for-plugins.md](README-for-plugins.md)). Only the part between the two markers is
copied. Image paths start with `./` so they work here; apply.py points them at the repo's own copy.
`<!--here:id-->` marks a row: in that member's README it becomes "you are here".

The family strip below is a second, smaller block for the top of a README, under the download link. apply.py
refreshes it wherever its markers are; put the markers in by hand the first time.

<!-- obsi-family:start -->
<p align="center">
  <a href="https://github.com/Virus7976/obsidian-web-clipper-YouTube-android-Private"><img src="./icons/obsitube.png" width="30" alt="ObsiTube"></a>
  <a href="https://github.com/Virus7976/obsiread"><img src="./icons/obsiread.png" width="30" alt="ObsiRead"></a>
  <a href="https://github.com/Virus7976/Obsi-Learn"><img src="./icons/obsilearn.png" width="30" alt="ObsiLearn"></a>
  <a href="https://github.com/Virus7976/Obsitime"><img src="./icons/obsitime.png" width="30" alt="ObsiTime"></a>
  &nbsp;&middot;&nbsp;
  <a href="https://community.obsidian.md/plugins/hours"><img src="./icons/hours.png" width="30" alt="Hours"></a>
  <a href="https://community.obsidian.md/plugins/clips"><img src="./icons/clips.png" width="30" alt="Clips"></a>
  <a href="https://community.obsidian.md/plugins/reel"><img src="./icons/reel.png" width="30" alt="Reel"></a>
  <a href="https://community.obsidian.md/plugins/spaced-writing"><img src="./icons/spaced-writing.png" width="30" alt="Spaced Writing"></a>
  <br><sub>Part of the <a href="#part-of-the-obsi-family">Obsi family</a>: four Android apps and four Obsidian plugins that share one vault.</sub>
</p>
<!-- obsi-family:end -->

<!-- obsi-ecosystem:start -->
## Part of the Obsi family

<p align="center"><img src="./banner.png" width="880" alt="Four Android apps and four Obsidian plugins around one Obsidian vault. ObsiTube, ObsiRead, ObsiLearn and ObsiTime write into Obsi/ and your daily notes. Spaced Writing, Reel, Clips and Hours read them. GitSync on Android and Obsidian Git on your computer keep the notes the same."></p>

**Four Android apps and four Obsidian plugins. One vault, in plain markdown.**
Each app writes its notes into its own folder under `Obsi/` in your Obsidian vault. The plugins read them on
your computer. Nothing runs on a server, and every part works on its own.

| | Name | What it does | Get it |
|:-:|---|---|---|
| <img src="./icons/obsitube.png" width="40" alt=""> | [**ObsiTube**](https://github.com/Virus7976/obsidian-web-clipper-YouTube-android-Private)<br><sub>Android app<!--here:obsitube--></sub> | Watch YouTube and films with the words on screen. Highlight what is said and keep it as a note. | [APK](https://github.com/Virus7976/obsidian-web-clipper-YouTube-android-Private/releases/latest) |
| <img src="./icons/obsiread.png" width="40" alt=""> | [**ObsiRead**](https://github.com/Virus7976/obsiread)<br><sub>Android app<!--here:obsiread--></sub> | Read web pages, books and PDFs in a clean reader. Highlight them and clip them to your vault. | [APK](https://github.com/Virus7976/obsiread/releases/latest) |
| <img src="./icons/obsilearn.png" width="40" alt=""> | [**ObsiLearn**](https://github.com/Virus7976/Obsi-Learn)<br><sub>Android app<!--here:obsilearn--></sub> | Your video courses from a folder, a NAS, Drive or a feed. Highlight what the teacher says. | [APK](https://github.com/Virus7976/Obsi-Learn/releases/latest) |
| <img src="./icons/obsitime.png" width="40" alt=""> | [**ObsiTime**](https://github.com/Virus7976/Obsitime)<br><sub>Android app<!--here:obsitime--></sub> | Track your time with one tap, rate how it went, and find it in your daily notes. | [APK](https://github.com/Virus7976/Obsitime/releases/latest) |
| <img src="./icons/hours.png" width="40" alt=""> | [**Hours**](https://github.com/Virus7976/Time-tracker-integration-)<br><sub>Obsidian plugin<!--here:hours--></sub> | The ObsiTime timer inside Obsidian. Start, stop, and read your days back like a diary. | [Plugin](https://community.obsidian.md/plugins/hours) |
| <img src="./icons/clips.png" width="40" alt=""> | [**Clips**](https://github.com/Virus7976/Obsi-Clips)<br><sub>Obsidian plugin<!--here:clips--></sub> | Puts the highlights that fit the note you are writing beside it, and brings back ones you forgot. | [Plugin](https://community.obsidian.md/plugins/clips) |
| <img src="./icons/reel.png" width="40" alt=""> | [**Reel**](https://github.com/Virus7976/2026-08-16_obsidian_plugin-movie-tracker_v1)<br><sub>Obsidian plugin<!--here:reel--></sub> | Tracks films and series. A film you watch in ObsiTube shows in its diary, with your quotes. | [Plugin](https://community.obsidian.md/plugins/reel) |
| <img src="./icons/spaced-writing.png" width="40" alt=""> | [**Spaced Writing**](https://github.com/Virus7976/obsidian-spaced-witing-repetition)<br><sub>Obsidian plugin<!--here:spaced-writing--></sub> | Spaced repetition by writing. The words and quotes you save in the apps come in too. | [Plugin](https://community.obsidian.md/plugins/spaced-writing) |

The four apps are built on one shared library, [obsi-core](https://github.com/Virus7976/obsi-core)<!--here:obsi-core-->: one look, one vault setup, one review.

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
