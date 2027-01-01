package app.obsi.core.time

import app.obsi.core.time.TimeDates.DAY
import java.time.LocalDateTime

/** How the store reaches the vault. Paths are vault-relative, with "/". */
interface TimeIo {
    /** The text of a file, or null when it does not exist. Throws when it exists but cannot be read. */
    fun read(path: String): String?
    /** Changes an existing file from a fresh read. Writes nothing when [fn] gives the same text. */
    fun process(path: String, fn: (String) -> String)
    /** Makes a file (and its folders). */
    fun create(path: String, text: String)
    /** Markdown files at or under a folder ("" = the whole vault). */
    fun list(folder: String): List<String>
    /** Last change time in ms, or 0. */
    fun mtime(path: String): Long
    /** Size in bytes, or -1 when not known. With [mtime] it tells that a file read before has not changed. */
    fun size(path: String): Long = -1L
    /** Deletes a file. True when it is gone (or was never there); false when this vault cannot delete. */
    fun delete(path: String): Boolean = false
}

class StoreEnv(
    val io: TimeIo,
    val fmt: DateFormatter = PlainFormatter,
    val device: () -> String,
    /** The daily notes settings from Obsidian (before the shared overrides). */
    val daily: () -> DailyConfig,
    /** Core Templates' date and time formats. */
    val templateFormats: () -> Pair<String, String> = { "" to "" },
    val clock: () -> LocalDateTime = { LocalDateTime.now() },
    val rand: () -> Double = { Math.random() },
    val zone: String = "",
    /**
     * A git conflict of ours was merged in this file ([TimeConflict]); the entries it held, each kept once. Show
     * [TimeConflict.mergedText] quietly (a snackbar), once.
     */
    val onConflictMerged: (path: String, entries: Int) -> Unit = { _, _ -> },
    /** Where the store keeps what it knew of each time file before a merge (see [Before]). In memory when not given. */
    val memo: TimeMemo = MapTimeMemo(),
)

/** Where entries for a date live. */
data class Source(val path: String, val dayHeadings: Boolean)

data class Started(val entry: Entry, val ended: DayEntry?)

/** A change to an entry: null fields stay as they are. [clearEnd] and [clearRating] set those to none. */
data class Edit(
    val path: String? = null,
    val start: Int? = null,
    val end: Int? = null,
    val clearEnd: Boolean = false,
    val rating: Int? = null,
    val clearRating: Boolean = false,
    val note: String? = null,
)

data class FileEntries(val path: String, val dayHeadings: Boolean, val entries: List<Entry>)

data class Moved(val moved: Int, val kept: Int)

data class ConflictCopy(val copy: String, val original: String)

/**
 * Storage: where entries live (daily note, month file or year file), and every change made to them.
 * Pure apart from the [TimeIo] it is given, so the whole thing runs in tests on an in-memory vault. (store.ts)
 *
 * Every write is a fresh read of the file and a line-level change inside our region (or our keys), done
 * through [TimeIo.process], so nothing else in the note changes, ever. Each change is checked before it is
 * written ([TimeSafety]): one that would drop or alter the person's text is refused. Writes run one at a time.
 */
class TimeStore(private val env: StoreEnv) {
    @Volatile var shared: TimeSettings = TimeShared.DEFAULT
        private set
    @Volatile var rows: List<PathRow> = emptyList()
        private set
    @Volatile var aliases = Aliases()
        private set
    /** Paths seen in entries this session, by key. */
    val seen = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val lock = Any()

    /** Parsed Waiting and archive files, by path; good while the file's time and size stay the same. */
    private val files = java.util.concurrent.ConcurrentHashMap<String, FileIndex>()
    /** Entries in the git conflicts the last write merged, or -1 (see [resolved]). */
    @Volatile private var lastMerge = -1

    /**
     * The vault, through which every write also forgets that file's parse, and is checked: a change that would
     * drop or alter a line that is not ours is not made ([TimeSafety.keepsTheirText]; the settings file is ours
     * alone). Front matter keys count as ours only with our prefix.
     */
    private val io = object : TimeIo {
        override fun read(path: String): String? = env.io.read(path)?.also { noteRead(path, it) }
        override fun process(path: String, fn: (String) -> String) {
            var merged = -1
            var memo: Before? = null
            try {
                env.io.process(path) { t ->
                    // A git conflict of ours is merged first, so no write keeps or copies its markers.
                    val r = resolved(path, t)
                    merged = r?.entries ?: -1
                    lastMerge = merged
                    val next = fn(r?.text ?: t)
                    if (path != TimeShared.SHARED_PATH && !TimeSafety.keepsTheirText(t, next, ::ownKey)) {
                        throw UnsafeWriteException("ObsiTime did not change $path: the change would have touched your own text.")
                    }
                    if (tracked(path)) {
                        // A change from outside since the last look (a pull) is now taken in: the merged lines are
                        // what both devices share. Our own change moves only mine.
                        val m = env.memo.get(path)
                        val kept = if (m != null && TimeConflict.timeLines(t) == m.mine) m.base else null
                        memo = Before(kept ?: TimeConflict.timeLines(r?.text ?: t), TimeConflict.timeLines(next))
                    }
                    next
                }
                memo?.let { runCatching { env.memo.set(path, it) } }
            } finally { files.remove(path) }
            if (merged >= 0) runCatching { env.onConflictMerged(path, merged) }
        }
        override fun create(path: String, text: String) = try { env.io.create(path, text) } finally { files.remove(path) }
        override fun list(folder: String) = env.io.list(folder)
        override fun mtime(path: String) = env.io.mtime(path)
        override fun size(path: String) = env.io.size(path)
        override fun delete(path: String) = try { env.io.delete(path) } finally { files.remove(path) }
    }

