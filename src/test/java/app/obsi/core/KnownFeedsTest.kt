package app.obsi.core

import app.obsi.core.data.KnownFeeds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Following a site whose page does not name its feed. */
class KnownFeedsTest {
    private fun first(page: String) = KnownFeeds.guess(page).firstOrNull()

    @Test fun bigSites() {
        assertEquals("https://www.reddit.com/r/androiddev/.rss", first("https://old.reddit.com/r/androiddev/comments/abc/x/"))
        assertEquals("https://www.reddit.com/user/spez/.rss", first("https://www.reddit.com/u/spez"))
        assertEquals("https://medium.com/feed/@ann", first("https://medium.com/@ann/some-post-123"))
        assertEquals("https://ann.medium.com/feed", first("https://ann.medium.com/a-post"))
        assertEquals("https://bsky.app/profile/ann.bsky.social/rss", first("https://bsky.app/profile/ann.bsky.social"))
        assertEquals("https://github.com/kepano/defuddle/releases.atom", first("https://github.com/kepano/defuddle"))
        assertEquals("https://github.com/kepano.atom", first("https://github.com/kepano"))
        assertEquals("https://rss.arxiv.org/rss/cs.AI", first("https://arxiv.org/list/cs.AI/recent"))
        assertEquals("https://x.blogspot.com/feeds/posts/default", first("https://x.blogspot.com/2024/05/post.html"))
    }

    @Test fun aFediverseAccount() {
        assertEquals("https://mastodon.social/@ann.rss", first("https://mastodon.social/@ann"))
    }

    @Test fun unknownSitesGiveNothing() {
        assertTrue(KnownFeeds.guess("https://example.com/blog").isEmpty())
        assertTrue(KnownFeeds.guess("not a link").isEmpty())
        assertTrue(KnownFeeds.guess("ftp://reddit.com/r/x").isEmpty())
    }

    @Test fun aSectionButNotAPost() {
        assertEquals("https://example.com/blog/feed", KnownFeeds.sections("https://example.com/blog/").first())
        assertEquals("https://example.com/news/tech/feed", KnownFeeds.sections("https://example.com/news/tech").first())
        // A single post: its /feed would be its comments.
        assertTrue(KnownFeeds.sections("https://example.com/2024/05/my-post").isEmpty())
        assertTrue(KnownFeeds.sections("https://example.com/how-to-make-good-bread-at-home").isEmpty())
        assertTrue(KnownFeeds.sections("https://example.com/").isEmpty())
    }
}
