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
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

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
    val hits = remember(words, pool) { ClipSearch.typed(words, pool) }
    var deep by remember { mutableStateOf<Pair<String, List<Hit>>?>(null) }
    var looking by remember { mutableStateOf("") }
    var aiNear by remember { mutableStateOf<Pair<String, List<Hit>>?>(null) }
    val useModel = conf.meaning
    val near = remember(words, pool, hits, modelState, conf.near) {
        if (words.isEmpty() || !useModel) emptyList()
        else if (!MeaningIndex.ready) { MeaningIndex.wake(ctx); emptyList() }
        else {
            val have = hits.map { it.item.id }.toSet()
            MeaningIndex.near(ctx, words, pool, have, 40).map { Hit(it.item, it.sim) }
        }
    }
    // No meaning model: AI's other words find more, after a short pause, as in Clips.
    LaunchedEffect(words, pool, aiOn, useModel, conf.aiWords) {
        if (words.isEmpty() || useModel || !aiOn || !conf.aiWords || aiNear?.first == words) return@LaunchedEffect
        delay(700)
        val extra = DeepSearch.meaningWords(ctx, words)
        if (extra.isEmpty()) return@LaunchedEffect
        val have = hits.map { it.item.id }.toSet()
        val out = pool.filter { it.id !in have }.mapNotNull { x ->
            var best = 0
            for (w in extra) { val m = Words.fuzzyMatch(w, x.text + " " + x.tags.joinToString(" ")); if (m != null && m.score >= 8) best += m.score }
            if (best > 0) Hit(x, best.toFloat()) else null
        }.sortedByDescending { it.score }.take(40)
        aiNear = words to out
    }
    val d = deep?.takeIf { it.first == words }?.second.orEmpty()
    val deepIds = d.map { it.item.id }.toSet()
    val shownNear = (if (useModel) near else aiNear?.takeIf { it.first == words }?.second.orEmpty()).filter { it.item.id !in deepIds }
    val strongOnes = ClipSearch.strong(hits, words)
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