    companion object {
        const val WAITING_PATH = "Obsi/ObsiTime/Waiting.md"
        /** Archive files are "<folder>/Imported from <Source>.md": read for every date, never written by tracking. */
        const val ARCHIVE_PREFIX = "Imported from "
        /** The region an import goes in. */
        const val IMPORT_DEVICE = "import"
        private val FILE_UNSAFE = Regex("""[\\/:*?"<>|#^\[\]]+""")
        private val DAY_LINE = Regex("""^#{1,6}$WS+(\d{4}-\d{2}-\d{2})$WS*$""")
        private val HOURS_OPEN = Regex("""^$WS*%%$WS*hours$WS""")
        private val HEADING_START = Regex("""^#{1,6}$WS""")
        private val HEADING_HASHES = Regex("""^#+$WS+""")
        private val CONFLICT = Regex("""^(.*)\.sync-conflict-[\w-]+\.md$""")
        private val NUMBER = Regex("""^-?\d+(\.\d+)?$""")
    }

    val device: String get() = TimeDoc.cleanDevice(env.device())

    /** A front matter key the totals may write: one with our prefix (any key when the prefix is empty). */
    private fun ownKey(key: String): Boolean = shared.keyPrefix.isEmpty() || key.startsWith(shared.keyPrefix)

    fun now(): LocalDateTime = env.clock()

    fun nowPoint(): Now = point(now())

    private fun point(d: LocalDateTime) = Now(TimeDates.ymd(d), TimeDates.minuteOf(d))

    private fun <T> serial(fn: () -> T): T = synchronized(lock) { fn() }

    // ------------------------------------------------------------ Settings file

    fun loadShared() {
        val text = io.read(TimeShared.SHARED_PATH)
        shared = if (text == null) TimeShared.DEFAULT else TimeShared.readShared(text)
        rows = if (text == null) emptyList() else TimeShared.readRows(text)
        aliases = Aliases(rows)
        // Once a session, when the vault is set up: the file that lets git merge time files by itself.
        if (text != null && !attributesChecked) { attributesChecked = true; ensureGitAttributes() }
    }

    @Volatile private var attributesChecked = false

    /** Takes settings and rows already read (from a cache), so the first screen needs no file read. */
    fun adopt(s: TimeSettings, r: List<PathRow>) {
        shared = s
        rows = r
        aliases = Aliases(r)
    }

    /** Changes the settings file by line (made when missing). */
    fun editShared(fn: (Lines) -> Unit) {
        serial {
            val exists = io.read(TimeShared.SHARED_PATH) != null
            if (!exists) {
                var base = shared
                if (env.zone.isNotEmpty()) base = base.copy(devices = base.devices + (device to env.zone))
                io.create(TimeShared.SHARED_PATH, TimeShared.newSharedFile(base))
            }
            io.process(TimeShared.SHARED_PATH) { t ->
                val l = Lines(t)
                fn(l)
                l.toString()
            }
        }
        loadShared()
    }

    /** Sets one setting: [change] gives the new settings, [field] names the one that changed. */
    fun setSetting(field: String, change: (TimeSettings) -> TimeSettings) {
        val next = change(shared)
        editShared { l -> TimeShared.setShared(l, field, next) }
    }

    /** Records this device's time zone in the settings file once. */
    fun noteZone() {
        val z = env.zone
        if (z.isEmpty() || shared.devices[device] == z) return
        if (io.read(TimeShared.SHARED_PATH) == null) return
        setSetting("devices") { it.copy(devices = it.devices + (device to z)) }
    }

    /**
     * This device takes a new name (store.ts renameDevice): its place in `devices` moves from [from] to [to], and
     * so does the totals writer when it was this device. Else the old name would stay "seen" and could be picked
     * to write the totals with no device left to write them. Call it before the new name is in use. Nothing when
     * the names clean to the same one or there is no settings file.
     */
    fun renameDevice(from: String, to: String) {
        val old = TimeDoc.cleanDevice(from)
        val next = TimeDoc.cleanDevice(to)
        if (next == old || io.read(TimeShared.SHARED_PATH) == null) return
        loadShared()
        val devices = LinkedHashMap<String, String>()
        for ((k, v) in shared.devices) if (TimeDoc.cleanDevice(k) != old) devices[k] = v
        devices[next] = env.zone.ifEmpty { shared.devices[old].orEmpty() }
        val writer = TimeDoc.cleanDevice(shared.totalsWriter) == old
        val s = shared.copy(devices = devices, totalsWriter = if (writer) next else shared.totalsWriter)
        editShared { l ->
            TimeShared.setShared(l, "devices", s)
            if (writer) TimeShared.setShared(l, "totalsWriter", s)
        }
    }

    fun rowMap(): Map<String, PathRow> = rows.associateBy { TimePaths.keyOf(it.path) }

    fun row(path: String): PathRow = rowMap()[TimePaths.keyOf(path)] ?: PathRow.empty(path)

    fun saveRow(row: PathRow) = editShared { l -> TimeShared.setRow(l, row) }

    /**
     * Renames a path (or merges it into one that exists). The old name becomes an alias, so old entries
     * count under the new name; their text is not changed. Rows under the old path move with it.
     */
    fun rename(from: String, to: String) {
        val a = TimePaths.cleanPath(from)
        val b = TimePaths.cleanPath(to)
        if (a.isEmpty() || b.isEmpty() || TimePaths.keyOf(a) == TimePaths.keyOf(b)) return
        editShared { l ->
            val rs = TimeShared.readRows(l)
            val target = rs.firstOrNull { TimePaths.keyOf(it.path) == TimePaths.keyOf(b) } ?: PathRow.empty(b)
            val old = rs.firstOrNull { TimePaths.keyOf(it.path) == TimePaths.keyOf(a) }
            val next = target.copy(
                colour = target.colour.ifEmpty { old?.colour.orEmpty() },
                keywords = (target.keywords + old?.keywords.orEmpty()).distinct(),
                aliases = (target.aliases + old?.aliases.orEmpty() + a).distinct().filter { TimePaths.keyOf(it) != TimePaths.keyOf(b) },
            )
            if (old != null) TimeShared.removeRow(l, a)
            TimeShared.setRow(l, next)
            // Children keep their colour and keywords under the new parent.
            for (r in rs) {
                if (TimePaths.keyOf(r.path) == TimePaths.keyOf(a) || !TimePaths.isUnder(r.path, a)) continue
                TimeShared.removeRow(l, r.path)
                TimeShared.setRow(l, r.copy(path = b + r.path.substring(a.length)))
            }
        }
    }

