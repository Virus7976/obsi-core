package app.obsi.core.link

import app.obsi.core.ObsiApp

/**
 * Which Obsi app suits a link or a file best. Plain rules with no phone in them, so the tests cover every case:
 *  - a YouTube link: ObsiTube.
 *  - a song link from a music app (Spotify, Apple Music, SoundCloud and others): ObsiTube, which finds the same
 *    song on YouTube and plays it.
 *  - a podcast (a show's feed, or its Apple Podcasts or Overcast page): ObsiLearn, which follows shows.
 *  - a link straight to a video or audio file: ObsiLearn.
 *  - any other web page: ObsiRead.
 *  - a video or audio file: ObsiLearn. A book, PDF or document: ObsiRead.
 */
object MediaRoute {
    private val youTubeHosts = setOf("youtube.com", "m.youtube.com", "music.youtube.com", "youtu.be", "youtube-nocookie.com")

    /** Song pages of music apps. Apple Podcasts is not here: a show there is a podcast for ObsiLearn. */
    val musicHosts = setOf(
        "open.spotify.com", "spotify.link", "music.apple.com", "soundcloud.com", "on.soundcloud.com", "m.soundcloud.com",
        "deezer.com", "deezer.page.link", "link.deezer.com", "tidal.com", "listen.tidal.com", "music.amazon.com",
        "song.link", "album.link", "odesli.co", "shazam.com", "bandcamp.com",
    )

    /** A song page of a music app ([host] as [host] gives it). */
    fun isMusic(host: String) = host.isNotEmpty() && musicHosts.any { host == it || host.endsWith(".$it") }

    /** Ends of a file name that are video or audio. */
    val mediaExt = setOf(
        "mp4", "m4v", "mkv", "webm", "mov", "avi", "wmv", "flv", "3gp", "ts", "m2ts", "mpg", "mpeg", "m3u8", "mpd",
        "mp3", "m4a", "m4b", "aac", "wav", "flac", "ogg", "oga", "opus", "wma",
    )

    /** Ends of a file name that ObsiRead reads. */
    val docExt = setOf(
        "pdf", "epub", "mobi", "azw3", "fb2", "cbz", "doc", "docx", "odt", "rtf", "md", "markdown", "txt", "html", "htm",
        "mht", "mhtml", "eml", "ppt", "pptx", "xls", "xlsx",
    )

    /** Hosts where every link is a podcast feed. */
    private val feedHosts = setOf(
        "feeds.buzzsprout.com", "feeds.megaphone.fm", "feeds.simplecast.com", "feeds.acast.com", "rss.art19.com",
        "feeds.transistor.fm", "feed.podbean.com", "feeds.libsyn.com", "feeds.captivate.fm", "feeds.redcircle.com",
        "feeds.fireside.fm", "feeds.soundcloud.com", "feeds.npr.org", "media.rss.com", "feeds.podcastmirror.com",
    )

    private val linkParts = Regex("""^([a-z][a-z0-9+.-]*)://([^/?#\s]*)([^?#\s]*)""", RegexOption.IGNORE_CASE)

    /** The host of a web link, lower case, with no "www." or port. "" when it is not a web link. */
    fun host(link: String): String {
        val m = linkParts.find(link.trim()) ?: return ""
        if (!m.groupValues[1].lowercase().let { it == "http" || it == "https" }) return ""
        return m.groupValues[2].substringAfterLast('@').substringBefore(':').lowercase().removePrefix("www.").trimEnd('.')
    }

    /** The path of a web link, like "/watch" or "/show/feed.xml". */
    fun path(link: String): String = linkParts.find(link.trim())?.groupValues?.get(3).orEmpty()

    private fun ext(name: String?): String {
        val n = name?.trim()?.substringAfterLast('/')?.lowercase().orEmpty()
        return if ('.' in n) n.substringAfterLast('.') else ""
    }

