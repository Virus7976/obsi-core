package app.obsi.core.speech

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.IOException
import java.util.Base64
import java.util.concurrent.TimeUnit

private val cloudClient = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(90, TimeUnit.SECONDS).build()

/** Drops kept connections: after the network changed they are dead, and the next call would fail on one. */
internal fun dropCloudConnections() = cloudClient.connectionPool.evictAll()
private val cloudJson = Json { ignoreUnknownKeys = true; isLenient = true }

private fun writeAtomic(out: File, bytes: ByteArray) {
    out.parentFile?.mkdirs()
    val tmp = File(out.path + ".part")
    tmp.writeBytes(bytes)
    if (!tmp.renameTo(out)) { out.delete(); tmp.renameTo(out) }
}

private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull.orEmpty()

/**
 * ElevenLabs: the most natural voices. The person brings their own key and pays ElevenLabs by the letter.
 * Each piece comes back with the time of every letter, so the word highlight is exact.
 */
object ElevenVoices {
    const val BASE = "https://api.elevenlabs.io/v1"

    /** The models a person can pick, best first. */
    val Models = listOf(
        "eleven_multilingual_v2" to "Multilingual v2",
        "eleven_v3" to "Eleven v3",
        "eleven_flash_v2_5" to "Flash 2.5",
    )

    private fun fail(code: Int): Nothing = throw IOException(
        when (code) {
            401 -> "ElevenLabs did not take your key."
            402 -> "Your ElevenLabs plan has no letters left."
            429 -> "ElevenLabs says too many requests. Try again soon."
            else -> "ElevenLabs answered $code."
        },
    )

    /** Every voice the key can use: the stock voices and your own. Network call: run it off the main thread. */
    fun voices(key: String): List<SpeakerVoice> {
        val req = Request.Builder().url("$BASE/voices").header("xi-api-key", key.trim()).build()
        cloudClient.newCall(req).execute().use { r ->
            if (!r.isSuccessful) fail(r.code)
            return parse(r.body!!.string())
        }
    }

