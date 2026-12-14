package app.obsi.core.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.obsi.core.ai.Ai
import app.obsi.core.ai.Meaning
import app.obsi.core.link.Links
import kotlinx.coroutines.launch

/**
 * In search: one quiet row that finds your highlights and passages by what they mean, not only by
 * their words. Nothing is sent until you tap it. The matches are your own words, as you saved them,
 * and each opens where it is, in its own app.
 */
fun LazyListScope.findByMeaning(query: String) {
    if (query.trim().length < 2) return
    item(key = "find-by-meaning") { FindByMeaning(query) }
}

@Composable
private fun FindByMeaning(query: String) {
    val ctx = LocalContext.current
    remember { Ai.store(ctx) }
    val scheme = MaterialTheme.colorScheme
    // Your highlights in every Obsi app on this phone, searched the way the Clips plugin does.
    var rows by remember { mutableStateOf(emptyList<app.obsi.core.share.SharedHighlight>()) }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        val own = runCatching { app.obsi.core.share.SharedHighlights.source?.invoke() }.getOrNull().orEmpty().map { it.copy(app = app.obsi.core.Brand.app) }
        rows = own + app.obsi.core.share.SharedHighlights.fromOthers(ctx)
    }
    val byKey = remember(rows) { rows.withIndex().associate { (i, h) -> "${h.app.name}:${h.key.ifBlank { "$i" }}:$i" to h } }
    val pool = remember(byKey) {
        byKey.map { (k, h) -> app.obsi.core.search.SearchItem(k, h.text, h.note, listOf(h.headline, h.about).filter { it.isNotBlank() }.joinToString("\n"), h.itemTitle, h.tags, h.place) }
    }
    val view = app.obsi.core.search.rememberClipSearch(query, pool)
    if (pool.isEmpty()) return
    val parts = listOf("Found by AI" to view.deep, "Close in meaning" to view.near).filter { it.second.isNotEmpty() }
    if (parts.isEmpty() && !view.canDeeper && !view.looking && !view.deeperDone && view.waking.isEmpty()) return
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).clip(RoundedCornerShape(22.dp)).background(scheme.surfaceContainer).animateContentSize()) {
        parts.forEach { (title, hits) ->
            Text(title, Modifier.padding(start = 18.dp, top = 12.dp, bottom = 2.dp), style = MaterialTheme.typography.labelLarge, color = scheme.primary)
            hits.take(if (title == "Found by AI") 40 else 12).forEach { hit -> byKey[hit.item.id]?.let { OtherHighlightRow(it) } }
        }
        when {
            view.looking -> Looking()
            view.waking == "getting" -> Note("Getting the meaning model…")
            view.canDeeper -> Row(
                Modifier.fillMaxWidth().clickable { view.deeper() }.padding(horizontal = 18.dp, vertical = 15.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Search deeper with AI", style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold))
                    Text("AI reads your highlights and finds the ones about this, even in other words", style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                }
                Icon(Icons.AutoMirrored.Rounded.ArrowForward, "Search deeper with AI", tint = scheme.primary)
            }
            view.deeperDone && view.deep.isEmpty() -> Note(if (view.error.isNotBlank()) "AI did not answer. " + view.error else "AI found nothing more.")
        }
    }
}

@Composable
private fun Note(text: String) = Text(text, Modifier.padding(18.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)

/** Three soft lines while it looks: the shape of what is coming, no spinner. */
@Composable
private fun Looking() {
    val t = rememberInfiniteTransition(label = "lines")
    val a by t.animateFloat(0.35f, 0.8f, infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "alpha")
    val scheme = MaterialTheme.colorScheme
    Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Looking through your library…", style = MaterialTheme.typography.labelLarge, color = scheme.primary)
        listOf(1f, 0.92f, 0.6f).forEach { w ->
            Box(Modifier.fillMaxWidth(w).height(12.dp).clip(RoundedCornerShape(6.dp)).alpha(a).background(scheme.surfaceContainerHighest))
        }
    }
}
