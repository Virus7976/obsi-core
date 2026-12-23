package app.obsi.core.nfc

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import app.obsi.core.Brand
import app.obsi.core.ObsiApp
import app.obsi.core.phone.Haptics
import app.obsi.core.share.SharedHighlights
import app.obsi.core.time.TimeShare
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import java.util.concurrent.ConcurrentHashMap

/** What one read of a tag gave. */
data class TagRead(
    /** The hardware id, as hex. */
    val uid: String,
    /** The Obsi tag id, when an Obsi app wrote the tag. */
    val obsiId: String? = null,
    /** A link the tag holds for something else (a web page). */
    val link: String? = null,
    val pkg: String? = null,
    /** Nothing written on it yet. */
    val empty: Boolean = true,
    /** "NfcA", "MifareUltralight", "Ndef"… */
    val techs: List<String> = emptyList(),
    /** How many bytes can be written, or 0 when unknown or not writable. */
    val capacity: Int = 0,
    val writable: Boolean = false,
) {
    companion object {
        fun of(uid: ByteArray?, ndef: ByteArray?, techs: List<String> = emptyList(), capacity: Int = 0, writable: Boolean = false): TagRead {
            val r = NdefCodec.read(ndef)
            return TagRead(NdefCodec.hex(uid), r.obsiId, r.link, r.pkg, r.empty, techs, capacity, writable)
        }
    }
}

/**
 * Runs a tap: finds the tag, picks its recipe, runs each step in the app it belongs to, and answers with a buzz and a
 * short notice. Steps of this app (and those any app runs) run here. A step of another Obsi app goes to it: through
 * the share provider when it can run out of sight (Start Work in ObsiTime), or through its run screen when it needs
 * to be on screen (open a lesson, start playing). Consecutive steps of one app go together, so they keep their order.
 */
object NfcRunner {
    /** How a tap went. [unknown]: no tag is set up for it. [skipped]: the same tag again within a moment. */
    data class Outcome(val tag: NfcTag?, val ok: Boolean, val said: String, val unknown: Boolean = false, val skipped: Boolean = false, val at: Long = System.currentTimeMillis())

    const val ACTION_RUN = "app.obsi.NFC_RUN"
    const val EXTRA_STEPS = "app.obsi.nfc.STEPS"
    const val EXTRA_TAG_NAME = "app.obsi.nfc.TAG_NAME"

    /** A tag held still is read more than once; one tap per tag in this long. */
    private const val SAME_TAP_MS = 2_500L
    private val lastTap = ConcurrentHashMap<String, Long>()
    private val main = Handler(Looper.getMainLooper())
    private val stepsSerializer = ListSerializer(NfcStep.serializer())

    private val _last = MutableStateFlow<Outcome?>(null)
    /** The last tap or test run, for the Tags screen. */
    val last: StateFlow<Outcome?> = _last.asStateFlow()

    /** A tap, from the reader of an open app or from the tap screen Android opened. */
    suspend fun tap(context: Context, read: TagRead): Outcome {
        // The store reads and saves a file: never on the main thread (the tap screen runs taps from there).
        val doc = withContext(Dispatchers.IO) { NfcStore.value(context) }
        val tag = NfcModel.find(doc, read.obsiId, read.uid) ?: return Outcome(null, false, "", unknown = true).also { _last.value = it }
        val now = System.currentTimeMillis()
        val before = lastTap[tag.id]
        if (before != null && now - before < SAME_TAP_MS) return Outcome(tag, true, "", skipped = true)
        lastTap[tag.id] = now
        // A written tag read by its link learns its hardware id too, so it still works if its link cannot be read.
        if (read.uid.isNotBlank() && tag.uids.none { it.equals(read.uid, true) }) {
            withContext(Dispatchers.IO) {
                NfcStore.edit(context) { d -> d.tags.firstOrNull { it.id == tag.id }?.let { NfcModel.put(d, it.copy(uids = it.uids + read.uid), now) } ?: d }
            }
        }
        if (tag.paused) return Outcome(tag, false, "${tag.name} is paused.").also { feedback(context, tag, it) }
        return runTag(context, tag, test = false)
    }

    /** Runs [tag] as if tapped. A [test] run does not count as a tap, so turns stay where they are. */
    suspend fun runTag(context: Context, tag: NfcTag, test: Boolean, depth: Int = 0, feedback: Boolean = true): Outcome {
        val now = System.currentTimeMillis()
        val today = java.time.LocalDate.now().toString()
        val state = withContext(Dispatchers.IO) { NfcStore.value(context) }.taps[tag.id] ?: NfcTapState()
        val facts = facts(context, tag, state, today)
        val pick = NfcModel.pick(tag, state, facts, now)
        if (!test) withContext(Dispatchers.IO) { NfcStore.edit(context) { d -> d.copy(taps = d.taps + (tag.id to NfcModel.tapped(tag, state, pick, now, today))) } }
        val out = if (pick == null || pick.steps.isEmpty()) {
            Outcome(tag, true, if (tag.recipes.all { it.steps.isEmpty() }) "Does nothing yet" else "Nothing to do now")
        } else {
            val results = runSteps(context, pick.steps, tag, test, depth)
            val said = results.mapNotNull { r -> r.said.takeIf { it.isNotBlank() } }.joinToString(" · ")
            Outcome(tag, results.all { it.ok }, said)
        }
        if (depth == 0) _last.value = out
        if (feedback) feedback(context, tag, out)
        return out
    }

