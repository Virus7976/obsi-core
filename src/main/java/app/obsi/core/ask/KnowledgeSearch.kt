package app.obsi.core.ask

import android.content.Context
import app.obsi.core.Brand
import app.obsi.core.ai.AiLedger
import app.obsi.core.ai.Knowledge
import app.obsi.core.share.SharedHit
import app.obsi.core.share.SharedSearch

/**
 * What AI found, in every search: this app's knowledge records as "ai" hits and its kept answers as "ask" hits,
 * given to the other Obsi apps through [SharedSearch] (so one search finds them everywhere) and to this app's own
 * search rows ([app.obsi.core.ui.knowledgeResults]).
 */
object KnowledgeSearch {
    /** Sets this app's [SharedSearch.knowledge]. Called once at start. */
    fun start(context: Context) {
        val app = context.applicationContext
        SharedSearch.knowledge = { q -> hits(app, q) }
    }

    /** A doc's kind, in words, for a row: "Claim", "Quote", "Who it is". */
    fun kindWord(kind: String): String = when (kind) {
        "summary" -> "Summary"
        "idea" -> "Key idea"
        "topic" -> "Topic"
        "point" -> "Point"
        "part" -> "Part summary"
        "claim" -> "Claim"
        "quote" -> "Quote"
        "entity" -> "Who or what"
        "section" -> "Section"
        "def" -> "Meaning"
        "take" -> "On your highlight"
        "item" -> "About"
        else -> "AI"
    }

    /** The best "ai" and "ask" hits for [query]: words of three letters or more, a real match only. */
    fun hits(context: Context, query: String, limit: Int = 8): List<SharedHit> {
        val q = query.trim()
        if (q.length < 3) return emptyList()
        val found = runCatching { Ask.index(context).search(q, limit) }.getOrDefault(emptyList())
            .filter { it.score >= 2.0 && it.doc.kind != "item" }
            .map { h ->
                val d = h.doc
                SharedHit(
                    Brand.app, "ai", d.itemTitle, listOf("AI · " + kindWord(d.kind), d.where).filter { it.isNotBlank() }.joinToString(" · "),
                    d.text.take(240), Knowledge.idOf(d.itemKey), d.at, 35.0 + h.score.coerceAtMost(20.0),
                )
            }
        val words = AskIndex.tokens(q)
        val asks = if (words.isEmpty()) emptyList() else runCatching { Ask.answers(context) }.getOrDefault(emptyList())
            .filter { a -> val t = AskIndex.tokens(a.question).toSet(); words.all { it in t } }
            .take(3)
            .map { a -> SharedHit(Brand.app, "ask", a.question, "AI · You asked", a.text.take(240), "", "", 45.0) }
        return asks + found
    }

    /** The app word for this app ("tube"). */
    val here: String get() = AiLedger.appWord(Brand.app)
}
