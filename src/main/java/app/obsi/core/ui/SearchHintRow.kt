package app.obsi.core.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.SuggestionChipDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.obsi.core.search.HintKey
import app.obsi.core.search.SearchHint
import app.obsi.core.search.SearchHints

/**
 * The filter hints under a search box (see [SearchHints]). Nothing shows until a colon (or `>`/`<`) is typed;
 * then the row unfolds from the box above it. A tap fills the filter in and leaves the cursor at the end.
 * With "Remove animations" on, it appears and goes at once.
 */
@Composable
fun SearchHintRow(query: String, keys: List<HintKey>, onQuery: (String) -> Unit, modifier: Modifier = Modifier) {
    val hints = remember(query, keys) { SearchHints.hints(query, keys) }
    // The last hints stay drawn while the row folds away, so it never empties before it closes.
    var shown by remember { mutableStateOf<List<SearchHint>>(emptyList()) }
    if (hints.isNotEmpty() && hints != shown) shown = hints
    val still = reduceMotion()
    AnimatedVisibility(
        visible = hints.isNotEmpty(),
        modifier = modifier,
        enter = if (still) EnterTransition.None else expandVertically(expandFrom = Alignment.Top) + fadeIn(),
        exit = if (still) ExitTransition.None else shrinkVertically(shrinkTowards = Alignment.Top) + fadeOut(),
    ) {
        val scheme = MaterialTheme.colorScheme
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(bottom = 4.dp),
        ) {
            items(shown, key = { it.query }) { h ->
                SuggestionChip(
                    onClick = { onQuery(h.query) },
                    label = {
                        Column {
                            Text(h.label, style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold), maxLines = 1)
                            if (h.detail.isNotBlank()) Text(h.detail, style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant, maxLines = 1)
                        }
                    },
                    colors = SuggestionChipDefaults.suggestionChipColors(labelColor = scheme.primary),
                    modifier = Modifier.semantics { contentDescription = "Filter " + h.label + if (h.detail.isNotBlank()) ", " + h.detail else "" },
                )
            }
        }
    }
}
