package app.obsi.core

import app.obsi.core.youtube.BotCheck
import app.obsi.core.youtube.YouTubeCheck
import app.obsi.core.youtube.YtJson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class YouTubeCheckTest {
    @Test fun theBotCheckIsFoundInYouTubesWords() {
        assertTrue(BotCheck.ofMessage("Sign in to confirm you’re not a bot"))
        assertTrue(BotCheck.ofMessage("Sign in to confirm you're not a bot. This helps protect our community."))
        assertTrue(BotCheck.ofMessage("The following content is not available on this app.. poToken required"))
        assertTrue(BotCheck.ofMessage("Our systems have detected unusual traffic from your computer network"))
        assertFalse(BotCheck.ofMessage("Sign in to confirm your age"))
        assertFalse(BotCheck.ofMessage("Video unavailable"))
        assertFalse(BotCheck.ofMessage(null))
    }

    @Test fun aPlayerStatusNeedsTheCheckOnlyWithABotReason() {
        assertTrue(BotCheck.needsCheck("LOGIN_REQUIRED", "Sign in to confirm you’re not a bot"))
        assertTrue(BotCheck.needsCheck("UNPLAYABLE", "Sign in to confirm you're not a bot"))
        assertFalse(BotCheck.needsCheck("LOGIN_REQUIRED", "Sign in to confirm your age"))
        assertFalse(BotCheck.needsCheck("OK", "not a bot"))
        assertFalse(BotCheck.needsCheck("ERROR", null))
    }

    @Test fun cookiesGoOnlyToYouTube() {
        assertTrue(BotCheck.isYouTubeHost("www.youtube.com"))
        assertTrue(BotCheck.isYouTubeHost("m.youtube.com"))
        assertTrue(BotCheck.isYouTubeHost("youtube.com"))
        assertFalse(BotCheck.isYouTubeHost("rr1---sn-abc.googlevideo.com"))
        assertFalse(BotCheck.isYouTubeHost("accounts.google.com"))
        assertFalse(BotCheck.isYouTubeHost("notyoutube.com"))
        assertFalse(BotCheck.isYouTubeHost(null))
    }

    @Test fun theCookieHeaderIsCleaned() {
        assertEquals("a=1; b=2", BotCheck.cookieHeader(" a=1;; b=2 ; a=3; =x; junk"))
        assertNull(BotCheck.cookieHeader("  "))
        assertNull(BotCheck.cookieHeader(null))
        assertNull(BotCheck.cookieHeader(";;"))
    }

    @Test fun savedCookiesAddToARequestsOwn() {
        assertEquals("CONSENT=YES; VISITOR=v; SOCS=s", BotCheck.mergeCookies("CONSENT=YES", "VISITOR=v; CONSENT=NO; SOCS=s"))
        assertEquals("VISITOR=v", BotCheck.mergeCookies(null, "VISITOR=v"))
        assertEquals("CONSENT=YES", BotCheck.mergeCookies("CONSENT=YES", null))
        assertNull(BotCheck.mergeCookies(null, ""))
    }

    @Test fun javascriptAnswersAreRead() {
        assertEquals("Cgt123", BotCheck.jsString("\"Cgt123\""))
        assertNull(BotCheck.jsString("null"))
        assertNull(BotCheck.jsString("\"\""))
        assertNull(BotCheck.jsString(null))
        assertEquals(BotCheck.Page.PLAYING, BotCheck.page("\"playing\""))
        assertEquals(BotCheck.Page.READY, BotCheck.page("\"ready\""))
        assertEquals(BotCheck.Page.WAITING, BotCheck.page("\"no\""))
        assertEquals(BotCheck.Page.WAITING, BotCheck.page(null))
    }

    @Test fun thePlayerCallCarriesVisitorDataAndTimestampOnlyWhenKnown() {
        val body = YtJson.parse(BotCheck.playerBody(BotCheck.Client.TV, "vid12345678", 20123, "Cgt\"x"))
        assertEquals("\"TVHTML5\"", YtJson.first(body, "clientName").toString())
        assertEquals("\"Cgt\\\"x\"", YtJson.first(body, "visitorData").toString())
        assertEquals("20123", YtJson.first(body, "signatureTimestamp").toString())
        val plain = YtJson.parse(BotCheck.playerBody(BotCheck.Client.WEB, "vid12345678", null, " "))
        assertEquals("\"vid12345678\"", YtJson.first(plain, "videoId").toString())
        assertNull(YtJson.first(plain, "visitorData"))
        assertNull(YtJson.first(plain, "signatureTimestamp"))
    }

    @Test fun headersSignOnlyWithASession() {
        val anon = BotCheck.headers(BotCheck.Client.TV, "VISITOR_INFO1_LIVE=v", "Cgt", 1000L)
        assertEquals("VISITOR_INFO1_LIVE=v", anon["Cookie"])
        assertEquals("Cgt", anon["X-Goog-Visitor-Id"])
        assertEquals("7", anon["X-Youtube-Client-Name"])
        assertNull(anon["Authorization"])
        val signed = BotCheck.headers(BotCheck.Client.WEB, "SAPISID=abc; X=1", null, 1000L)
        assertTrue(signed["Authorization"]!!.startsWith("SAPISIDHASH 1000_"))
        assertNull(signed["X-Goog-Visitor-Id"])
    }

    @Test fun savedStateSaysWhatItIs() {
        assertEquals("Checked", YouTubeCheck.State(saved = true, at = 5L).said)
        assertEquals("Not checked", YouTubeCheck.State().said)
        assertFalse(YouTubeCheck.State().saved)
    }
}
