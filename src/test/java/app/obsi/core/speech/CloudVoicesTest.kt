package app.obsi.core.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class CloudVoicesTest {
    @Test fun elevenVoicesParse() {
        val body = """{"voices":[
            {"voice_id":"abc","name":"Rachel - calm","category":"premade","preview_url":"https://x/r.mp3",
             "labels":{"accent":"american","gender":"female","description":"calm","use_case":"narration"}},
            {"voice_id":"","name":"Broken"},
            {"voice_id":"def","name":"Adam","labels":{}}]}"""
        val v = ElevenVoices.parse(body)
        assertEquals(listOf("Adam", "Rachel"), v.map { it.name })
        val r = v[1]
        assertEquals("eleven:abc", r.id)
        assertEquals("Female", r.gender)
        assertEquals(VoiceKind.ELEVENLABS, r.kind)
        assertEquals("https://x/r.mp3", r.sample)
        assertTrue(r.note.startsWith("American"))
    }

    @Test fun elevenWordTimesComeFromLetterTimes() {
        val text = "Hi there you"
        val starts = text.indices.map { it / 10.0 }
        val w = ElevenVoices.words(text, starts)!!
        assertEquals(3, w.size)
        assertEquals(WordTime(0.3, 3, 8), w[1])
        // Letters that do not line up give no times, so the player estimates them.
        assertNull(ElevenVoices.words(text, starts.drop(1)))
    }

    @Test fun elevenAnswerDecodesSound() {
        val audio = byteArrayOf(1, 2, 3)
        val body = """{"audio_base64":"${Base64.getEncoder().encodeToString(audio)}",
            "alignment":{"characters":["a","b"],"character_start_times_seconds":[0.0,0.5],"character_end_times_seconds":[0.5,1.0]}}"""
        val (bytes, words) = ElevenVoices.answer(body, "ab")
        assertTrue(bytes.contentEquals(audio))
        assertEquals(listOf(WordTime(0.0, 0, 2)), words)
    }

    @Test fun googleKeepsOnlyChirpHd() {
        val body = """{"voices":[
            {"languageCodes":["en-US"],"name":"en-US-Chirp3-HD-Charon","ssmlGender":"MALE"},
            {"languageCodes":["en-US"],"name":"en-US-Wavenet-A","ssmlGender":"MALE"},
            {"languageCodes":["de-DE"],"name":"de-DE-Chirp3-HD-Aoede","ssmlGender":"FEMALE"}]}"""
        val v = GoogleVoices.parse(body)
        assertEquals(listOf("Charon", "Aoede"), v.map { it.name })
        assertEquals("google:en-US-Chirp3-HD-Charon", v[0].id)
        assertEquals("de", v[1].language)
        assertEquals("Female", v[1].gender)
    }

    @Test fun premiumKinds() {
        assertTrue(VoiceKind.ELEVENLABS.premium && VoiceKind.GOOGLE_CLOUD.premium && VoiceKind.MICROSOFT.premium)
        assertTrue(!VoiceKind.EDGE.premium && !VoiceKind.PHONE.premium)
        assertTrue(VoiceKind.ELEVENLABS.anyLanguage && !VoiceKind.GOOGLE_CLOUD.anyLanguage)
    }
}
