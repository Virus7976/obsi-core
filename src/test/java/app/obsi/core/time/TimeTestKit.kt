package app.obsi.core.time

import java.time.LocalDateTime

/** An in-memory vault. [writes] counts every write per path. (test/helpers.ts) */
class MemVault(init: Map<String, String> = emptyMap()) : TimeIo {
    val files = LinkedHashMap<String, String>()
    val times = HashMap<String, Long>()
    val writes = HashMap<String, Int>()
    /** Every read per path. */
    val reads = HashMap<String, Int>()
    private var tick = 1L

    init {
        for ((k, v) in init) put(k, v)
    }

    fun put(path: String, text: String) {
        files[path] = text
        times[path] = tick++
    }

    override fun read(path: String): String? {
        reads[path] = (reads[path] ?: 0) + 1
        return files[path]
    }
    override fun process(path: String, fn: (String) -> String) {
        val t = files[path] ?: throw IllegalStateException("No file $path")
        val next = fn(t)
        if (next != t) {
            put(path, next)
            writes[path] = (writes[path] ?: 0) + 1
        }
    }
    override fun create(path: String, text: String) {
        check(path !in files) { "Exists $path" }
        put(path, text)
    }
    override fun list(folder: String): List<String> {
        val pre = if (folder.isNotEmpty()) folder.trimEnd('/') + "/" else ""
        return files.keys.filter { it.endsWith(".md") && it.startsWith(pre) }.sorted()
    }
    override fun mtime(path: String): Long = times[path] ?: 0L
    override fun size(path: String): Long = files[path]?.length?.toLong() ?: -1L
    override fun delete(path: String): Boolean {
        files.remove(path)
        times.remove(path)
        return true
    }
    operator fun get(path: String): String? = files[path]
}

/** A clock you can move: "2026-12-19 14:10". */
class TestClock(s: String) {
    var d: LocalDateTime = at(s)

    fun set(s: String) { d = at(s) }
    val now: () -> LocalDateTime = { d }

    companion object {
        fun at(s: String): LocalDateTime {
            val (date, time) = (s.split(" ") + "00:00").let { it[0] to it[1] }
            val (y, m, dd) = date.split("-").map { it.toInt() }
            val (h, mi) = time.split(":").map { it.toInt() }
            return LocalDateTime.of(y, m, dd, h, mi)
        }
    }
}

/** A repeatable random source (the same as the plugin's tests). */
fun rng(start: Long = 7): () -> Double {
    var seed = start
    return {
        seed = (seed * 16807) % 2147483647
        (seed - 1).toDouble() / 2147483646
    }
}

const val DAILY_JSON = """{"folder":"Daily","format":"YYYY-MM-DD","template":"Templates/Daily Note Template"}"""

fun makeStore(vault: MemVault, clock: TestClock, device: String = "desk", zone: String = "", onConflictMerged: (String, Int) -> Unit = { _, _ -> }): TimeStore = TimeStore(
    StoreEnv(
        io = vault,
        fmt = PlainFormatter,
        device = { device },
        daily = {
            DailyNote.dailyConfig(DailyFiles(vault[".obsidian/daily-notes.json"], vault[".obsidian/plugins/periodic-notes/data.json"], vault[".obsidian/community-plugins.json"]))
        },
        clock = clock.now,
        rand = rng(),
        zone = zone,
        onConflictMerged = onConflictMerged,
    ),
)

/** Shared settings with the desk as totals writer. */
const val DESK_WRITES = "---\ntotals-writer: desk\n---\n"

/** The daily note from the design, section 4.3. (test/notes.ts) */
val DESIGN_NOTE = listOf(
    "---",
    "tags:",
    "  - daily",
    "m_log:",
    "b_log:",
    "---",
    "# My Thoughts",
    "...his writing, never touched...",
    "",
    "# Time",
    "```hours",
    "```",
    "%% hours phone %%",
    "- 23:12 – 06:48+1 **Body/Sleep** ^t7k2m1",
    "- 06:48 – 07:05 **Body/Eating** ★3 ^t7k2m2",
    "- 07:05 – 09:03 **School/Math/Homework** ★5 Finished the 1.8 worksheet #focus ^t7k2m3",
    "- 09:03 – 09:25 **Phone** ★1 Scrolled, not worth it ^t7k2m4",
    "- 14:10 – **School/Physics** ^t7k2m9",
    "%% /hours phone %%",
    "",
    "%% hours desk %%",
    "- 19:30 – 20:15 **Projects/ObsiTime** ★4 Wrote the storage part [[time-design]] ^t8a1c4",
    "%% /hours desk %%",
    "",
).joinToString("\n")

fun line(s: String): Entry = TimeLine.parseLine(s)!!
