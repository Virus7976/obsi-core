package app.obsi.core.data

import org.jsoup.Jsoup
import org.jsoup.parser.Parser

/** Reads the feeds in an OPML file, the list every feed reader exports. [Export.opml] writes one. */
object Opml {
    /** One feed: its name and its address. */
    data class Entry(val title: String, val url: String)

    /** Every feed in [text], once each, in file order. Folders are walked into. Not OPML gives an empty list. */
    fun read(text: String): List<Entry> {
        val doc = runCatching { Jsoup.parse(text.trimStart('﻿'), "", Parser.xmlParser()) }.getOrNull() ?: return emptyList()
        return doc.getElementsByTag("outline").mapNotNull { o ->
            val url = o.attributes().firstOrNull { it.key.equals("xmlUrl", ignoreCase = true) }?.value?.trim().orEmpty()
            if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) return@mapNotNull null
            Entry(o.attr("title").ifBlank { o.attr("text") }.trim(), url)
        }.distinctBy { it.url }
    }
}
