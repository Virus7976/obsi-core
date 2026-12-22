package app.obsi.core

import app.obsi.core.link.Links
import app.obsi.core.link.MediaRoute
import app.obsi.core.link.MediaRoute.Podcast
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Which Obsi app a shared link or file goes to. */
class MediaRouteTest {
    private val tube = ObsiApp.Tube
    private val read = ObsiApp.Read
    private val learn = ObsiApp.Learn
    private val three = setOf(tube, read, learn)

    // ---- links

    @Test fun youTubeLinksGoToTube() {
        for (l in listOf(
            "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
            "https://youtu.be/dQw4w9WgXcQ?t=30",
            "https://m.youtube.com/shorts/abc",
            "https://music.youtube.com/playlist?list=PL123",
            "https://www.youtube.com/@somechannel",
            "https://www.youtube-nocookie.com/embed/dQw4w9WgXcQ",
            "HTTPS://WWW.YOUTUBE.COM/watch?v=dQw4w9WgXcQ",
        )) assertEquals(l, tube, MediaRoute.forLink(l))
    }

    @Test fun aLookalikeHostIsNotYouTube() {
        assertEquals(read, MediaRoute.forLink("https://notyoutube.com/watch?v=x"))
        assertEquals(read, MediaRoute.forLink("https://youtube.com.evil.example/watch?v=x"))
    }

    @Test fun mediaFileLinksGoToLearn() {
        assertEquals(learn, MediaRoute.forLink("https://example.com/lessons/one.mp4"))
        assertEquals(learn, MediaRoute.forLink("https://cdn.example.com/a/b/talk.MP3?token=abc"))
        assertEquals(learn, MediaRoute.forLink("https://example.com/stream/index.m3u8"))
        assertEquals(learn, MediaRoute.forLink("https://example.com/book.m4b#t=5"))
    }

    @Test fun pagesAndDocumentLinksGoToRead() {
        assertEquals(read, MediaRoute.forLink("https://example.com/article"))
        assertEquals(read, MediaRoute.forLink("https://example.com/paper.pdf"))
        assertEquals(read, MediaRoute.forLink("https://example.com/feed.xml"))
        // A query that names a video file is not a video file.
        assertEquals(read, MediaRoute.forLink("https://example.com/page?file=x.mp4"))
    }

    @Test fun notAWebLinkGoesNowhere() {
        assertNull(MediaRoute.forLink("obsiread://open?id=1"))
        assertNull(MediaRoute.forLink("ftp://example.com/a.mp4"))
        assertNull(MediaRoute.forLink("just words"))
        assertNull(MediaRoute.forLink("https:///nohost"))
    }

    @Test fun hostIsCleaned() {
        assertEquals("example.com", MediaRoute.host("https://user@WWW.Example.com:8080/x"))
        assertEquals("", MediaRoute.host("mailto:a@b.c"))
    }

    // ---- podcasts

    @Test fun applePodcastsPageGivesItsId() {
        assertEquals(Podcast.Apple("1200361736"), MediaRoute.podcast("https://podcasts.apple.com/us/podcast/the-daily/id1200361736"))
        assertEquals(Podcast.Apple("1200361736"), MediaRoute.podcast("https://podcasts.apple.com/us/podcast/the-daily/id1200361736?i=1000650000000"))
        assertEquals(learn, MediaRoute.forLink("https://podcasts.apple.com/us/podcast/the-daily/id1200361736"))
    }

    @Test fun applePageWithNoIdIsAPage() {
        assertNull(MediaRoute.podcast("https://podcasts.apple.com/us/browse"))
        assertEquals(read, MediaRoute.forLink("https://podcasts.apple.com/us/browse"))
    }

    @Test fun overcastLinkGivesTheAppleId() {
        assertEquals(Podcast.Apple("1200361736"), MediaRoute.podcast("https://overcast.fm/itunes1200361736/the-daily"))
        assertNull(MediaRoute.podcast("https://overcast.fm/+AbCdEf"))
    }

    @Test fun feedsAreFollowedAsTheyAre() {
        val feeds = listOf(
            "https://feeds.megaphone.fm/thedaily",
            "https://feeds.simplecast.com/abc123",
            "https://anchor.fm/s/12345/podcast/rss",
            "https://example.com/podcast/feed.xml",
            "https://example.com/feeds/podcast.rss",
            "https://myshow.libsyn.com/rss",
        )
        for (f in feeds) {
            assertEquals(f, Podcast.Feed(f), MediaRoute.podcast(f))
            assertEquals(f, learn, MediaRoute.forLink(f))
        }
    }

