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
 * The context of a highlight: its few-word headline, then what was going on and why it matters, written by AI
 * once you were done with the item. Shown in the note sheet, the highlight lists and Review.
 * [lines] lines; a tap shows all of it, with the highlights it links to. [onLink] makes a link go to its highlight.
 */
@Composable
fun HighlightAbout(
    itemId: String, h: Highlight, modifier: Modifier = Modifier, all: List<Highlight> = emptyList(),
    lines: Int = 3, quiet: Boolean = false, onLink: ((Highlight) -> Unit)? = null,
) {
    if (h.about.isBlank()) return
    var open by remember(h.id) { mutableStateOf(false) }
    val scheme = MaterialTheme.colorScheme
    Column(
        modifier.fillMaxWidth().animateContentSize().clickable(onClickLabel = if (open) "Show less" else "Show all") { open = !open }
            .padding(horizontal = 4.dp, vertical = 2.dp),
    ) {
        val head = h.headline.isNotBlank()
        Text(
            if (head) h.headline else "Context",
            style = (if (head) MaterialTheme.typography.titleSmall else MaterialTheme.typography.labelMedium).copy(fontWeight = FontWeight.SemiBold),
            color = if (head) scheme.onSurface else scheme.onSurfaceVariant,
        )
        Text(
            h.about, style = MaterialTheme.typography.bodyMedium, color = if (quiet) scheme.onSurfaceVariant else scheme.onSurface,
            maxLines = if (open) Int.MAX_VALUE else lines, overflow = TextOverflow.Ellipsis,
        )
        if (h.links.isNotEmpty() && !open) Text(
            if (h.links.size == 1) "1 link" else "${h.links.size} links",
            Modifier.padding(top = 4.dp), style = MaterialTheme.typography.labelMedium, color = scheme.primary,
        )
        if (open && h.links.isNotEmpty()) {
            Text("Linked", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold), color = scheme.onSurfaceVariant)
            val pool = all.ifEmpty { app.obsi.core.ai.HighlightContext.host?.items()?.firstOrNull { it.id == itemId }?.highlights.orEmpty() }
            h.links.forEach { l ->
                val target = pool.firstOrNull { it.id == l.id }
                val to = target?.text?.trim()?.split(Regex("""\s+"""))?.let { w -> w.take(8).joinToString(" ") + if (w.size > 8) "…" else "" }
                val name = target?.headline?.takeIf { it.isNotBlank() }
                Column(
                    Modifier.fillMaxWidth().padding(top = 4.dp)
                        .then(if (onLink != null && target != null) Modifier.clickable(onClickLabel = "Go to this highlight") { onLink(target) } else Modifier)
                        .padding(vertical = 4.dp),
                ) {
                    Text(name ?: (if (to != null) "\u201C$to\u201D" else "Another highlight"), style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium), color = if (onLink != null && target != null) scheme.primary else scheme.onSurface)
                    if (l.why.isNotBlank()) Text(l.why, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                }
            }
        }
    }
}
