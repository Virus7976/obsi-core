package app.obsi.core

import app.obsi.core.youtube.Rating
import app.obsi.core.youtube.Restricted
import app.obsi.core.youtube.SignInPrompt
import app.obsi.core.youtube.YouTubeAuth
import app.obsi.core.youtube.YtJson
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Signing YouTube calls as the signed-in person, reading its answers, and when to say "signed out". Made-up data only. */
class YouTubeAuthTest {
    // Not a real cookie: the same shape, made up for the test.
    private val sid = "abcDEF123ghiJKL/mnoPQRstu456vwx"

    @Test fun sapisidHashMatchesTheKnownSha1() {
        // sha1("1700000000 abcDEF123ghiJKL/mnoPQRstu456vwx https://www.youtube.com"), worked out apart from the app.
        assertEquals("1700000000_b44412dff6a11ebcef464f0680159da7ec990eec", YouTubeAuth.sapisidHash(sid, "https://www.youtube.com", 1_700_000_000L))
        // The origin is part of it: music.youtube.com signs differently.
        assertEquals("1700000000_690fc96fc3a986abbb0d092bf6c936903ac0ce65", YouTubeAuth.sapisidHash(sid, "https://music.youtube.com", 1_700_000_000L))
    }

    @Test fun cookiesAreReadByName() {
        val c = "PREF=f6=40000000; SID=x1; SAPISID=$sid; __Secure-3PAPISID=other"
        assertEquals(sid, YouTubeAuth.sapisid(c))
        assertEquals("other", YouTubeAuth.sapisid("SID=x1; __Secure-3PAPISID=other"))
        assertNull(YouTubeAuth.sapisid("SID=x1; PREF=a"))
        assertNull(YouTubeAuth.cookie("SAPISID=", "SAPISID"))
        // A name that only ends the same is not the cookie.
        assertNull(YouTubeAuth.cookie("XSAPISID=zz", "SAPISID"))
        assertFalse(YouTubeAuth.hasSession(null))
    }

    @Test fun headersCarryTheHashCookiesAndOrigin() {
        val c = "SID=x1; SAPISID=$sid"
        val h = YouTubeAuth.headers(c, nowSec = 1_700_000_000L)!!
        assertEquals("SAPISIDHASH 1700000000_b44412dff6a11ebcef464f0680159da7ec990eec", h["Authorization"])
        assertEquals(c, h["Cookie"])
        assertEquals("https://www.youtube.com", h["X-Origin"])
        assertEquals("0", h["X-Goog-AuthUser"])
        assertNull(YouTubeAuth.headers("SID=x1", nowSec = 1L))
    }

    @Test fun likeBodyNamesTheVideoAndTheWebClient() {
        val o = YtJson.parse(YouTubeAuth.likeBody("dQw4w9WgXcQ"))!!.jsonObject
        assertEquals("dQw4w9WgXcQ", ((o["target"] as JsonObject)["videoId"] as JsonPrimitive).content)
        assertEquals("WEB", ((YtJson.first(o, "client") as JsonObject)["clientName"] as JsonPrimitive).content)
        // A quote in an id cannot break the JSON.
        assertNotNull(YtJson.parse(YouTubeAuth.likeBody("a\"b")))
        assertEquals("like/like", Rating.LIKE.path)
        assertEquals("like/dislike", Rating.DISLIKE.path)
        assertEquals("like/removelike", Rating.NONE.path)
    }

    @Test fun playerBodyCarriesTheSignatureTimestampOnlyWhenKnown() {
        assertEquals("20123", YtJson.first(YtJson.parse(YouTubeAuth.playerBody("vid12345678", 20123)), "signatureTimestamp").toString())
        assertNull(YtJson.first(YtJson.parse(YouTubeAuth.playerBody("vid12345678", null)), "signatureTimestamp"))
    }