    // ------------------------------------------------------------ Where things live

    fun dailyConfig(): DailyConfig {
        val s = shared
        val d = env.daily()
        return DailyConfig(
            folder = s.dailyFolder.ifEmpty { d.folder },
            format = s.dailyFormat.ifEmpty { d.format }.ifEmpty { "YYYY-MM-DD" },
            template = s.dailyTemplate.ifEmpty { d.template },
            source = d.source,
        )
    }

    fun place(dayHeadings: Boolean) = Place(if (dayHeadings) "" else shared.dailyHeading, dayHeadings, !shared.listEntries)

    fun sourceFor(date: String, mode: StorageMode = shared.storage): Source {
        val f = shared.folder.trimEnd('/')
        return when (mode) {
            StorageMode.Month -> Source("$f/${env.fmt.format(date, shared.monthName)}.md", true)
            StorageMode.Year -> Source("$f/${env.fmt.format(date, shared.yearName)}.md", true)
            StorageMode.DailyNote -> Source(DailyNote.dailyPath(date, dailyConfig(), env.fmt), false)
        }
    }

    fun dailyPathFor(date: String): String = DailyNote.dailyPath(date, dailyConfig(), env.fmt)

    /** The date of a daily note path, or null. */
    fun dateOf(path: String): String? = DailyNote.dateOfDaily(path, dailyConfig(), env.fmt)

    /** The archive file for imports from [source]: "Obsi/ObsiTime/Imported from WorkingHours.md". */
    fun archivePath(source: String): String {
        val name = source.replace(FILE_UNSAFE, " ").replace(Regex("""$WS+"""), " ").jsTrim().ifEmpty { "another app" }
        return shared.folder.trimEnd('/') + "/" + ARCHIVE_PREFIX + name + ".md"
    }

    /** True for an archive file: right in the settings folder, named "Imported from" something. */
    fun isArchive(path: String): Boolean {
        val pre = shared.folder.trimEnd('/') + "/" + ARCHIVE_PREFIX
        if (!path.startsWith(pre) || !path.endsWith(".md") || path.length <= pre.length + 3) return false
        return !path.substring(pre.length).contains('/') && !CONFLICT.matches(path)
    }

    /** Forgets every parsed file, so the next read takes each from the vault again. */
    fun clearCache() = files.clear()

    /**
     * The note with its git conflicts of ours merged ([TimeConflict]), or null when it has none. Only for our
     * own files; never the settings file.
     */
    private fun resolved(path: String, text: String): Resolved? {
        if (path == TimeShared.SHARED_PATH || !isOurs(path)) return null
        val before = runCatching { env.memo.get(path) }.getOrNull()
        if (!TimeConflict.mayHaveConflict(text, before)) return null
        return TimeConflict.resolveConflicts(text, dateOf(path).orEmpty(), before)
    }

    /** A time file whose entry lines are kept in the memo (see [Before]). */
    private fun tracked(path: String): Boolean = path != TimeShared.SHARED_PATH && isOurs(path)

    /**
     * A read of one of our files. The first look keeps its entry lines as both base and mine. A change from
     * outside with nothing to merge is taken in at once; one with something to merge keeps the old memo until
     * the merge is written ([TimeIo.process]), so the merge is settled against what was there before it.
     */
    private fun noteRead(path: String, text: String) {
        if (!tracked(path)) return
        runCatching {
            val lines = TimeConflict.timeLines(text)
            val m = env.memo.get(path)
            if (m == null) env.memo.set(path, Before(lines, lines))
            else if (lines != m.mine && !TimeConflict.mayHaveConflict(text, m)) env.memo.set(path, Before(lines, lines))
        }
    }

    /** The text to read entries from: with git conflicts of ours merged, as they will be once written. */
    private fun view(path: String, text: String): String = resolved(path, text)?.text ?: text

    /**
     * Merges the git conflicts of ours in a file and writes it. Done on every read of the file that finds one
     * (a refresh) and before every write to it. Returns how many entries the conflicts held, or -1 when there
     * was nothing to do.
     */
    fun resolveFile(path: String): Int = serial {
        val text = io.read(path)
        if (text == null || resolved(path, text) == null) return@serial -1
        lastMerge = -1
        try {
            io.process(path) { it }
        } catch (x: UnsafeWriteException) {
            return@serial -1
        } catch (x: ChangedWhileWritingException) {
            return@serial -1
        }
        val n = lastMerge
        val date = dateOf(path)
        if (n >= 0 && date != null) totalsFor(listOf(date))
        n
    }

    /**
     * Puts [TimeConflict.GIT_ATTRIBUTES] in the folder when no .gitattributes is there, so git merges two
     * devices' changes to a time file by itself. The one older versions made ("*.md", every note in the folder)
     * is brought up to date when it is exactly as they made it; any other is left as it is. True when written.
     */
    fun ensureGitAttributes(): Boolean {
        val path = shared.folder.trimEnd('/') + "/.gitattributes"
        val had = runCatching { env.io.read(path) }.getOrElse { return false }
        if (had != null) {
            val next = TimeConflict.attributesUpdate(had) ?: return false
            return runCatching { env.io.process(path) { t -> if (t == had) next else t } }.isSuccess
        }
        return runCatching { env.io.create(path, TimeConflict.GIT_ATTRIBUTES) }.isSuccess
    }

    /** Merges git conflicts in the files of the last days, Waiting and the archives (at start). */
    fun resolveRecent(days: Int = 7) {
        val today = nowPoint().date
        val paths = LinkedHashSet<String>()
        for (i in -days..1) paths += sourceFor(TimeDates.addDays(today, i)).path
        paths += WAITING_PATH
        runCatching { io.list(shared.folder.trimEnd('/')) }.getOrDefault(emptyList()).filterTo(paths) { isArchive(it) }
        for (p in paths) runCatching { if (io.read(p) != null) resolveFile(p) }
    }

