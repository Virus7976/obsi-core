package app.obsi.core.time

import java.time.LocalDate
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Runs src/test/resources/daily-tasks-vectors.json, the inputs and outputs Hours runs too. A case that fails here
 * fails there: change the file, then both codes, never one.
 */
class DailyTasksVectorsTest {
    private val root: JsonObject = Json.parseToJsonElement(
        javaClass.classLoader!!.getResource("daily-tasks-vectors.json")!!.readText(Charsets.UTF_8),
    ).jsonObject

    private fun JsonElement.str(): String = jsonPrimitive.content
    private fun JsonElement.strOrNull(): String? = if (this is JsonNull) null else jsonPrimitive.content
    private fun JsonObject.s(k: String): String = this[k]!!.str()
    private fun JsonObject.list(k: String): List<String> = this[k]!!.jsonArray.map { it.str() }
    private fun cases(k: String): List<JsonObject> = root[k]!!.jsonArray.map { it.jsonObject }
    private fun date(s: String): LocalDate = LocalDate.parse(s)
    private fun fmt(c: JsonObject) = TaskFormat(dataview = c.s("format") == "dataview", globalFilter = (c["filter"] as? JsonPrimitive)?.content.orEmpty())
    private fun op(s: String) = when (s) {
        "tick" -> TaskOp.Tick
        "untick" -> TaskOp.Untick
        "skip" -> TaskOp.Skip
        else -> error("op $s")
    }
    private fun tasks(c: JsonObject) = c.list("tasks").map { DailyTasks.parseLine(it)!! }

    @Test fun parse() {
        for (c in cases("parse")) {
            val line = c.s("line")
            val t = DailyTasks.parseLine(line) ?: throw AssertionError("no task: $line")
            assertEquals(line, c.s("name"), t.name)
            assertEquals(line, c.s("path"), t.path)
            assertEquals(line, c.s("repeat"), t.repeat.text)
            assertEquals(line, c["minutes"]!!.jsonPrimitive.content.toInt(), t.minutes)
            assertEquals(line, c["paused"]!!.jsonPrimitive.content.toBoolean(), t.paused)
            assertEquals(line, c.list("was"), t.was)
            assertEquals(line, c["start"]!!.strOrNull(), t.start?.let { TimeDates.ymd(it) })
            assertEquals(line, c.list("extra"), t.extra)
            // What we write reads back as the same task.
            assertEquals(line, t, DailyTasks.parseLine(DailyTasks.formatLine(t)))
        }
        for (e in root["notTasks"]!!.jsonArray) assertNull(e.str(), DailyTasks.parseLine(e.str()))
    }

    @Test fun due() {
        for (c in cases("due")) {
            val t = DailyTasks.parseLine(c.s("line"))!!
            val off = c.list("daysOff").map { date(it) }.toSet()
            for (d in c.list("due")) assertTrue("${c.s("line")} due $d", DailyTasks.isDue(t, date(d)) { it in off })
            for (d in c.list("notDue")) assertFalse("${c.s("line")} not due $d", DailyTasks.isDue(t, date(d)) { it in off })
        }
    }

    @Test fun lineEdits() {
        for (c in cases("lineEdits")) {
            val got = TaskBlock.editLine(c.s("line"), op(c.s("op")), date(c.s("date")), fmt(c))
            assertEquals("${c.s("op")}: ${c.s("line")}", c.s("expect"), got)
        }
    }

    @Test fun notes() {
        for (c in cases("notes")) {
            val all = tasks(c)
            val due = c.list("due").map { n -> DailyTasks.find(all, n)!! }
            val d = date(c.s("date"))
            val got = if (c.s("op") == "ensure") TaskBlock.ensure(c.s("note"), due, d, fmt(c))
            else TaskBlock.apply(c.s("note"), DailyTasks.find(all, c.s("task"))!!, op(c.s("op")), d, fmt(c), due)
            assertEquals(c.s("about"), c.s("expect"), got)
            assertTrue(c.s("about"), TaskBlock.onlyTaskLinesChanged(c.s("note"), got))
        }
    }

    @Test fun read() {
        for (c in cases("read")) {
            val got = TaskBlock.read(c.s("note"), tasks(c), TaskFormat(globalFilter = c.s("filter")))
            val want = c["expect"]!!.jsonObject
            assertEquals(want.keys, got.keys)
            for ((k, v) in want) {
                val a = v.jsonArray
                assertEquals(k, a[0].str(), got[k]!!.state.name.lowercase())
                assertEquals(k, a[1].strOrNull(), got[k]!!.date?.let { TimeDates.ymd(it) })
            }
        }
    }

    @Test fun settingsSectionsRoundTrip() {
        for (c in cases("settings")) {
            val text = c.s("text")
            val ts = DailyTasks.parse(text)
            assertEquals(c.s("about"), c.list("tasks"), ts.map { it.name })
            assertEquals("write back unchanged", text, DailyTasks.write(text, ts))
            for (t in ts) assertEquals("setTask unchanged: ${t.name}", text, DailyTasks.setTask(text, t))
            val aims = Aims.parse(text)
            val want = c["aims"]!!.jsonArray.map { it.jsonObject }
            assertEquals(want.map { it.s("name") }, aims.map { it.name })
            for ((w, a) in want.zip(aims)) {
                assertEquals(w.s("by"), a.by)
                assertEquals(w.list("paths"), a.paths)
                assertEquals(w.s("note"), a.note)
                assertEquals(w.s("becoming"), a.becoming)
                assertEquals(w.list("extra"), a.extra)
                assertEquals(w["steps"]!!.jsonArray.map { s -> (s as JsonArray).let { AimStep(it[0].str(), it[1].jsonPrimitive.content.toBoolean()) } }, a.steps)
                assertEquals("setAim unchanged: ${a.name}", text, Aims.setAim(text, a))
            }
        }
    }
}