    @Test fun likeStatusIsReadFromTheNewAndOldButton() {
        val new = """{"frameworkUpdates":{"entityBatchUpdate":{"mutations":[{"payload":{"likeStatusEntity":{"key":"k","likeStatus":"LIKE"}}}]}}}"""
        assertEquals(Rating.LIKE, YouTubeAuth.likeStatus(YtJson.parse(new)))
        val old = """{"contents":{"likeButtonRenderer":{"likeStatus":"DISLIKE"}}}"""
        assertEquals(Rating.DISLIKE, YouTubeAuth.likeStatus(YtJson.parse(old)))
        assertEquals(Rating.NONE, YouTubeAuth.likeStatus(YtJson.parse("""{"likeStatusEntity":{"likeStatus":"INDIFFERENT"}}""")))
        assertNull(YouTubeAuth.likeStatus(YtJson.parse("{}")))
    }

    @Test fun aLostSessionIsFound() {
        assertTrue(YouTubeAuth.sessionLost(401, ""))
        // A bare 403 is not a sign-out by itself: it is checked first.
        assertFalse(YouTubeAuth.sessionLost(403, null))
        assertTrue(YouTubeAuth.maybeLost(403, null))
        assertTrue(YouTubeAuth.maybeLost(403, """{"error":{"code":403,"status":"PERMISSION_DENIED"}}"""))
        assertTrue(YouTubeAuth.sessionLost(403, """{"playabilityStatus":{"status":"LOGIN_REQUIRED"}}"""))
        assertTrue(YouTubeAuth.sessionLost(403, """{"responseContext":{"mainAppWebResponseContext":{"loggedOut":true}}}"""))
        assertFalse(YouTubeAuth.maybeLost(403, """{"responseContext":{"mainAppWebResponseContext":{"loggedOut":true}}}"""))
        assertFalse(YouTubeAuth.maybeLost(401, null))
        assertTrue(YouTubeAuth.sessionLost(200, """{"responseContext":{"mainAppWebResponseContext":{"loggedOut":true}}}"""))
        assertFalse(YouTubeAuth.sessionLost(200, """{"responseContext":{"mainAppWebResponseContext":{"loggedOut":false}}}"""))
        assertFalse(YouTubeAuth.sessionLost(200, """{"contents":{}}"""))
        assertFalse(YouTubeAuth.sessionLost(500, "not json"))
    }

    @Test fun whoIsSignedInComesFromTheAccountMenu() {
        val menu = """{"actions":[{"openPopupAction":{"popup":{"multiPageMenuRenderer":{"header":{"activeAccountHeaderRenderer":{
            "accountName":{"simpleText":"Sam Example"},"channelHandle":{"runs":[{"text":"@samexample"}]},
            "accountPhoto":{"thumbnails":[{"url":"https://example.com/s.jpg"},{"url":"https://example.com/l.jpg"}]}}}}}}}]}"""
        val who = YouTubeAuth.who(YtJson.parse(menu))!!
        assertEquals("Sam Example", who.name)
        assertEquals("@samexample", who.handle)
        assertEquals("https://example.com/l.jpg", who.photo)
        assertEquals("@samexample", who.key)
        assertNull(YouTubeAuth.who(YtJson.parse("{}")))
    }

    @Test fun likedPageReadsVideosAndTheNextToken() {
        val page = """{"contents":{"x":[
            {"playlistVideoRenderer":{"videoId":"aaaaaaaaaaa","title":{"runs":[{"text":"First"}]},"shortBylineText":{"runs":[{"text":"Chan A"}]},"lengthSeconds":"61"}},
            {"playlistVideoRenderer":{"videoId":"bbbbbbbbbbb","title":{"simpleText":"Second"},"isPlayable":true}},
            {"playlistVideoRenderer":{"videoId":"ccccccccccc","title":{"runs":[{"text":"[Private video]"}]},"isPlayable":false}},
            {"continuationItemRenderer":{"continuationEndpoint":{"continuationCommand":{"token":"NEXT1"}}}}]}}"""
        val p = YouTubeAuth.likedPage(YtJson.parse(page))
        assertEquals(listOf("aaaaaaaaaaa", "bbbbbbbbbbb"), p.videos.map { it.id })
        assertEquals("First", p.videos[0].title)
        assertEquals("Chan A", p.videos[0].author)
        assertEquals(61, p.videos[0].durationSec)
        assertEquals("NEXT1", p.next)
        assertNull(YouTubeAuth.likedPage(YtJson.parse("""{"a":[{"playlistVideoRenderer":{"videoId":"aaaaaaaaaaa"}}]}""")).next)
    }