    @Test fun aBlogFeedIsNotAPodcast() {
        // ObsiRead follows sites: a feed that does not say it is a podcast stays there.
        assertNull(MediaRoute.podcast("https://example.com/feed"))
        assertNull(MediaRoute.podcast("https://example.com/rss.xml"))
        // A page about podcasts is a page.
        assertNull(MediaRoute.podcast("https://example.com/best-podcasts-2026"))
    }

    @Test fun songLinksFromMusicAppsGoToTube() {
        for (l in listOf(
            "https://open.spotify.com/track/0VjIjW4GlUZAMYd2vXMi3b?si=abc",
            "https://music.apple.com/us/album/blinding-lights/1499378108?i=1499378615",
            "https://on.soundcloud.com/abc",
            "https://www.deezer.com/track/908604612",
            "https://www.shazam.com/track/1/song",
            "https://artist.bandcamp.com/album/x",
        )) {
            assertEquals(l, tube, MediaRoute.forLink(l))
            assertEquals(l, true, Links.isMusicLink(l))
        }
        // A podcast feed on a music host stays a podcast; look-alike hosts and pages about music are pages.
        assertEquals(learn, MediaRoute.forLink("https://feeds.soundcloud.com/users/soundcloud:users:123/sounds.rss"))
        assertEquals(read, MediaRoute.forLink("https://notspotify.com/track/1"))
        assertEquals(read, MediaRoute.forLink("https://www.theverge.com/spotify"))
        assertEquals(false, Links.isMusicLink("not a link"))
    }

    @Test fun spotifyAndPocketCastsStayPages() {
        assertNull(MediaRoute.podcast("https://open.spotify.com/show/abc"))
        assertNull(MediaRoute.podcast("https://pca.st/podcast/abc"))
    }

    // ---- files

    @Test fun videoAndAudioFilesGoToLearn() {
        assertEquals(learn, MediaRoute.forFile("video/mp4", "a.mp4"))
        assertEquals(learn, MediaRoute.forFile("audio/mpeg", null))
        assertEquals(learn, MediaRoute.forFile("AUDIO/X-M4A; charset=binary", null))
        assertEquals(learn, MediaRoute.forFile("application/ogg", null))
    }

    @Test fun documentsGoToRead() {
        assertEquals(read, MediaRoute.forFile("application/pdf", "x.pdf"))
        assertEquals(read, MediaRoute.forFile("application/epub+zip", null))
        assertEquals(read, MediaRoute.forFile("application/vnd.openxmlformats-officedocument.wordprocessingml.document", null))
        assertEquals(read, MediaRoute.forFile("text/plain", null))
    }

    @Test fun theNameDecidesWhenTheTypeSaysLittle() {
        assertEquals(learn, MediaRoute.forFile("application/octet-stream", "Lecture 3.MKV"))
        assertEquals(read, MediaRoute.forFile("application/octet-stream", "book.epub"))
        assertEquals(learn, MediaRoute.forFile(null, "/storage/a/b/song.flac"))
        assertNull(MediaRoute.forFile("application/octet-stream", "archive.zip"))
        assertNull(MediaRoute.forFile(null, null))
    }

    // ---- shared text, as the share menu sends it

    @Test fun sharedTextGoesByItsFirstLink() {
        assertEquals(tube, Links.target("Watch this: https://youtu.be/dQw4w9WgXcQ."))
        assertEquals(learn, Links.target("New episode https://feeds.megaphone.fm/thedaily"))
        assertEquals(read, Links.target("A Title - Site\nhttps://example.com/post?utm_source=x"))
        assertNull(Links.target("no link here"))
    }

    // ---- passing on

    @Test fun passesOnOnlyToAnotherInstalledApp() {
        assertEquals(learn, MediaRoute.passTo(read, learn, three, fromObsi = false))
        assertNull(MediaRoute.passTo(learn, learn, three, fromObsi = false))
        assertNull(MediaRoute.passTo(read, learn, setOf(read, tube), fromObsi = false))
        assertNull(MediaRoute.passTo(read, null, three, fromObsi = false))
    }

    @Test fun neverSendsBackWhatAnotherObsiAppSent() {
        assertNull(MediaRoute.passTo(read, tube, three, fromObsi = true))
    }

    @Test fun neverPassesToARetiredApp() {
        assertNull(MediaRoute.passTo(read, ObsiApp.Bible, three + ObsiApp.Bible, fromObsi = false))
    }
}
