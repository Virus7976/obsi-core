package app.obsi.core.ask

import app.obsi.core.ai.Knowledge
import java.util.Locale

/**
 * "Everything about X": one person, place, work or idea across every item AI looked at. Two items that name the
 * same thing (by name or alias) share one [Hub]; [everything] lists, per item, its line about it and the quotes and
 * claims that name it. The same rules as Clips' entityHubs on the computer. Pure Kotlin, tested on the computer.
 */
object About {
    data class Mention(val record: Knowledge.Record, val entity: Knowledge.Entity)

    data class Hub(val name: String, val kind: String, val keys: List<String>, val about: String, val mentions: List<Mention>)

    /** One item's part of a hub: what it says about it, and the quotes and claims that name it. */
    data class Group(val record: Knowledge.Record, val about: String, val quotes: List<Knowledge.Quote>, val claims: List<Knowledge.Claim>)

    private fun flat(s: String) = s.lowercase(Locale.ROOT).replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

    /** Every hub, most mentioned first. */
    fun hubs(records: List<Knowledge.Record>): List<Hub> {
        class H(val name: String, val kind: String) { val keys = ArrayList<String>(); var about = ""; val mentions = ArrayList<Mention>() }
        val byKey = HashMap<String, H>()
        val all = ArrayList<H>()
        for (r in records) for (e in r.entities) {
            val keys = (listOf(e.n) + e.al).map { flat(it) }.filter { it.length >= 2 }
            if (keys.isEmpty()) continue
            val h = keys.firstNotNullOfOrNull { byKey[it] } ?: H(e.n, e.k).also { all += it }
            keys.forEach { k -> if (k !in h.keys) h.keys += k; byKey.putIfAbsent(k, h) }
            if (h.mentions.none { it.record.id == r.id }) h.mentions += Mention(r, e)
            if (e.about.length > h.about.length) h.about = e.about
        }
        return all.map { Hub(it.name, it.kind, it.keys, it.about, it.mentions) }
            .sortedWith(compareByDescending<Hub> { h -> h.mentions.sumOf { 1.0 + minOf(20, it.entity.m) / 20.0 } }.thenBy { it.name.lowercase(Locale.ROOT) })
    }

    /** True when [text] names the hub as whole words. */
    fun names(hub: Hub, text: String): Boolean {
        val t = " " + flat(text) + " "
        return hub.keys.any { it.length >= 3 && t.contains(" $it ") }
    }

    /** Hubs whose name or alias starts with [query] (3 letters or more), best first. */
    fun find(hubs: List<Hub>, query: String, limit: Int = 3): List<Hub> {
        val q = flat(query)
        if (q.length < 3) return emptyList()
        return hubs.filter { h -> h.keys.any { it == q || it.startsWith("$q ") || it.startsWith(q) && q.length >= 4 } }.take(limit)
    }

    /** Everything about [hub], item by item: the items that say most about it first. */
    fun everything(hub: Hub, maxEach: Int = 6): List<Group> = hub.mentions.map { m ->
        val r = m.record
        val inPart = m.entity.parts.toSet()
        fun near(text: String, part: Int) = names(hub, text) || (part >= 0 && part in inPart)
        val quotes = r.quotes.filter { near(it.t + " " + it.why, it.part) }.sortedByDescending { names(hub, it.t) }.take(maxEach)
        val claims = r.claims.filter { near(it.c, it.part) }.sortedByDescending { names(hub, it.c) }.take(maxEach)
        Group(r, m.entity.about, quotes, claims)
    }.sortedWith(compareByDescending<Group> { it.quotes.size + it.claims.size }.thenByDescending { it.record.updatedAt })
}
