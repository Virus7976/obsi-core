package app.obsi.core.data

import kotlinx.serialization.Serializable

/**
 * One raw caption cue straight from YouTube.
 * [offs] holds the start of each spoken word, in seconds from [start]. Auto captions have it;
 * hand-made captions do not, and then the words are spread over the cue by their length.
 */
@Serializable
data class Cue(val start: Double, val dur: Double, val text: String, val offs: List<Double>? = null)

/** A readable line: several cues glued together so a sentence reads as one block. */
data class Line(val start: Double, val end: Double, val text: String)

@Serializable
data class Chapter(val start: Double, val title: String)

/**
 * [videoId] is the video these words were fetched for, checked against YouTube's own answer. Blank on a
 * transcript saved before 2.105 (not checked yet) and on words that belong to no video (a book, subtitles).
 */
@Serializable
data class TranscriptData(
    val lang: String = "",
    val auto: Boolean = false,
    val cues: List<Cue> = emptyList(),
    val videoId: String = "",
) {
    /** False when these words were fetched for another video. Blank (unchecked) passes. */
    fun isFor(id: String): Boolean = videoId.isBlank() || videoId == id
}

/**
 * A highlight is stored by time range, not by line number, so changing the
 * line length setting never breaks existing highlights.
 */
@Serializable
data class Highlight(
    val id: String,
    val startSec: Double,
    val endSec: Double,
    val text: String,
    val note: String = "",
    /** Index into [HighlightColors]. */
    val color: Int = 0,
    /** First and last word, by position in the transcript. -1 on highlights saved by version 1.0, which only know the time. */
    val w0: Int = -1,
    val w1: Int = -1,
    /** When it was made, in milliseconds. 0 on highlights from before review mode. */
    val createdAt: Long = 0L,
    /** Tags for this one highlight, without the #. They go into the note as #tags. */
    val tags: List<String> = emptyList(),
    /** How it is drawn: 0 a coloured fill, 1 an underline, 2 a wavy underline. */
    val style: Int = 0,
    /** The pictures the highlight goes around, as their links. They go into the note under the quote. */
    val pictures: List<String> = emptyList(),
    /**
     * Only a picture is highlighted, no words. [pictures] holds it. [w0] and [w1] are the first word after it,
     * so the highlight has a place in the text. It colours no words, and a tap on that word does not open it.
     */
    val picture: Boolean = false,
    /** What is going on around it and why it matters, written by AI once the book is done (see HighlightContext). Empty when none. */
    val about: String = "",
    /** Other highlights of the same book, video or lesson that this one clearly connects to, with why. */
    val links: List<HighlightLink> = emptyList(),
    /** A few words on what the highlight is about, like "Winston breaks up with Julia". Written by AI with [about]. */
    val headline: String = "",
    /** The colour AI thinks fits better, while you have not taken it: an index into [HighlightColors], -1 for none. */
    val colourIdea: Int = -1,
    /** The colour this had before AI changed it, so you can undo it: -1 when AI did not change it. */
    val colourWas: Int = -1,
    /** Who first said it, when it is a quote: a person, a show, a film. Null until found (see app.obsi.core.source.SourceFinder). */
    val source: QuoteSource? = null,
    /**
     * The full video this was cut from, when the highlight was made in a compilation or a clip. Null until found
     * (see app.obsi.core.source.SourceMapper). The note links to it at the second, next to the clip's own link.
     */
    val origin: ClipOrigin? = null,
)

/** A link from one highlight to another in the same item: its [id], and one sentence on why they connect. */
@Serializable
data class HighlightLink(val id: String, val why: String = "")

/**
 * The marker colours. In the note a colour is a coloured circle right after the opening marks.
 * New colours go at the end, because saved highlights remember a colour by its place in this list.
 */
data class HighlightColor(val name: String, val ui: Long, val emoji: String)

val HighlightColors = listOf(
    HighlightColor("Yellow", 0xFFF2C14E, "🟡"),
    HighlightColor("Red", 0xFFFF6B6B, "🔴"),
    HighlightColor("Green", 0xFF5BD98C, "🟢"),
    HighlightColor("Blue", 0xFF6AA8FF, "🔵"),
    HighlightColor("Purple", 0xFFB58CFF, "🟣"),
    HighlightColor("Orange", 0xFFF0A04B, "🟠"),
)