    fun isYouTube(host: String) = youTubeHosts.any { host == it || host.endsWith(".$it") }

    /** A podcast a link points at: its feed as it is, or the Apple Podcasts id to look its feed up by. */
    sealed class Podcast {
        data class Feed(val url: String) : Podcast()
        data class Apple(val id: String) : Podcast()
    }

    private val appleId = Regex("""/id(\d{3,15})(?:$|[/?#])""")
    private val overcastId = Regex("""^/itunes(\d{3,15})(?:$|[/?#-])""")

    /**
     * The podcast [link] points at, or null when it is not one ObsiLearn can follow. Pages that need an account
     * or have no feed (Spotify, Pocket Casts) are not podcasts here: they stay web pages.
     */
    fun podcast(link: String): Podcast? {
        val h = host(link)
        if (h.isEmpty()) return null
        val p = path(link)
        if (h == "podcasts.apple.com" || h == "itunes.apple.com") return appleId.find(p)?.let { Podcast.Apple(it.groupValues[1]) }
        if (h == "overcast.fm") return overcastId.find(p)?.let { Podcast.Apple(it.groupValues[1]) }
        if (h in feedHosts) return Podcast.Feed(link.trim())
        val segs = p.lowercase().split('/').filter { it.isNotEmpty() }
        if (h.endsWith(".libsyn.com") && segs.lastOrNull() == "rss") return Podcast.Feed(link.trim())
        // A feed that says it is a podcast: anchor.fm/s/<id>/podcast/rss, example.com/podcast/feed.xml.
        val feedLike = segs.any { it == "rss" || it == "feed" || it.endsWith(".rss") || it.endsWith(".xml") }
        if (feedLike && segs.any { "podcast" in it }) return Podcast.Feed(link.trim())
        return null
    }

    /** Which app reads [link]. Null when it is not a web link: then the app that got it keeps it. */
    fun forLink(link: String): ObsiApp? {
        val h = host(link)
        if (h.isEmpty()) return null
        if (isYouTube(h)) return ObsiApp.Tube
        // A song: ObsiTube plays the same song from YouTube. Checked before pages; a podcast feed on a music
        // host (feeds.soundcloud.com) stays a podcast.
        if (isMusic(h) && podcast(link) == null) return ObsiApp.Tube
        if (podcast(link) != null) return ObsiApp.Learn
        if (ext(path(link)) in mediaExt) return ObsiApp.Learn
        return ObsiApp.Read
    }

    /**
     * Which app opens a file, from its type ("video/mp4") and its name. The name decides when the type says
     * little, like "application/octet-stream". Null when neither says.
     */
    fun forFile(mime: String?, name: String?): ObsiApp? {
        val m = mime?.trim()?.lowercase()?.substringBefore(';').orEmpty()
        val e = ext(name)
        return when {
            m.startsWith("video/") || m.startsWith("audio/") || m == "application/ogg" -> ObsiApp.Learn
            m == "application/x-mpegurl" || m == "application/vnd.apple.mpegurl" || m == "application/dash+xml" -> ObsiApp.Learn
            e in mediaExt -> ObsiApp.Learn
            e in docExt -> ObsiApp.Read
            m == "application/pdf" || m == "application/epub+zip" || m.startsWith("text/") -> ObsiApp.Read
            m.startsWith("application/vnd.openxmlformats") || m.startsWith("application/vnd.oasis") || m == "application/msword" -> ObsiApp.Read
            else -> null
        }
    }

    /**
     * Where a thing shared to [self] goes: [to] when it suits another app better and that app is on the phone,
     * else null (this app keeps it). [fromObsi] is true when another Obsi app sent it here: it is never sent back.
     */
    fun passTo(self: ObsiApp, to: ObsiApp?, installed: Set<ObsiApp>, fromObsi: Boolean): ObsiApp? {
        if (fromObsi || to == null || to == self || to.retired) return null
        return to.takeIf { it in installed }
    }
}