    /** A file's text, after merging a git conflict of ours in it (written now, when it can be). */
    private fun settled(path: String, text: String): String {
        if (resolved(path, text) == null) return text
        if (runCatching { resolveFile(path) }.getOrDefault(-1) < 0) return text
        return runCatching { io.read(path) }.getOrNull() ?: text
    }

    /** True when a change to this file may change what we show. */
    fun isOurs(path: String): Boolean {
        if (path == TimeShared.SHARED_PATH || path == WAITING_PATH || isArchive(path)) return true
        if (shared.storage != StorageMode.DailyNote && path.startsWith(shared.folder + "/")) return true
        return dateOf(path) != null
    }

    // ------------------------------------------------------------ Reading

    data class DateRead(val entries: List<Entry>, val bad: Int)

    /** One file with day headings, read once: its entries and unreadable lines by date. */
    private class FileIndex(val path: String, val mtime: Long, val size: Long, val byDate: Map<String, List<Entry>>, val bad: Map<String, Int>)

    /**
     * A file with day headings (Waiting, an archive), parsed once and kept while its time and size stay the
     * same. A file whose time is not known is read every time. Null when it is not there.
     */
    private fun indexed(path: String): FileIndex? {
        val m = io.mtime(path)
        val sz = if (m != 0L) io.size(path) else -1L
        val had = files[path]
        if (m != 0L && had != null && had.mtime == m && had.size == sz) return had
        // Waiting is written by tracking: a refresh merges a git conflict of ours in it, as in a daily note.
        val text = io.read(path)?.let { if (path == WAITING_PATH) settled(path, it) else it }
        if (text == null) {
            files.remove(path)
            return null
        }
        val l = Lines(view(path, text))
        val p = TimeDoc.parseDoc(l)
        val bad = HashMap<String, Int>()
        for (b in p.bad) dayAbove(l, b.line)?.let { bad[it] = (bad[it] ?: 0) + 1 }
        val idx = FileIndex(path, m, sz, p.entries.groupBy { it.date }, bad)
        if (m != 0L) files[path] = idx else files.remove(path)
        return idx
    }

    /** The files whose parse is kept now: for tests. */
    internal fun cachedPaths(): Set<String> = files.keys.toSet()

    /** The archive files in the settings folder, each parsed once. Read for every date. */
    private fun archives(): List<FileIndex> {
        val folder = shared.folder.trimEnd('/')
        val list = runCatching { io.list(folder) }.getOrDefault(emptyList()).filter { isArchive(it) }.sorted()
        // A file gone from the vault is forgotten.
        for (k in files.keys) if (isArchive(k) && k !in list) files.remove(k)
        return list.mapNotNull { runCatching { indexed(it) }.getOrNull() }
    }

    /**
     * Entries of one date: its own file and the Waiting file, then the archive files. An archived entry with the
     * same id as one in the date's own file is left out: the date's own file wins.
     */
    fun readDate(date: String): DateRead = readDate(date, archives())

    private fun readDate(date: String, arch: List<FileIndex>): DateRead {
        val src = sourceFor(date)
        val out = ArrayList<Entry>()
        val ids = HashSet<String>()
        var bad = 0
        fun take(list: List<Entry>?) {
            if (list != null) for (e in list) if (e.date == date && ids.add(e.id)) out += e
        }
        val raw = io.read(src.path)
        if (raw != null) {
            // A refresh merges a git conflict of ours in the note (once: then there is none).
            val text = view(src.path, settled(src.path, raw))
            val p = TimeDoc.parseDoc(text, if (src.dayHeadings) "" else date)
            // Every line of the date's own file counts, even two with one id (one per device).
            for (e in p.entries) if (e.date == date) { out += e; ids += e.id }
            // Unreadable lines: in a daily note all count; in a shared file only the ones under this day.
            bad += if (src.dayHeadings) countBadFor(text, date) else p.bad.size
        }
        if (shared.storage == StorageMode.DailyNote) indexed(WAITING_PATH)?.let { w ->
            for (e in w.byDate[date].orEmpty()) if (e.date == date) { out += e; ids += e.id }
            bad += w.bad[date] ?: 0
        }
        for (a in arch) {
            take(a.byDate[date])
            bad += a.bad[date] ?: 0
        }
        for (e in out) seen.putIfAbsent(TimePaths.keyOf(e.path), e.path)
        return DateRead(out, bad)
    }

    /** Builds days from..to (with the day before and after read too, for spill-over and open entries). */
    fun days(from: String, to: String): List<Day> {
        val dates = (0..TimeDates.daysBetween(from, to)).map { TimeDates.addDays(from, it) }
        val all = ArrayList<Entry>()
        val bad = HashMap<String, Int>()
        val read = listOf(TimeDates.addDays(from, -1)) + dates + TimeDates.addDays(to, 1)
        // The archive files are listed and checked once for the whole range, not once per date.
        val arch = archives()
        for (d in read) {
            val r = readDate(d, arch)
            all += r.entries
            bad[d] = r.bad
        }
        return DayBuild.buildDays(dates, BuildInput(all, aliases, nowPoint(), bad))
    }

    fun day(date: String): Day = days(date, date)[0]

    /** What is running now on any device: the newest entry with no end and nothing started after it. */
    fun running(): DayEntry? = recentEnds().lastOrNull { it.running }

    /** The last three days' entries with their ends worked out. */
    private fun recentEnds(): List<DayEntry> {
        val today = nowPoint().date
        val arch = archives()
        val all = listOf(TimeDates.addDays(today, -2), TimeDates.addDays(today, -1), today).flatMap { readDate(it, arch).entries }
        return DayBuild.resolveEnds(BuildInput(all, aliases, nowPoint()))
    }

