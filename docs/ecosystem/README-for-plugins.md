# The ecosystem kit, for the plugins

Every Obsi README carries the same "Part of the Obsi family" section, so each app and plugin shows the whole
family and how it fits together. The apps have it (obsi-core, ObsiTube, ObsiRead, ObsiLearn, ObsiTime). This
page is for putting it into the four Obsidian plugins.

## What is in the kit

| File | What it is |
|---|---|
| `docs/ecosystem/ECOSYSTEM.md` | The section itself, between `<!-- obsi-ecosystem:start -->` and `<!-- obsi-ecosystem:end -->`, plus the small icon strip for the top of a README (`<!-- obsi-family:start/end -->`). Edit the words here. |
| `docs/ecosystem/banner.png` | The banner: the four apps on the left, the vault in the middle, the four plugins on the right, with labelled lines, and the sync strip. 1760 x 1000, shown at 880. A dark card with transparent corners, made to sit on GitHub's light and dark themes. |
| `docs/ecosystem/icons/<id>.png` | 96 px icons for the table and the strip. Apps: the real glass launcher tiles. Plugins: a round mark in the same glass. |
| `docs/ecosystem/icons/<id>-large.png` | The same, bigger (apps 256 px, plugins 192 px), for the icon at the top of a README. |
| `tools/ecosystem/members.json` | Every member: name, repo, store id, one line for the banner, one sentence for the table. |
| `tools/ecosystem/banner.py` | Draws the banner and every icon again from members.json and `banner.html`. `--check` also writes a light and a dark GitHub mock-up to look at. Needs Chrome and Pillow. |
| `tools/ecosystem/apply.py` | Puts the section into a README and copies the pictures into that repo's `docs/ecosystem/`. |

## Putting it into a plugin README

```bash
python C:/Users/jakeg/ow/<worker>/obsi-core/tools/ecosystem/apply.py <plugin>/README.md --self <id> --before "## Commands"
```

- `--self` marks the plugin's own row in the table with "you are here". Ids: `hours`, `clips`, `reel`, `spaced-writing`.
- The first time, the section goes just above the first line starting with `--before` (pick the heading it
  should sit above), or at the end. After that the markers are there, and a second run only replaces what is
  between them. Everything else in the README, line endings included, is left alone.
- The pictures are copied into `<plugin>/docs/ecosystem/` and linked by relative path, so they show on
  GitHub without obsi-core. Commit that folder with the README (by file name).
- For the icon strip at the top, put these two lines under the plugin's title and first line, then run
  apply.py again:

  ```
  <!-- obsi-family:start -->
  <!-- obsi-family:end -->
  ```

- A strong top, like the apps have: the plugin's large mark
  (`<p align="center"><img src="docs/ecosystem/icons/<id>-large.png" width="112" alt=""></p>`), the name as
  a centred `<h1>`, one bold line, then badges. Release badge style used by the apps:
  `https://img.shields.io/github/v/release/<owner>/<repo>?style=for-the-badge&label=release&color=7C4DFF&labelColor=000000`.
  For a plugin, the store's download count badge works too:
  `https://img.shields.io/badge/dynamic/json?url=https%3A%2F%2Fraw.githubusercontent.com%2Fobsidianmd%2Fobsidian-releases%2Fmaster%2Fcommunity-plugin-stats.json&query=%24%5B%22<id>%22%5D.downloads&label=downloads&style=for-the-badge&color=7C4DFF&labelColor=000000`
  (not tried here; check it renders before keeping it).
- Keep the plugin's own useful text under the top. Use a screenshot that is already in the repo; do not make new ones.

Note: Obsidian's plugin browser shows the README too, but it does not load relative images from the repo the
way GitHub does in every version. Check the plugin's page in Obsidian after the next release.

## The plugins

All four were in Obsidian's community plugins on 2026-12-20 (matched by `id` from manifest.json against
`obsidianmd/obsidian-releases/community-plugins.json`). All repos answered the GitHub API without a token,
so they are public.

| Plugin | id | Local folder | GitHub | Store page | How it uses the Obsi apps |
|---|---|---|---|---|---|
| Hours | `hours` | `C:/Users/jakeg/Documents/time-tracker-integration` | [Virus7976/Time-tracker-integration-](https://github.com/Virus7976/Time-tracker-integration-) | [community.obsidian.md/plugins/hours](https://community.obsidian.md/plugins/hours) | The desktop side of ObsiTime: the same lines in daily notes, the same `Obsi/ObsiTime/ObsiTime.md` settings. Pushes with Obsidian Git after a timer change (`src/core/sync.ts`). |
| Clips | `clips` | `C:/Users/jakeg/Documents/obsi-clips` | [Virus7976/Obsi-Clips](https://github.com/Virus7976/Obsi-Clips) | [community.obsidian.md/plugins/clips](https://community.obsidian.md/plugins/clips) | Reads the highlights ObsiTube, ObsiRead and ObsiLearn write; "Clips for this note" and a daily review. |
| Reel | `reel` | `C:/Users/jakeg/Documents/projects/2026-08-16_obsidian_plugin-movie-tracker_v1` | [Virus7976/2026-08-16_obsidian_plugin-movie-tracker_v1](https://github.com/Virus7976/2026-08-16_obsidian_plugin-movie-tracker_v1) | [community.obsidian.md/plugins/reel](https://community.obsidian.md/plugins/reel) | Reads ObsiTube's movie notes (`type: obsitube-movie`, `tmdb_id`): quotes on the film's page, viewings in the diary. ObsiTube borrows Reel's TMDB key (`core movie/ReelLink.kt`). |
| Spaced Writing | `spaced-writing` | `C:/Users/jakeg/Documents/obsidian-spaced-witing-repetition` | [Virus7976/obsidian-spaced-witing-repetition](https://github.com/Virus7976/obsidian-spaced-witing-repetition) | [community.obsidian.md/plugins/spaced-writing](https://community.obsidian.md/plugins/spaced-writing) | Reads the apps' vocabulary, `Obsi/Cards.md` quotes and picked highlights; shares reviews through `Obsi/<App>/Sync/` (same FSRS rules as core `ReviewCards`). |

Looked at and left out (no Obsi data): Excalidraw Hotkeys (`excalidraw-hotkeys`), Last Edited and Change Log
(`last-edited-change-log`), Sidebar Jump (`sidebar-jump`).

## Settings in the plugins

The apps show the plugins in Settings, under "Your Obsi apps" › "In Obsidian" (core `ui/ObsiApps.kt`,
`ObsidianPlugin`). The plugins could show the family the same way: a short "Obsi apps" group in each plugin's
settings tab with the four apps (icon, one line, a link to the latest APK). Spaced Writing already has a
"Obsi apps" settings group; extend that one rather than adding a second.

## Changing the family

1. Edit `tools/ecosystem/members.json` (and the table and flows in `ECOSYSTEM.md`, which are written by hand).
2. `python tools/ecosystem/banner.py --check`, and look at both mock-ups.
3. Run apply.py on every README again. Each run only touches its own markers.
4. If a plugin joins or leaves, change `ObsidianPlugin` in `ui/ObsiApps.kt` too.