@Serializable
data class ClipMemo(
    val templateId: String,
    val name: String = "",
    val folder: String = "",
    val vault: String = "",
    val values: Map<String, String> = emptyMap(),
    val tags: List<String> = emptyList(),
)

@Serializable
data class Playlist(
    val id: String,
    val title: String,
    val listId: String = "",
    val videoIds: List<String> = emptyList(),
    val importedAt: Long = 0L,
    /** When a video in this playlist is watched to the end, it leaves the playlist. */
    val removeWhenWatched: Boolean = false,
    /** A folder holds playlists and other folders, never videos. See [PlaylistTree]. */
    val folder: Boolean = false,
    /** The id of the folder this sits in. Empty: at the top. */
    val parent: String = "",
    /** The video whose picture stands for this playlist. Empty: the first video's. */
    val cover: String = "",
    /** How the videos inside are shown: "" your order, or one of [PlaylistTree.VideoSorts]. */
    val sort: String = "",
)

@Serializable
data class TemplateProperty(
    val id: String,
    val name: String,
    val value: String = "",
    val type: String = "",
    /** A box for it opens before the note saves. The value is what the box starts with. */
    val ask: Boolean = false,
)

@Serializable
data class ClipTemplate(
    val id: String,
    val name: String,
    val behavior: String = "create",
    val noteNameFormat: String = "{{title}}",
    val path: String = "Clippings",
    val noteContentFormat: String = "{{content}}",
    val vault: String = "",
    val properties: List<TemplateProperty> = emptyList(),
    /** The vault note this came from. Picking that note again updates this template. */
    val source: String = "",
    /** The note is a Templater template. Its script is kept, so only plain lines are ever written back. */
    val templater: Boolean = false,
)

/** A palette made in the palette maker. */
@Serializable
data class CustomPalette(val id: String, val name: String, val seed: Long, val style: String = "tonal")

