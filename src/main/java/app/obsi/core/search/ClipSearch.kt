package app.obsi.core.search

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import app.obsi.core.ai.Ai
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One found item: how well it matched, and the matched pieces of its words. */
class Hit(val item: SearchItem, val score: Float, val ranges: List<IntRange> = emptyList())

/**
 * Search the way the Clips plugin does it (src/library.ts), in four parts:
 * close word matches, then "Found by AI" (after Search deeper with AI), then "Close in meaning", then loose matches.
 */
object ClipSearch {
    /** Every word of the search must match, with a typo or the letters in order allowed. Best first. */
    fun typed(query: String, pool: List<SearchItem>): List<Hit> {
        val q = query.trim()
        if (q.isEmpty()) return pool.map { Hit(it, 0f) }
        return pool.mapNotNull { x ->
            val m = Words.fuzzyMatch(q, x.haystack) ?: return@mapNotNull null
            Hit(x, m.score.toFloat(), m.ranges.filter { it.last < x.text.length })
        }.sortedByDescending { it.score }
    }

    /** Matches where each word is there in full: the ones shown first. The rest are loose matches. */
    fun strong(hits: List<Hit>, query: String): List<Hit> {
        val n = query.trim().split(Regex("\\s+")).count { it.isNotEmpty() }
        return hits.filter { it.score >= 8 * n }
    }
}

/** One background thread for search, so the word cache and the meaning cache are never used by two at once. */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
private val searchThread = Dispatchers.Default.limitedParallelism(1)

/** How long after the last letter the search runs. */
private const val TYPE_PAUSE_MS = 150L

/** What one search shows, part by part. */
class SearchView(
    val strong: List<Hit>,
    val deep: List<Hit>,
    val near: List<Hit>,
    val loose: List<Hit>,
    /** AI is reading your highlights. */
    val looking: Boolean,
    /** Search deeper with AI has run for this search. */
    val deeperDone: Boolean,
    /** The meaning model is on its way: "getting" or "starting". Empty when not. */
    val waking: String,
    /** Search deeper with AI can run: AI is set up and has not looked yet. */
    val canDeeper: Boolean,
    /** The meaning model can be got with one tap (no AI is set up). */
    val canGetModel: Boolean,
    val error: String,
    val deeper: () -> Unit,
    val getModel: () -> Unit,
) {
    val empty get() = strong.isEmpty() && deep.isEmpty() && near.isEmpty() && loose.isEmpty()
    val count get() = strong.size + deep.size + near.size + loose.size
}

/**
 * The search state for a list: the typed matches at once, meaning matches when the model is there (or AI's
 * other words after a short pause, when it is not), and AI's finds after Search deeper with AI.
 */
@Composable
fun rememberClipSearch(query: String, pool: List<SearchItem>): SearchView {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val cfg by SearchSettings.config.collectAsState()
    val conf = cfg ?: remember { SearchSettings.get(ctx) }
    val modelState by MeaningIndex.state.collectAsState()
    val aiOn by Ai.usable.collectAsState()
    LaunchedEffect(Unit) { MeaningIndex.start(ctx) }
    val words = query.trim()
    // As in Wikipedia's app: typing never waits. The search runs off the screen's thread a moment after the
    // last letter, and the last results stay on screen until the new ones are ready.
    var typedFor by remember { mutableStateOf<Pair<String, List<SearchItem>>?>(null) }
    var hits by remember { mutableStateOf<List<Hit>>(emptyList()) }
    LaunchedEffect(words, pool) {
        if (typedFor?.first?.isNotEmpty() == true && words.isNotEmpty()) delay(TYPE_PAUSE_MS)
        hits = withContext(searchThread) { ClipSearch.typed(words, pool) }
        typedFor = words to pool
    }
    val hitsFor = typedFor?.first
    var deep by remember { mutableStateOf<Pair<String, List<Hit>>?>(null) }
    var looking by remember { mutableStateOf("") }
    var aiNear by remember { mutableStateOf<Pair<String, List<Hit>>?>(null) }
    val useModel = conf.meaning
    var near by remember { mutableStateOf<List<Hit>>(emptyList()) }
    LaunchedEffect(hitsFor, typedFor, modelState, conf.near, useModel) {
        val w = hitsFor
        if (w.isNullOrEmpty() || !useModel) { near = emptyList(); return@LaunchedEffect }
        if (!MeaningIndex.ready) { MeaningIndex.wake(ctx); return@LaunchedEffect }
        val have = hits.map { it.item.id }.toSet()
        near = withContext(searchThread) { MeaningIndex.near(ctx, w, pool, have, 40).map { Hit(it.item, it.sim) } }
    }
    // No meaning model: AI's other words find more, after a short pause, as in Clips.
    LaunchedEffect(words, pool, aiOn, useModel, conf.aiWords) {
        if (words.isEmpty() || useModel || !aiOn || !conf.aiWords || aiNear?.first == words) return@LaunchedEffect
        delay(700)
        val extra = DeepSearch.meaningWords(ctx, words)
        if (extra.isEmpty()) return@LaunchedEffect
        val have = hits.map { it.item.id }.toSet()
        val out = withContext(searchThread) { pool.filter { it.id !in have }.mapNotNull { x ->
            var best = 0
            for (w in extra) { val m = Words.fuzzyMatch(w, x.text + " " + x.tags.joinToString(" ")); if (m != null && m.score >= 8) best += m.score }
            if (best > 0) Hit(x, best.toFloat()) else null
        }.sortedByDescending { it.score }.take(40) }
        aiNear = words to out
    }
    val d = deep?.takeIf { it.first == words }?.second.orEmpty()
    val deepIds = d.map { it.item.id }.toSet()
    val shownNear = (if (useModel) near else aiNear?.takeIf { it.first == words }?.second.orEmpty()).filter { it.item.id !in deepIds }
    val strongOnes = ClipSearch.strong(hits, hitsFor ?: words)
    val split = shownNear.isNotEmpty() || d.isNotEmpty()
    val strong = (if (split) strongOnes else hits).filter { it.item.id !in deepIds }
    val loose = if (split) hits.filter { it !in strongOnes && it.item.id !in deepIds } else emptyList()
    val deeperDone = deep?.first == words
    return SearchView(
        strong = strong, deep = d, near = shownNear, loose = loose,
        looking = looking == words && words.isNotEmpty(),
        deeperDone = deeperDone,
        waking = if (useModel && words.isNotEmpty() && !MeaningIndex.ready) when (modelState) {
            MeaningIndex.State.Getting -> "getting"
            MeaningIndex.State.Loading, MeaningIndex.State.Idle, MeaningIndex.State.Missing -> "starting"
            else -> ""
        } else "",
        canDeeper = words.isNotEmpty() && aiOn && !deeperDone && looking != words,
        canGetModel = !useModel && !aiOn,
        error = if (deeperDone) DeepSearch.lastError else if (modelState == MeaningIndex.State.Failed) MeaningIndex.error else "",
        deeper = {
            if (words.isNotEmpty() && looking != words) {
                looking = words
                scope.launch {
                    val skip = strongOnes.map { it.item.id }.toSet()
                    val found = DeepSearch.deepFind(ctx, words, pool, skip)
                    deep = words to (found ?: emptyList()).take(40).map { Hit(it, 0f) }
                    if (looking == words) looking = ""
                }
            }
        },
        getModel = { SearchSettings.update(ctx, { it.copy(meaning = true) }); MeaningIndex.wake(ctx) },
    )
}