    /** Paths for the picker: the settings rows and every path seen, not archived. */
    fun knownPaths(): List<String> {
        val out = LinkedHashMap<String, String>()
        for (r in rows) if (!r.archived) out[TimePaths.keyOf(r.path)] = r.path
        val rm = rowMap()
        for (p in seen.values) {
            val shown = aliases.resolve(p)
            val k = TimePaths.keyOf(shown)
            if (k !in out && rm[k]?.archived != true) out[k] = shown
        }
        return out.values.toList()
    }

    /**
     * Recent paths, most likely first: how often each was started near this hour over the last 14 days,
     * then how recently.
     */
    fun recents(limit: Int = 8): List<String> = rankRecents(days(TimeDates.addDays(nowPoint().date, -13), nowPoint().date), limit)

    /** [recents] from days already built. */
    fun rankRecents(days: List<Day>, limit: Int = 8): List<String> {
        val now = nowPoint()
        data class Score(val path: String, var n: Int, var last: Int)
        val score = LinkedHashMap<String, Score>()
        val rm = rowMap()
        for (d in days) {
            val age = TimeDates.daysBetween(d.date, now.date)
            for (e in d.entries) {
                val k = TimePaths.keyOf(e.shown)
                if (rm[k]?.archived == true) continue
                val near = Math.abs(e.start - now.minute) <= 90 || Math.abs(e.start - now.minute) >= DAY - 90
                val s = score.getOrPut(k) { Score(e.shown, 0, 1_000_000_000) }
                s.n += if (near) 3 else 1
                s.last = minOf(s.last, age * DAY + (DAY - e.start))
            }
        }
        return score.values.sortedWith(compareByDescending<Score> { it.n }.thenBy { it.last }).take(limit).map { it.path }
    }

    // ------------------------------------------------------------ Writing

    /** Makes the daily note from its template when it is missing (and the setting allows). */
    fun ensureDaily(date: String): String? {
        val path = dailyPathFor(date)
        if (io.read(path) != null) return path
        if (!shared.createDaily) return null
        makeDaily(date)
        return path
    }

    /**
     * Makes the daily note of [date] when it is missing, whatever the "create-daily" setting says: at the path
     * the daily note settings give, from their template (empty when none is set or it cannot be found), with
     * the date tokens filled as core Daily notes fills them and the plain Templater tags filled too. Folders are
     * made as needed. An existing note is never touched. True when a note was made.
     */
    fun makeDaily(date: String): Boolean {
        val path = dailyPathFor(date)
        if (io.read(path) != null) return false
        val c = dailyConfig()
        val tp = DailyNote.templatePath(c)
        val tpl = if (tp.isNotEmpty()) runCatching { io.read(tp) }.getOrNull().orEmpty() else ""
        val d = now()
        val title = path.substring(path.lastIndexOf('/') + 1, path.length - 3)
        val (df, tf) = env.templateFormats()
        val text = if (tpl.isNotEmpty()) DailyNote.fillTemplate(
            tpl, TemplateOptions(date, title, TimeDates.hhmm(d.hour * 60 + d.minute), df, tf, simpleTemplater = true, today = TimeDates.ymd(d)), env.fmt,
        ) else ""
        io.create(path, text)
        return true
    }

    /** Where our entries for a date are written now: the source, or the Waiting file. */
    private fun writeTarget(date: String): Source {
        val src = sourceFor(date)
        if (shared.storage != StorageMode.DailyNote) {
            if (io.read(src.path) == null) io.create(src.path, newLogFile(date))
            return src
        }
        if (ensureDaily(date) != null) return src
        if (io.read(WAITING_PATH) == null) io.create(WAITING_PATH, "---\ntags: [hours-log]\n---\n")
        return Source(WAITING_PATH, true)
    }

    private fun newLogFile(date: String): String =
        if (shared.storage == StorageMode.Month) "---\ntags: [hours-log]\nmonth: ${date.take(7)}\n---\n"
        else "---\ntags: [hours-log]\nyear: ${date.take(4)}\n---\n"

    private data class Located(val src: Source, val entry: Entry)

    /** Finds an entry by id on a date: the file it is in and its line data. The date's own files come first. */
    private fun locate(date: String, id: String): Located? {
        val srcs = arrayListOf(sourceFor(date))
        if (shared.storage == StorageMode.DailyNote) srcs += Source(WAITING_PATH, true)
        for (a in archives()) if (a.byDate[date]?.any { it.id == id } == true) srcs += Source(a.path, true)
        for (src in srcs) {
            val text = io.read(src.path) ?: continue
            val e = TimeDoc.parseDoc(text, if (src.dayHeadings) "" else date).entries.firstOrNull { it.id == id && it.date == date }
            if (e != null) return Located(src, e)
        }
        return null
    }

    /**
     * Puts an entry in [src]. When a daily note cannot be written safely (the change would touch the person's
     * text, or the note kept changing under us), the entry goes to the Waiting file instead, so a tap is never
     * lost; [flushWaiting] moves it in later. Returns where it went.
     */
    private fun write(src: Source, date: String, device: String, e: Entry): Source {
        fun put(s: Source) = io.process(s.path) { t ->
            val l = Lines(t)
            TimeDoc.putEntry(l, device, date, e, place(s.dayHeadings))
            l.toString()
        }
        try {
            put(src)
            return src
        } catch (x: java.io.IOException) {
            if (src.dayHeadings || src.path == WAITING_PATH || (x !is UnsafeWriteException && x !is ChangedWhileWritingException)) throw x
            val w = Source(WAITING_PATH, true)
            if (io.read(WAITING_PATH) == null) io.create(WAITING_PATH, "---\ntags: [hours-log]\n---\n")
            put(w)
            return w
        }
    }