@Serializable
data class AppSettings(
    // look
    /** Purple, like Obsidian itself, so every Obsi app starts matching its icon and your vault. */
    val themePreset: String = "obsidian",
    /** When the look was last changed by hand, in this app or another Obsi app. The newest look wins. */
    val styleAt: Long = 0L,
    val customPalettes: List<CustomPalette> = emptyList(),
    /** Home tabs that are shown: add, library. */    val homeTabs: List<String> = listOf("add", "library", "playlists", "queue"),
    val libraryLayout: String = "list", // list | grid | compact
    val librarySort: String = "recent", // recent | added | title | author | highlights
    /** The library sort runs the other way. */
    val librarySortReversed: Boolean = false,
    val hideDone: Boolean = false,
    /** Which articles the library shows by how far you are: all, notdone, unread, reading, done. "" follows [hideDone]. */
    val libraryStatus: String = "",
    /** How playlists and folders are listed: "" your order, "az", "size" or "played". */
    val playlistSort: String = "",
    /** Bumped when new home tabs ship, so the tabs show up for people who changed the list. */
    val tabsVersion: Int = 0,
    /** Video ids waiting to play, in order. */
    val queue: List<String> = emptyList(),
    val pixelChar: String = "ghost", // ghost | heart | star | invader | off
    val customFontPath: String = "",
    val customFontName: String = "",
    val uiFontCustom: Boolean = false,
    val appearance: String = "auto", // auto | light | dusk | dark | oled
    val accentOverride: Long = 0L, // 0 = use the preset accent
    val widgetLook: String = "match", // match: the grey every Obsi widget shares | app: this app's own colours
    val motion: String = "lively", // calm | lively | playful
    val roundness: Float = 1f,
    // reading
    val readerFont: String = "serif", // serif | sans | system
    val readerFontSize: Float = 18f,
    val lineHeight: Float = 1.6f,
    val maxWidth: Float = 38f,
    val lineLength: Int = 1, // 0 short, 1 medium, 2 long
    /** The reader's own colours. "app" follows the app theme. */
    val readerTheme: String = "app",
    val fontWeight: Int = 400,
    /** The gap between paragraphs, as a part of one line. */
    val paragraphSpacing: Float = 1f,
    /** Extra room between letters, in em. */
    val letterSpacing: Float = 0f,
    /** How fast Listen reads, 1 is normal. */
    val listenRate: Float = 1f,
    /** The space at each side of the text, in dp. */
    val sideMargin: Int = 18,
    val justify: Boolean = false,
    val hyphenate: Boolean = true,
    /** A tap on the page shows or hides the bars. */
    val tapForBars: Boolean = true,
    /** The bars go away when you read down. */
    val hideBarsOnScroll: Boolean = true,
    /** The status bar goes too when the bars are hidden. */
    val fullScreenReading: Boolean = true,
    /** Pictures in articles. Off hides them all, for pages you would rather not see. */
    val showPictures: Boolean = true,
    /** Library covers to hide, by kind ([Covers]). A hidden cover shows the made tile instead. Empty hides none. */
    val hideCovers: List<String> = emptyList(),
    /** PDF pages shown dark. Null follows the app's own light or dark look. */
    val darkPdf: Boolean? = null,
    /** The quick buttons at the top of the reading screen's ⋮ menu, by key, in order. Null is the app's own pick. */
    val quickButtons: List<String>? = null,
    /** A small "12%" in the corner while the bars are hidden. */
    val showProgressHidden: Boolean = true,
    /** A link opens in a reading card in the app. Off opens your browser. */
    val linksInApp: Boolean = true,
    val pinPlayer: Boolean = true,
    val highlightActiveLine: Boolean = true,
    val autoScroll: Boolean = false,
    /** A tap on a word plays from it. Off: hold the word and pick Play here. */
    val tapWordToPlay: Boolean = false,
    val showTimestamps: Boolean = true,
    /** A new voice starts a new paragraph with a small mark: ">>" on YouTube, a dash or a name in subtitles. */
    val showSpeakers: Boolean = true,
    /** Look up a word: the Wikipedia picture shows above its summary. Off: words only. */
    val lookupPictures: Boolean = true,
    /** Look up a word: whatever is playing (a video, Listen, music) pauses while the lookup is open, and goes on after. */
    val lookupPauses: Boolean = true,
    // highlighting
    val highlighterEnabled: Boolean = true,
    val alwaysShowHighlights: Boolean = true,
    val highlightBehavior: String = "replace-content", // replace-content | keep-content
    val highlightColor: Int = 0, // the colour new highlights start with
    /** How new highlights are drawn: 0 fill, 1 underline, 2 wavy underline. */
    val highlightStyle: Int = 0,
    /**
     * Your own word for each highlight colour, in the order of [HighlightColors], like "idea" for Yellow. A blank or
     * missing one keeps the colour guide's job. See [ColourNames].
     */
    val colourNames: List<String> = emptyList(),
    /** A tap on the left or right edge of the page turns a page. */
    val tapToTurn: Boolean = false,
    /** In a book made of parts (a Bible's books, a novel's parts), the time left is to the end of the part, not the chapter. */
    val timeLeftInPart: Boolean = false,
    /** The volume keys turn pages while you read. */
    val volumeKeysTurn: Boolean = true,
    /** Screen brightness while reading, 0 to 1. Below 0 follows the phone. */
    val readerBrightness: Float = -1f,
    /** Auto scroll speed, in dp a second. */
    val autoScrollSpeed: Int = 30,
    /** Words a minute in speed reading. */
    val speedReadWpm: Int = 300,
    /** The chapter name on top and the page count at the bottom of the page while you read. */
    val pageInfo: Boolean = true,
    /** Read in pages: tap the sides or swipe to turn a whole page, no scrolling. */
    val pagedReading: Boolean = false,
    /** Keep the place you were really reading, so a jump away has a way back. */
    val autoBookmark: Boolean = true,
    val holdSelects: String = "word", // word | sentence | paragraph
    val highlightSyntax: String = "obsidian", // obsidian | plain
    val highlightFormat: String = if (app.obsi.core.Brand.app.timed) "> {text}\n> [{time}]({link})" else "> {text} [↗]({link})",
    val autoPlay: Boolean = true,
    /** Save a video's highlights to Obsidian by itself when it ends. Turned on when a vault is first linked, unless set by hand. */
    val autoClip: Boolean = false,
    /** True once "Save by itself" was switched by hand: linking a vault then leaves it as it is. */
    val autoClipTouched: Boolean = false,
    /** A clipped book or article puts new highlights and notes into its note by itself, a few seconds later. */
    val keepNotesUpdated: Boolean = true,
    /** How a highlight's AI context goes into the note: "box" (an info callout), "text" (a plain line) or "off". */
    val contextInNote: String = "box",
    /** A daily nudge with one old highlight. */
    val reviewReminder: Boolean = false,
    val reviewHour: Int = 9,
    /** Cards in one Review round. 0 means no limit. Not used since the Anki-style review. */
    val reviewBatch: Int = 5,
    /** Anki's daily limits: new highlights to start each day, and reviews each day. 0 means no limit. */
    val reviewNewPerDay: Int = 20,
    val reviewMaxPerDay: Int = 200,
    /** Review has its own tab at the bottom, with how many cards are ready. */
    val reviewTab: Boolean = true,
    /** Review hides a key word of each highlight, like a flashcard, until you tap Show. */
    val reviewRecall: Boolean = true,
    /** Playback waits while a note on a highlight is being typed. */
    val pauseWhileNoting: Boolean = true,
    /** A new highlight opens its note with the keyboard up, so you can say or type why right away. */
    val noteAfterHighlight: Boolean = false,
    val recentSearches: List<String> = emptyList(),
    // obsidian
    val saveBehavior: String = "addToObsidian", // addToObsidian | saveFile | copyToClipboard | share
    /** When the video is already in the vault, fill the save sheet from that note so you can add to it. */
    val prefillExisting: Boolean = true,
    /** Name notes like 2026-10-28_subject_description_v1. Off keeps the template's own name. */
    val nameSchema: Boolean = false,
    val nameSubject: String = "clipping",
    val recentSubjects: List<String> = emptyList(),
    val vaults: List<String> = emptyList(),
    val vault: String = "",
    val vaultFolderUri: String = "",
    /** Vault name -> folder the user picked, so the app can read tags, folders and notes. */
    val vaultFolders: Map<String, String> = emptyMap(),
    /** The one folder in the vault for all Obsi apps. Each app has its own folder inside it. */
    val obsiFolder: String = "Obsi",
    /** Save a backup of this app into the vault once a day (Obsi/<App>/Backup, newest 7 kept, no keys). */
    val autoBackup: Boolean = true,
    /** Keep the library the same on every device, through files in the vault (Obsi/<App>/Sync). */
    val deviceSync: Boolean = true,
    /** Sync with GitSync (obsidian/GitSync.kt): "on", "off", or "" for on when GitSync is installed and the vault is a git repo. */
    val gitSync: String = "",
    /** Settings › Sync: a quiet notification while GitSync syncs, then Synced or Not synced. */
    val syncNotice: Boolean = true,
    /** Settings › Sync: after a long gap, ask GitSync to pull before the app saves to a note. */
    val syncPullFirst: Boolean = true,
    /** Settings › Sync: ask GitSync to push once saving stops for [syncPushDelay] seconds. */
    val syncPushAfter: Boolean = true,
    /** Settings › Sync: seconds of quiet after a save before the push request (GitSyncPlan.PUSH_DELAYS). */
    val syncPushDelay: Int = 3,
    /** Settings › Sync: push unsent saves when the app leaves the screen. */
    val syncOnLeave: Boolean = true,
    /** Settings › Sync: pull when the app comes to the front, if no Obsi app asked lately. */
    val syncOnOpen: Boolean = true,
    /** Settings › Sync: the High priority app syncs when you unlock the phone (obsidian/SyncPlan.kt). */
    val syncOnUnlock: Boolean = true,
    /** Settings › Sync: minutes between timed syncs by the High priority app, while the screen is on; 0 for none. */
    val syncEveryMin: Int = 15,
    /** Settings › Sync: each app's sync priority by ObsiApp name: "high", "normal" or "off". Missing: SyncPlan.defaultPriority. */
    val syncPriority: Map<String, String> = emptyMap(),
    /** Quick note (quick/QuickNote.kt): the heading in today's daily note it goes under; "" for the end of the note. */
    val quickNoteHeading: String = "Notes",
    /** Quick note: each note starts with the time, like "- 14:05 the idea". */
    val quickNoteTime: Boolean = true,
    /** On a tablet or a wide screen, keep the app in a centred column instead of stretching it. */
    val centreWide: Boolean = true,
    /** Now and then a small pill slides out of a screen's ⋮ with what ObsiTime tracks (ui/TimePeek.kt). */
    val timePeek: Boolean = true,
    /** True once the first-run walk-through was finished or skipped. */
    val onboarded: Boolean = false,
    /** Ask again, each time the app opens, for a permission that is still off. */
    val askPermissions: Boolean = true,
    val recentTags: List<String> = emptyList(),
    /** The notes you saved highlights For lately (WritingFor), as vault paths, newest first. Every Obsi app shares them. */
    val writingFor: List<String> = emptyList(),
    /** Added to every clip, whatever the template says. */
    val autoTags: List<String> = emptyList(),
    /** Properties added to every clip. A template value that is already filled in wins. */
    val autoProps: List<TemplateProperty> = emptyList(),
    val templates: List<ClipTemplate> = emptyList(),
    val selectedTemplateId: String = "",
    val propertyTypes: Map<String, String> = emptyMap(),
    // playback + transcript
    val backgroundPlay: Boolean = true,
    val keepScreenOn: Boolean = true,
    /** Pause when the volume goes to zero, and carry on when it comes back. */
    val pauseOnMute: Boolean = true,
    /** Jump over parts of a video that viewers marked as a paid ad, a self-promo or a subscribe reminder (SponsorBlock). */
    val skipSponsors: Boolean = true,
    /**
     * Find the full video each part of a compilation or clip was cut from, by itself while the app is open:
     * "on", "wifi" (only on Wi-Fi) or "off" (only when you tap Find full video). See app.obsi.core.source.SourceMapper.
     */
    val findFullVideos: String = "on",
    // lock screen
    val lockScreen: Boolean = false,
    val lockStyle: String = "page", // page | cover | minimal
    val lockBackground: String = "black", // black | art | accent
    val lockAccent: String = "theme", // theme | white
    val lockTextSize: Float = 20f,
    val lockClock: Boolean = true,
    val lockClockSize: String = "small", // small | large
    val lockTitle: Boolean = true,
    val lockSeekBar: Boolean = true,
    val lockHighlight: Boolean = true,
    val lockFollow: Boolean = true,
    val lockKeepOn: Boolean = false,
    /** Start with the control panel dragged away, so only the text shows. */
    val lockHideControls: Boolean = false,
    val captionLang: String = "",
    // advanced: client versions can be changed here if YouTube ever rejects the built-in ones
    val androidClientVersion: String = "20.10.38",
    val iosClientVersion: String = "20.10.4",
    val vrClientVersion: String = "1.62.27",
    // updates
    val autoCheckUpdates: Boolean = true,
    val updateRepo: String = app.obsi.core.Brand.app.repo,
    val updateToken: String = "",
    val updateMirror: String = "",
    val ignoredVersion: String = "",
    val installMethod: String = "system", // system | shizuku | adb
    val lastUpdateCheck: Long = 0L,
    // settings shared with the other Obsi apps
    /** When a shared setting was last changed by hand, in any app. The newest one wins. */
    val settingsAt: Long = 0L,
    /** Share settings with the other Obsi apps. */
    val syncSettings: Boolean = true,
    /** Apps left out of sharing, by [app.obsi.core.ObsiApp] name. */
    val syncSkip: List<String> = emptyList(),
    /** Settings › Notifications › Wording: "varied" says reminders a different way each time, "plain" always the same. Shared by every Obsi app. */
    val noticeWording: String = "varied",
    /**
     * When each Obsi app last had its daily Review reminder armed, by ObsiApp name: the day (epoch day) it was armed,
     * or minus the day it was turned off. Shared, so the apps agree which one posts (ReviewText.poster). Written
     * without a settings stamp, and joined key by key (ReviewArmed.union), so it never overrides a real setting.
     */
    val reviewArmed: Map<String, Long> = emptyMap(),
) {
    /**
     * The vault name that has a folder behind it. A template may say "Liam's Git Vault" while the folder
     * was added as "LiamsGitSyncObsidian". With only one folder linked, that one is used.
     */
    fun linkedVault(name: String): String? =
        name.takeIf { vaultFolders.containsKey(it) } ?: vaultFolders.keys.singleOrNull()
}
