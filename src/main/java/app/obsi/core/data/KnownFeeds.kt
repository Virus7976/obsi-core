package app.obsi.core.data

import java.net.URI

/**
 * Where big sites keep the feed of a page that does not name one: a subreddit, a Medium writer, a Mastodon or
 * Bluesky account, a GitHub project, an arXiv subject, a Blogger blog. And, for any site, the feed of the
 * section you are in ("/blog/feed"), from [sections]. Only addresses are made here:
 * the caller tries each in turn and keeps the first that reads as a feed.
 */
object KnownFeeds {
    /** Feed addresses to try for [page], best first. Empty when nothing is known about it. */
    fun guess(page: String): List<String> {
        val u = runCatching { URI(page.trim()) }.getOrNull() ?: return emptyList()
        val scheme = u.scheme?.lowercase() ?: return emptyList()
        if (scheme != "http" && scheme != "https") return emptyList()
        val host = u.host?.lowercase()?.removePrefix("www.")?.removePrefix("m.") ?: return emptyList()
        val parts = u.rawPath.orEmpty().split('/').filter { it.isNotEmpty() }
        fun p(i: Int) = parts.getOrNull(i).orEmpty()
        val out = mutableListOf<String>()
        when {
            host == "reddit.com" || host == "old.reddit.com" || host.endsWith(".reddit.com") -> when {
                p(0) == "r" && p(1).isNotEmpty() -> out += "https://www.reddit.com/r/${p(1)}/.rss"
                (p(0) == "user" || p(0) == "u") && p(1).isNotEmpty() -> out += "https://www.reddit.com/user/${p(1)}/.rss"
                parts.isEmpty() -> out += "https://www.reddit.com/.rss"
            }
            host == "medium.com" -> when {
                p(0).startsWith("@") -> out += "https://medium.com/feed/${p(0)}"
                p(0) == "tag" && p(1).isNotEmpty() -> out += "https://medium.com/feed/tag/${p(1)}"
                p(0).isNotEmpty() && p(0) != "feed" -> out += "https://medium.com/feed/${p(0)}"
            }
            host.endsWith(".medium.com") -> out += "https://$host/feed"
            host == "bsky.app" && p(0) == "profile" && p(1).isNotEmpty() -> out += "https://bsky.app/profile/${p(1)}/rss"
            host == "github.com" && p(0).isNotEmpty() -> when {
                p(1).isNotEmpty() && p(2) == "commits" -> out += "https://github.com/${p(0)}/${p(1)}/commits.atom"
                p(1).isNotEmpty() && p(2) == "tags" -> out += "https://github.com/${p(0)}/${p(1)}/tags.atom"
                p(1).isNotEmpty() -> out += "https://github.com/${p(0)}/${p(1)}/releases.atom"
                else -> out += "https://github.com/${p(0)}.atom"
            }
            host == "arxiv.org" && p(0) == "list" && p(1).isNotEmpty() -> out += "https://rss.arxiv.org/rss/${p(1)}"
            host == "news.ycombinator.com" -> out += "https://news.ycombinator.com/rss"
            host == "lobste.rs" -> out += if (p(0) == "t" && p(1).isNotEmpty()) "https://lobste.rs/t/${p(1)}.rss" else "https://lobste.rs/rss"
            host.endsWith(".blogspot.com") -> out += "https://$host/feeds/posts/default"
            host.endsWith(".tumblr.com") -> out += "https://$host/rss"
            host.endsWith(".substack.com") -> out += "https://$host/feed"
        }
        // A Mastodon (or other fediverse) account: https://instance/@name gives https://instance/@name.rss.
        if (out.isEmpty() && parts.size == 1 && p(0).startsWith("@") && p(0).length > 1 && host != "medium.com") {
            out += "${scheme}://${u.rawAuthority}/${p(0)}.rss"
        }
        return out.distinct()
    }

    /**
     * The feed of the section [page] is in, like a blog under /blog or a category page: tried after the feed the
     * page names and before the site's own. Only short paths that read as a section, not a single post, whose
     * "/feed" would be the post's comments.
     */
    fun sections(page: String): List<String> {
        val u = runCatching { URI(page.trim()) }.getOrNull() ?: return emptyList()
        val scheme = u.scheme?.lowercase()?.takeIf { it == "http" || it == "https" } ?: return emptyList()
        val parts = u.rawPath.orEmpty().split('/').filter { it.isNotEmpty() }
        if (parts.isEmpty() || parts.size > 2) return emptyList()
        val last = parts.last()
        if ('.' in last || last.count { it == '-' } > 2 || last.any { it.isDigit() }) return emptyList()
        val section = "$scheme://${u.rawAuthority}/" + parts.joinToString("/")
        return listOf("$section/feed", "$section/rss", "$section/index.xml", "$section/feed.xml")
    }
}
