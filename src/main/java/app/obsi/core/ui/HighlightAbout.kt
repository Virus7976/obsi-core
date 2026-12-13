package app.obsi.core.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.obsi.core.data.Highlight

/**
 * The context of a highlight, under it in its note sheet: what was going on and why it matters, written by AI
 * once you were done with the book. Nothing is asked here: while you read, you have the context yourself.
 * Three lines; a tap shows all of it, with the highlights it links to.
 */
@Composable
fun HighlightAbout(itemId: String, h: Highlight, modifier: Modifier = Modifier, all: List<Highlight> = emptyList()) {
    if (h.about.isBlank()) return
    var open by remember(h.id) { mutableStateOf(false) }
    val scheme = MaterialTheme.colorScheme
    Column(
        modifier.fillMaxWidth().animateContentSize().clickable(onClickLabel = if (open) "Show less" else "Show all") { open = !open }
            .padding(horizontal = 4.dp, vertical = 2.dp),
    ) {
        Text("Context", style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold), color = scheme.onSurfaceVariant)
        Text(
            h.about, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurface,
            maxLines = if (open) Int.MAX_VALUE else 3, overflow = TextOverflow.Ellipsis,
        )
        if (open && h.links.isNotEmpty()) {
            Text("Linked", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold), color = scheme.onSurfaceVariant)
            val pool = all.ifEmpty { app.obsi.core.ai.HighlightContext.host?.items()?.firstOrNull { it.id == itemId }?.highlights.orEmpty() }
            h.links.forEach { l ->
                val to = pool.firstOrNull { it.id == l.id }?.text?.trim()?.split(Regex("""\s+"""))?.let { w -> w.take(8).joinToString(" ") + if (w.size > 8) "…" else "" }
                Text(
                    (if (to != null) "\u201C$to\u201D " else "") + l.why,
                    Modifier.padding(top = 2.dp), style = MaterialTheme.typography.bodyMedium, color = scheme.onSurface,
                )
            }
        }
    }
}