    /**
     * Starts a path. Ends our own running entry at that moment; another device's running entry is closed by
     * this start without touching its lines. A start before the running entry began is moved up to it.
     */
    fun start(path: String, at: LocalDateTime? = null): Started {
        // The moment of the tap, not of the write: writes may wait for earlier ones.
        val tap = at ?: now()
        return serial {
            val p = TimePaths.cleanPath(path)
            require(p.isNotEmpty()) { "Empty path" }
            var whenAt = point(tap)
            val ends = recentEnds()
            val run = ends.lastOrNull { it.running }
            // Never before what came last: the end of the last entry, or the start of the running one
            // (another device's: a minute after it, so this start closes it).
            fun rel(date: String, min: Int) = TimeDates.daysBetween(whenAt.date, date) * DAY + min
            val nowP = point(now())
            val nowRel = rel(nowP.date, nowP.minute)
            var floor = Int.MIN_VALUE
            for (e in ends) {
                floor = if (e.running) maxOf(floor, rel(e.date, e.start) + if (e.device == device) 0 else 1)
                else maxOf(floor, minOf(rel(e.date, e.until), nowRel))
            }
            if (floor != Int.MIN_VALUE && whenAt.minute < floor) {
                whenAt = Now(TimeDates.addDays(whenAt.date, Math.floorDiv(floor, DAY)), Math.floorMod(floor, DAY))
            }
            var ended: DayEntry? = null
            if (run != null && run.device == device) ended = finish(run, whenAt)
            val entry = Entry(TimeLine.newId(env.rand), whenAt.minute, null, p, null, "", true)
            val src = writeTarget(whenAt.date)
            write(src, whenAt.date, device, entry)
            seen.putIfAbsent(TimePaths.keyOf(p), p)
            totalsFor(listOf(whenAt.date) + listOfNotNull(ended?.date?.takeIf { it != whenAt.date }))
            Started(entry.copy(device = device, date = whenAt.date, line = -1), ended)
        }
    }

    /**
     * Writes the end on a running entry. A run shorter than `min-entry` minutes (at least one) is removed: a
     * mis-tap, or a stretch too short to keep.
     */
    private fun finish(run: DayEntry, at: Now): DayEntry? {
        val end = TimeDates.daysBetween(run.date, at.date) * DAY + at.minute
        val loc = locate(run.date, run.id) ?: return null
        if (end - run.start < minKeep()) {
            io.process(loc.src.path) { t ->
                val l = Lines(t)
                TimeDoc.removeEntry(l, run.id, run.device, run.date.takeIf { loc.src.dayHeadings })
                l.toString()
            }
            return null
        }
        val next = loc.entry.copy(end = end)
        io.process(loc.src.path) { t ->
            val l = Lines(t)
            TimeDoc.replaceEntry(l, next, loc.src.dayHeadings, run.date)
            l.toString()
        }
        return run.copy(entry = run.entry.copy(end = end), until = end, running = false, min = end - run.start)
    }

    /** The fewest minutes a finished run must have to be kept: `min-entry`, never below 1. */
    fun minKeep(): Int = maxOf(1, shared.minEntry)

    /** Stops what is running (on any device). Returns the ended entry, or null. */
    fun stop(at: LocalDateTime? = null): DayEntry? {
        val tap = at ?: now()
        return serial {
            val run = running() ?: return@serial null
            val ended = finish(run, point(tap))
            totalsFor(listOf(run.date))
            ended
        }
    }

    /** Changes an entry (any device's: an edit the person asked for). Throws when it is not found. */
    fun edit(date: String, id: String, change: Edit) {
        serial {
            val loc = locate(date, id) ?: throw NoSuchElementException("Entry not found")
            val e = loc.entry
            var next = e.copy(
                start = change.start ?: e.start,
                end = if (change.clearEnd) null else change.end ?: e.end,
                path = change.path?.let { TimePaths.cleanPath(it).ifEmpty { e.path } } ?: e.path,
                rating = if (change.clearRating) null else change.rating ?: e.rating,
                note = change.note ?: e.note,
                hasId = true,
            )
            if (next.end != null && next.end!! < next.start) next = next.copy(end = next.end!! + DAY)
            val archived = isArchive(loc.src.path)
            io.process(loc.src.path) { t ->
                val l = Lines(t)
                // An archived entry is changed on its own line, in its file: nothing else there moves.
                if (next.start == e.start || archived) TimeDoc.replaceEntry(l, next, loc.src.dayHeadings, date)
                else {
                    // A new start time: take the line out and put it back in time order.
                    TimeDoc.removeEntry(l, e.id, e.device, date.takeIf { loc.src.dayHeadings })
                    TimeDoc.putEntry(l, e.device, date, next, place(loc.src.dayHeadings))
                }
                l.toString()
            }
            // An archive stays apart from the daily notes: its edits write no totals into them.
            if (!archived) totalsFor(listOf(date))
        }
    }

    fun remove(date: String, id: String) {
        serial {
            val loc = locate(date, id) ?: return@serial
            io.process(loc.src.path) { t ->
                val l = Lines(t)
                TimeDoc.removeEntry(l, id, loc.entry.device, date.takeIf { loc.src.dayHeadings })
                l.toString()
            }
            if (!isArchive(loc.src.path)) totalsFor(listOf(date))
        }
    }

    /** Adds a finished entry (filling a gap, or putting back a removed one). A given [id] is kept. */
    fun add(date: String, e: Entry, id: String = ""): Entry = serial {
        val entry = e.copy(path = TimePaths.cleanPath(e.path), id = id.ifEmpty { TimeLine.newId(env.rand) }, hasId = true)
        val src = writeTarget(date)
        write(src, date, device, entry)
        totalsFor(listOf(date))
        entry.copy(device = device, date = date, line = -1)
    }

    // ------------------------------------------------------------ Totals in front matter

    /** True when this device writes the front matter totals. */
    fun isTotalsWriter(): Boolean = shared.totals && TimeShared.totalsWriterOf(shared).ifEmpty { device } == device

    /** Writes totals for these dates now (when this device is the totals writer). */
    fun updateTotals(dates: List<String>) = serial { totalsFor(dates) }

    private fun totalsFor(dates: List<String>) {
        if (!isTotalsWriter()) return
        for (d in dates.distinct()) writeTotals(d)
    }