    /** What the moment is, for conditions. ObsiTime is asked only when a condition needs it. */
    private suspend fun facts(context: Context, tag: NfcTag, state: NfcTapState, today: String): NfcFacts {
        val t = java.time.LocalDateTime.now()
        val needsTimer = tag.recipes.any { r -> (r.conditions + r.steps.flatMap { it.conditions }).any { it.kind == CondKind.Timer } }
        return NfcFacts(
            minute = t.hour * 60 + t.minute,
            weekday = t.dayOfWeek.value,
            timer = if (needsTimer) timerNow(context) else null,
            firstToday = NfcModel.firstToday(state, today),
        )
    }

    /** What ObsiTime tracks now, or null. */
    suspend fun timerNow(context: Context): String? = withContext(Dispatchers.IO) {
        if (Brand.app == ObsiApp.Time) return@withContext runCatching { TimeShare.source?.invoke()?.path }.getOrNull()
        if (!ObsiApp.Time.installed(context)) return@withContext null
        runCatching {
            context.contentResolver.query(Uri.parse("content://${SharedHighlights.authority(ObsiApp.Time)}/${TimeShare.PATH}"), null, null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0)?.takeIf { it.isNotBlank() } else null
            }
        }.getOrNull()
    }

    /** Runs [steps] in order, each in its own app. */
    suspend fun runSteps(context: Context, steps: List<NfcStep>, tag: NfcTag?, test: Boolean, depth: Int = 0): List<NfcResult> {
        val out = ArrayList<NfcResult>()
        var i = 0
        while (i < steps.size) {
            val owner = steps[i].app
            var j = i
            while (j < steps.size && steps[j].app == owner) j++
            val group = steps.subList(i, j)
            out += if (owner.isBlank() || owner == Brand.app.name) runHere(context, group, tag, test, depth)
            else runElsewhere(context, owner, group, tag)
            i = j
        }
        return out
    }

    /** Runs steps that belong to this app or to any app. */
    suspend fun runHere(context: Context, steps: List<NfcStep>, tag: NfcTag?, test: Boolean, depth: Int = 0): List<NfcResult> = steps.map { s ->
        val action = NfcActions.find(s.app, s.action)
        val title = s.title.ifBlank { s.action }
        if (action == null) {
            val owner = ObsiApp.entries.firstOrNull { it.name == s.app }?.title ?: Brand.name
            NfcResult.fail("$title needs a newer $owner.")
        } else runCatching { action.run(NfcCall(context, s.args, tag, test, depth)) }.getOrElse { NfcResult.fail("Could not run $title.") }
    }

    /** Hands steps to another Obsi app. */
    private suspend fun runElsewhere(context: Context, appName: String, steps: List<NfcStep>, tag: NfcTag?): List<NfcResult> {
        val target = ObsiApp.entries.firstOrNull { it.name == appName } ?: return listOf(NfcResult.fail("${steps.first().title} is from an app this phone does not know."))
        if (!target.installed(context)) return listOf(NfcResult.fail("${target.title} is not on this phone."))
        val text = NfcModel.json.encodeToString(stepsSerializer, steps)
        if (steps.none { it.front }) {
            val answer = withContext(Dispatchers.IO) {
                runCatching { context.contentResolver.call(Uri.parse("content://${SharedHighlights.authority(target)}/${NfcStore.PATH}"), NfcActions.RUN, text, null) }.getOrNull()
            }
            if (answer != null) return listOf(NfcResult(answer.getBoolean("ok", true), answer.getString("said").orEmpty()))
            // An older version answers nothing: its run screen may still know the steps.
        }
        val open = Intent(ACTION_RUN).setPackage(target.pkg)
            .putExtra(EXTRA_STEPS, text).putExtra(EXTRA_TAG_NAME, tag?.name.orEmpty())
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val ok = runCatching { context.startActivity(open) }.isSuccess
        return if (ok) listOf(NfcResult.done(steps.joinToString(" · ") { NfcModel.stepText(it) }))
        else listOf(NfcResult.fail("Update ${target.title} to run its steps from a tag."))
    }

    /** A buzz, and a short notice unless the tag is quiet. A failure always shows. */
    fun feedback(context: Context, tag: NfcTag?, out: Outcome) {
        if (out.skipped) return
        val text = listOfNotNull(tag?.name, out.said.takeIf { it.isNotBlank() }).joinToString(": ")
        main.post {
            (context as? Activity)?.window?.decorView?.let { if (out.ok) Haptics.start(it) else Haptics.no(it) }
            if (text.isNotBlank() && (tag?.quiet != true || !out.ok)) Toast.makeText(context.applicationContext, text, Toast.LENGTH_SHORT).show()
        }
    }
}