    fun parse(body: String): List<SpeakerVoice> {
        val o = cloudJson.parseToJsonElement(body) as? JsonObject ?: return emptyList()
        return (o["voices"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.mapNotNull { v ->
            val id = v.str("voice_id").ifBlank { return@mapNotNull null }
            val labels = v["labels"] as? JsonObject ?: JsonObject(emptyMap())
            val accent = labels.str("accent")
            val about = listOf(labels.str("description"), labels.str("descriptive"), labels.str("use_case"), labels.str("age"))
                .map { it.replace('_', ' ') }.filter { it.isNotBlank() }.distinct().take(2)
            SpeakerVoice(
                id = "eleven:$id",
                name = v.str("name").substringBefore(" - ").trim().ifBlank { id },
                locale = "en-US",
                gender = labels.str("gender").replaceFirstChar { it.uppercase() },
                kind = VoiceKind.ELEVENLABS,
                note = (listOf(accent.replaceFirstChar { it.uppercase() }) + about).filter { it.isNotBlank() }.joinToString(" · "),
                sample = v.str("preview_url"),
            )
        }.sortedBy { it.name.lowercase() }
    }

    /** Speaks [text] into [out] as MP3 and returns each word's time. Blocks: call it off the main thread. */
    fun synth(key: String, model: String, voiceId: String, text: String, out: File): List<WordTime>? {
        val url = "$BASE/text-to-speech/$voiceId/with-timestamps".toHttpUrl().newBuilder()
            .addQueryParameter("output_format", "mp3_44100_128").build()
        val body = buildJsonObject { put("text", text); put("model_id", model) }.toString()
        val req = Request.Builder().url(url).header("xi-api-key", key.trim())
            .post(body.toRequestBody("application/json".toMediaType())).build()
        val answer = cloudClient.newCall(req).execute().use { r ->
            if (!r.isSuccessful) fail(r.code)
            r.body!!.string()
        }
        val (audio, words) = answer(answer, text)
        writeAtomic(out, audio)
        return words
    }

    /** The sound and word times out of a with-timestamps answer. */
    fun answer(body: String, text: String): Pair<ByteArray, List<WordTime>?> {
        val o = cloudJson.parseToJsonElement(body).jsonObject
        val audio = Base64.getDecoder().decode(o.str("audio_base64").ifBlank { throw IOException("ElevenLabs sent no sound.") })
        val al = o["alignment"] as? JsonObject
        val starts = (al?.get("character_start_times_seconds") as? JsonArray)?.map { it.jsonPrimitive.doubleOrNull ?: 0.0 }
        return audio to starts?.let { words(text, it) }
    }

    /** Word times from letter times. The letters must line up with [text], or there are none. */
    fun words(text: String, letterStarts: List<Double>): List<WordTime>? {
        if (letterStarts.size != text.length) return null
        return Regex("\\S+").findAll(text).map { WordTime(letterStarts[it.range.first], it.range.first, it.range.last + 1) }.toList().ifEmpty { null }
    }
}

/**
 * Google Cloud's Chirp 3 HD voices, through the person's own Google Cloud key with Text-to-Speech turned on.
 * Google gives no word times for these voices, so the player spreads words by length.
 */
object GoogleVoices {
    const val BASE = "https://texttospeech.googleapis.com/v1"

    private fun fail(code: Int, body: String): Nothing = throw IOException(
        when {
            code == 400 && body.contains("API key", true) -> "Google did not take your key."
            code == 401 || code == 403 -> if (body.contains("has not been used", true) || body.contains("disabled", true))
                "Turn on the Text-to-Speech API for this key in Google Cloud." else "Google did not take your key."
            code == 429 -> "Google says too many requests. Try again soon."
            else -> "Google answered $code."
        },
    )

    /** The Chirp 3 HD voices the key can use. Network call: run it off the main thread. */
    fun voices(key: String): List<SpeakerVoice> {
        val url = "$BASE/voices".toHttpUrl().newBuilder().addQueryParameter("key", key.trim()).build()
        cloudClient.newCall(Request.Builder().url(url).build()).execute().use { r ->
            val body = r.body?.string().orEmpty()
            if (!r.isSuccessful) fail(r.code, body)
            return parse(body)
        }
    }

    fun parse(body: String): List<SpeakerVoice> {
        val o = cloudJson.parseToJsonElement(body) as? JsonObject ?: return emptyList()
        return (o["voices"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.mapNotNull { v ->
            val name = v.str("name")
            if (!name.contains("Chirp3-HD")) return@mapNotNull null
            val locale = v["languageCodes"]?.jsonArray?.firstOrNull()?.jsonPrimitive?.contentOrNull ?: name.split('-').take(2).joinToString("-")
            SpeakerVoice(
                id = "google:$name",
                name = name.substringAfter("Chirp3-HD-"),
                locale = locale,
                gender = when (v.str("ssmlGender")) { "MALE" -> "Male"; "FEMALE" -> "Female"; else -> "" },
                kind = VoiceKind.GOOGLE_CLOUD,
                note = "Chirp 3 HD",
            )
        }
    }

    /** Speaks [text] with the voice [name] into [out] as MP3. Blocks: call it off the main thread. */
    fun synth(key: String, name: String, text: String, out: File) {
        val url = "$BASE/text:synthesize".toHttpUrl().newBuilder().addQueryParameter("key", key.trim()).build()
        val body = buildJsonObject {
            putJsonObject("input") { put("text", text) }
            putJsonObject("voice") { put("languageCode", name.split('-').take(2).joinToString("-")); put("name", name) }
            putJsonObject("audioConfig") { put("audioEncoding", "MP3") }
        }.toString()
        val req = Request.Builder().url(url).post(body.toRequestBody("application/json".toMediaType())).build()
        val answer = cloudClient.newCall(req).execute().use { r ->
            val b = r.body?.string().orEmpty()
            if (!r.isSuccessful) fail(r.code, b)
            b
        }
        val audio = cloudJson.parseToJsonElement(answer).jsonObject.str("audioContent").ifBlank { throw IOException("Google sent no sound.") }
        writeAtomic(out, Base64.getDecoder().decode(audio))
    }
}