    /** The "Off the clock" switches of the path table. */
    fun offClock(): TimeOffClock.Clock = TimeOffClock.clockOf(rows)

    /**
     * The key options for front matter totals: [TimeSettings.rounding] only when `rounding-scope` covers totals,
     * else exact minutes.
     */
    fun totalsKeyOptions(): KeyOptions =
        KeyOptions(shared.keyPrefix, shared.keys, shared.keyDepth, if (shared.roundsIn("totals")) shared.rounding else 1)

    /**
     * Writes the day's totals into its daily note's front matter, by line. Only when values change. Off-the-clock
     * time (Sleep, a nap, `#off`) is left out of them, except on the off paths' own keys.
     */
    fun writeTotals(date: String): Boolean {
        val path = dailyPathFor(date)
        val text = io.read(path) ?: return false
        val day = TimeOffClock.count(day(date), offClock())
        val o = totalsKeyOptions()
        val values = DayBuild.keyValues(day, o)
        val known = rows.map { it.path } + rows.flatMap { it.aliases } + seen.values + day.entries.map { it.path }
        var changed = false
        val apply = { t: String ->
            val l = Lines(t)
            for ((k, v) in values) {
                changed = if (v == null) TimeFrontmatter.removeKey(l, k) || changed
                else TimeFrontmatter.setKey(l, k, TimeFrontmatter.yamlText(v)) || changed
            }
            for (k in DayBuild.staleKeys(TimeFrontmatter.keysOf(l), values, known, o)) {
                val cur = TimeFrontmatter.read(l)[k]
                if (cur is String && NUMBER.matches(cur.jsTrim())) changed = TimeFrontmatter.removeKey(l, k) || changed
            }
            l.toString()
        }
        // Try first, so a note whose keys are already right is not written at all.
        val next = apply(text)
        if (!changed || next == text) return false
        try {
            io.process(path, apply)
        } catch (x: java.io.IOException) {
            // A key of ours the person uses for words (or a list), or a note that kept changing: the totals wait,
            // the entry already saved stays saved.
            if (x is UnsafeWriteException || x is ChangedWhileWritingException) return false
            throw x
        }
        return true
    }

    // ------------------------------------------------------------ Waiting, moving, merging

    /** Moves this device's waiting entries into daily notes that exist now. Returns how many moved. */
    fun flushWaiting(): Int = serial {
        if (shared.storage != StorageMode.DailyNote) return@serial 0
        val text = io.read(WAITING_PATH) ?: return@serial 0
        val mine = TimeDoc.parseDoc(text).entries.filter { it.device == device }
        var moved = 0
        for (date in mine.map { it.date }.distinct()) {
            val path = dailyPathFor(date)
            if (io.read(path) == null) continue
            val list = mine.filter { it.date == date }
            try {
                io.process(path) { t ->
                    val l = Lines(t)
                    for (e in list) TimeDoc.putEntry(l, device, date, e, place(false))
                    l.toString()
                }
            } catch (x: java.io.IOException) {
                // This day's note cannot take them safely now: they stay waiting, the other days still move.
                if (x is UnsafeWriteException || x is ChangedWhileWritingException) continue
                throw x
            }
            val check = TimeDoc.parseDoc(io.read(path).orEmpty(), date).entries
            val ok = list.filter { e -> check.any { it.id == e.id && it.device == device } }
            io.process(WAITING_PATH) { t ->
                val l = Lines(t)
                for (e in ok) TimeDoc.removeEntry(l, e.id, device, e.date)
                l.toString()
            }
            moved += ok.size
            totalsFor(listOf(date))
        }
        moved
    }

    /** Every entry stored under a mode, with the file it is in. */
    fun allEntries(mode: StorageMode): List<FileEntries> {
        val out = ArrayList<FileEntries>()
        if (mode == StorageMode.DailyNote) {
            val c = dailyConfig()
            for (path in io.list(c.folder)) {
                val date = DailyNote.dateOfDaily(path, c, env.fmt) ?: continue
                val text = io.read(path) ?: continue
                val p = TimeDoc.parseDoc(text, date)
                if (p.entries.isNotEmpty()) out += FileEntries(path, false, p.entries)
            }
            return out
        }
        val name = if (mode == StorageMode.Month) shared.monthName else shared.yearName
        val pre = shared.folder.trimEnd('/') + "/"
        for (path in io.list(shared.folder)) {
            if (!path.startsWith(pre) || path.substring(pre.length).contains("/")) continue
            val base = path.substring(pre.length, path.length - 3)
            val ok = env.fmt.parse(base, name) != null ||
                env.fmt.parse(base + if (mode == StorageMode.Year) "-01-01" else "-01", name + if (mode == StorageMode.Year) "-MM-DD" else "-DD") != null
            if (!ok) continue
            val text = io.read(path) ?: continue
            val p = TimeDoc.parseDoc(text)
            if (p.entries.isNotEmpty()) out += FileEntries(path, true, p.entries)
        }
        return out
    }

    /** Every archive file with its entries (for export and backup). */
    fun archiveEntries(): List<FileEntries> = archives().map { a -> FileEntries(a.path, true, a.byDate.values.flatten()) }

    /** Entries waiting for their daily notes (every device's). */
    fun waitingEntries(): List<Entry> {
        if (shared.storage != StorageMode.DailyNote) return emptyList()
        val t = io.read(WAITING_PATH) ?: return emptyList()
        return TimeDoc.parseDoc(t).entries
    }

    /** How many entries a move from one mode would carry. */
    fun countIn(mode: StorageMode): Int = allEntries(mode).sumOf { it.entries.size }