    @Test fun aScrambledLinkIsTakenApart() {
        val c = YouTubeAuth.cipher("s=AB%3DCD&sp=sig&url=https%3A%2F%2Fr1.example.com%2Fvideoplayback%3Fitag%3D140%26c%3DWEB")!!
        assertEquals("AB=CD", c.s)
        assertEquals("sig", c.sp)
        assertEquals("https://r1.example.com/videoplayback?itag=140&c=WEB", c.url)
        assertEquals("signature", YouTubeAuth.cipher("s=x&url=https%3A%2F%2Fa.example.com%2F")!!.sp)
        assertNull(YouTubeAuth.cipher("s=x&sp=sig"))
    }

    @Test fun restrictedVideosAreFoundInThePlayerAnswer() {
        fun player(status: String, reason: String) = YtJson.parse("""{"playabilityStatus":{"status":"$status","reason":"$reason"}}""")
        assertTrue(Restricted.ofPlayer(player("LOGIN_REQUIRED", "Sign in to confirm your age")))
        assertTrue(Restricted.ofPlayer(player("AGE_VERIFICATION_REQUIRED", "")))
        assertTrue(Restricted.ofPlayer(player("UNPLAYABLE", "Join this channel to get access to members-only content like this video, and other exclusive perks.")))
        assertTrue(Restricted.ofPlayer(player("LOGIN_REQUIRED", "Sign in to confirm you’re not a bot")))
        assertFalse(Restricted.ofPlayer(player("OK", "")))
        assertFalse(Restricted.ofPlayer(player("ERROR", "Video unavailable")))
        assertFalse(Restricted.ofPlayer(player("UNPLAYABLE", "The uploader has not made this video available in your country")))
        // The reason may only be in the error screen.
        val screen = YtJson.parse("""{"playabilityStatus":{"status":"UNPLAYABLE","errorScreen":{"playerErrorMessageRenderer":{"reason":{"simpleText":"This video may be inappropriate for some users."}}}}}""")
        assertTrue(Restricted.ofPlayer(screen))
        assertTrue(Restricted.ofMessage("This age-restricted video cannot be watched."))
        assertFalse(Restricted.ofMessage(null))
        assertTrue(Restricted.playable(player("OK", "")))
    }

    @Test fun signedOutPromptShowsOncePerStartThenOnlyWhenNeeded() {
        var now = 1_000_000L
        val p = SignInPrompt({ now }, gapMs = 60_000L)
        assertTrue(p.onLost())
        assertFalse(p.onLost())
        // Used right after: not twice in a row.
        now += 10_000
        assertFalse(p.onNeeded())
        // Used again a while later: said again, then quiet for a minute.
        now += 60_000
        assertTrue(p.onNeeded())
        assertFalse(p.onNeeded())
        assertFalse(p.onLost())
        // A fresh start that finds nothing lost still says it once when the account is needed.
        val fresh = SignInPrompt({ now }, gapMs = 60_000L)
        assertTrue(fresh.onNeeded())
    }

    @Test fun theQuietCheckRunsEverySixHours() {
        val h = 60L * 60 * 1000
        assertTrue(SignInPrompt.checkDue(0L, 10 * h))
        assertFalse(SignInPrompt.checkDue(10 * h, 15 * h))
        assertTrue(SignInPrompt.checkDue(10 * h, 16 * h))
        // The clock went back: check.
        assertTrue(SignInPrompt.checkDue(10 * h, 9 * h))
    }
}