    /**
     * Moves every entry (every device's) from one mode to the current one: copies, checks that each is
     * there, then removes the old lines. Old lines that did not copy stay where they were.
     */
    fun moveEntries(from: StorageMode): Moved = serial {
        val to = shared.storage
        if (from == to) return@serial Moved(0, 0)
        val files = allEntries(from)
        val byTarget = LinkedHashMap<String, Pair<Source, ArrayList<Entry>>>()
        for (f in files) for (e in f.entries) {
            val src = writeTarget(e.date)
            byTarget.getOrPut(src.path) { src to ArrayList() }.second += e
        }
        for ((src, list) in byTarget.values) {
            io.process(src.path) { t ->
                val l = Lines(t)
                for (e in list) {
                    val have = TimeDoc.parseDoc(l, if (src.dayHeadings) "" else e.date).entries.any { it.id == e.id && it.device == e.device && it.date == e.date }
                    if (!have) TimeDoc.putEntry(l, e.device, e.date, e, place(src.dayHeadings))
                }
                l.toString()
            }
        }
        // Check, then remove what made it across.
        val there = HashSet<String>()
        for ((src, list) in byTarget.values) {
            val text = io.read(src.path).orEmpty()
            for (e in list) {
                val date = if (src.dayHeadings) "" else e.date
                if (TimeDoc.parseDoc(text, date).entries.any { it.id == e.id && it.device == e.device && it.date == e.date }) there += "${e.device}|${e.date}|${e.id}"
            }
        }
        var moved = 0
        var kept = 0
        for (f in files) {
            // Counted per file and added after: a write may run its change again on a fresher read.
            var fileMoved = 0
            var fileKept = 0
            io.process(f.path) { t ->
                val l = Lines(t)
                fileMoved = 0
                fileKept = 0
                for (e in f.entries) {
                    if ("${e.device}|${e.date}|${e.id}" in there) {
                        TimeDoc.removeEntry(l, e.id, e.device, e.date.takeIf { f.dayHeadings })
                        fileMoved++
                    } else fileKept++
                }
                // Regions left empty go too.
                val p = TimeDoc.parseDoc(l, "x")
                for (r in p.regions) if (p.entries.none { it.device == r.device } && p.bad.none { it.device == r.device }) TimeDoc.removeRegion(l, r.device)
                l.toString()
            }
            moved += fileMoved
            kept += fileKept
        }
        Moved(moved, kept)
    }

    /** Syncthing conflict copies of our files: "2026-12-19.sync-conflict-20261219-101010-ABCDEFG.md". */
    fun conflictCopies(): List<ConflictCopy> {
        val out = ArrayList<ConflictCopy>()
        val seenPaths = HashSet<String>()
        for (folder in listOf(dailyConfig().folder, shared.folder)) for (p in io.list(folder)) {
            val m = CONFLICT.find(p) ?: continue
            if (!seenPaths.add(p)) continue
            val original = m.groupValues[1] + ".md"
            if (isOurs(original) || original == WAITING_PATH) out += ConflictCopy(p, original)
        }
        return out
    }

    /**
     * Takes the entries of a conflict copy into the original: a union by entry id per device; for an entry in
     * both that differs, the newer file's line wins. Returns how many lines it added or changed.
     */
    fun mergeCopy(copy: String, original: String): Int = serial {
        val a = io.read(original)
        val b = io.read(copy)
        if (a == null || b == null) return@serial 0
        val date = dateOf(original)
        val dayHeadings = date == null
        val theirs = TimeDoc.parseDoc(b, date.orEmpty()).entries
        val copyNewer = io.mtime(copy) > io.mtime(original)
        var n = 0
        io.process(original) { t ->
            val l = Lines(t)
            n = 0
            val mine = TimeDoc.parseDoc(l, date.orEmpty()).entries
            for (e in theirs) {
                val m = mine.firstOrNull { it.id == e.id && it.device == e.device && it.date == e.date }
                if (m == null) {
                    TimeDoc.putEntry(l, e.device, e.date, e, place(dayHeadings))
                    n++
                } else if (copyNewer && (m.start != e.start || m.end != e.end || m.path != e.path || m.rating != e.rating || m.note != e.note)) {
                    TimeDoc.replaceEntry(l, e, dayHeadings, e.date)
                    n++
                }
            }
            l.toString()
        }
        if (date != null) totalsFor(listOf(date))
        n
    }

    /** Adds or removes a date in the shared days off. Removing a day inside a range splits the range. */
    fun setDayOff(date: String, off: Boolean) {
        setSetting("daysOff") { it.copy(daysOff = TimeShared.setDayOff(it.daysOff, date, off)) }
    }

    /** The Time section lines to add to a daily template, or null when it has them already. */
    fun templateSection(text: String): List<String>? {
        val h = shared.dailyHeading.jsTrim().lowercase()
        val has = Lines(text).lines.any { HEADING_START.containsMatchIn(it) && it.replace(HEADING_HASHES, "").jsTrim().lowercase() == h }
        return if (has) null else listOf("# ${shared.dailyHeading}", "```hours", "```")
    }

    /** Adds the Time section at the end of the daily template. Returns its path, or null when there is none. */
    fun addSectionToTemplate(): String? {
        val tp = DailyNote.templatePath(dailyConfig())
        if (tp.isEmpty()) return null
        val text = io.read(tp) ?: return null
        val add = templateSection(text) ?: return tp
        io.process(tp) { t ->
            val l = Lines(t)
            var n = l.length
            while (n > 0 && l[n - 1].jsTrim() == "") n--
            val fm = TimeFrontmatter.fmRange(l)
            val lines = (if (n > 0 && fm?.get(1) != n - 1) listOf("") else emptyList()) + add
            l.insert(n, lines)
            l.toString()
        }
        return tp
    }

    /** Unreadable lines under one day heading of a month or year file. */
    private fun countBadFor(text: String, date: String): Int {
        val l = Lines(text)
        return TimeDoc.parseDoc(l).bad.count { dayAbove(l, it.line) == date }
    }

    /** The day heading above a line inside a region, or null when there is none before the region opens. */
    private fun dayAbove(l: Lines, line: Int): String? {
        for (i in line - 1 downTo 0) {
            val m = DAY_LINE.find(l[i])
            if (m != null) return m.groupValues[1]
            if (HOURS_OPEN.containsMatchIn(l[i])) return null
        }
        return null
    }
}
